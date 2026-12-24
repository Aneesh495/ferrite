"""
Unit tests for the Ferrite Python SDK.
"""

import io
import os
import sys
import unittest
import urllib.error
from unittest.mock import patch

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from ferrite.client import FerriteClient, Point


class TestPoint(unittest.TestCase):

    def test_line_protocol_formatting(self):
        p = Point("cpu_usage") \
            .tag("host", "srv-01") \
            .tag("region", "us-east") \
            .field("value", 82.5) \
            .field("cores", 16) \
            .time(1700000000000)

        lp = p.to_line_protocol()
        self.assertTrue(lp.startswith("cpu_usage,host=srv-01,region=us-east"))
        self.assertIn("cores=16i", lp)
        self.assertIn("value=82.5", lp)
        self.assertTrue(lp.endswith("1700000000000000000"))

    def test_non_finite_measurement_never_posts_as_a_reading(self):
        with patch("ferrite.client.urllib.request.urlopen") as send:
            for reading in (float("nan"), float("inf"), float("-inf")):
                with self.subTest(reading=reading):
                    point = Point("temperature").field("value", reading)
                    with self.assertRaisesRegex(ValueError, "finite"):
                        FerriteClient().write_point(point)
            send.assert_not_called()

    def test_signed_int64_field_range_is_checked_before_writing_a_batch(self):
        limit = 2**63
        with patch("ferrite.client.urllib.request.urlopen") as send:
            for reading in (-limit - 1, limit):
                with self.subTest(reading=reading):
                    with self.assertRaisesRegex(ValueError, "signed 64-bit"):
                        FerriteClient().write_points([
                            Point("packets").field("count", 1),
                            Point("packets").field("count", reading),
                        ])
            send.assert_not_called()
        for reading in (-limit, limit - 1):
            self.assertEqual(Point("packets").field("count", reading).to_line_protocol(),
                             f"packets count={reading}i")

    def test_timestamps_must_fit_wire_integer_before_posting(self):
        limit = 2**63
        with patch("ferrite.client.urllib.request.urlopen") as send:
            send.return_value.__enter__.return_value.status = 204
            for point in (
                Point("tick").field("value", 1).time_ns(limit),
                Point("tick").field("value", 1).time_ns(-limit - 1),
                Point("tick").field("value", 1).time(limit // 1_000_000 + 1),
            ):
                with self.assertRaisesRegex(ValueError, "Timestamp.*signed 64-bit"):
                    FerriteClient().write_point(point)
            send.assert_not_called()
        for timestamp in (-limit, limit - 1):
            self.assertTrue(Point("tick").field("value", 1).time_ns(timestamp)
                            .to_line_protocol().endswith(f" {timestamp}"))

    def test_point_timestamps_require_integers_in_the_declared_unit(self):
        for setter in ("time", "time_ns"):
            for invalid in (1.5, True, "13"):
                with self.subTest(setter=setter, value=invalid):
                    with self.assertRaisesRegex(TypeError, "integer timestamp"):
                        getattr(Point("tick").field("value", 1), setter)(invalid)

    def test_millisecond_conversion_uses_unbounded_integer_arithmetic(self):
        class FixedWidthInt(int):
            def __mul__(self, value):
                return 0  # Emulate an external scalar that wraps on multiplication.

        point = Point("tick").field("value", 1).time(FixedWidthInt(42))
        self.assertTrue(point.to_line_protocol().endswith(" 42000000"))

    def test_finite_negative_zero_is_not_an_invalid_reading(self):
        self.assertEqual(Point("temperature").field("value", -0.0).to_line_protocol(),
                         "temperature value=-0.0")

    def test_comment_like_measurement_cannot_be_silently_dropped(self):
        with patch("ferrite.client.urllib.request.urlopen") as send:
            send.return_value.__enter__.return_value.status = 204
            for name in ("#cpu", "  #cpu", "   "):
                with self.subTest(name=name):
                    with self.assertRaisesRegex(ValueError, "Metric name"):
                        FerriteClient().write_point(Point(name).field("value", 1))
            send.assert_not_called()
        self.assertEqual(Point("cpu").field("value", 1).to_line_protocol(), "cpu value=1i")

    def test_point_serialization_rejects_unrepresentable_line_tokens(self):
        points = (
            Point("cpu\nother").field("value", 1),
            Point("cpu,host=other").field("value", 1),
            Point("cpu").tag("host", "a,b=c").field("value", 1),
            Point("cpu").field("bad key", 1),
            Point("cpu").field("text", "line\nbreak"),
            Point("cpu").field("text", "a,b"),
            Point("cpu").field("text", 'a"b'),
        )
        with patch("ferrite.client.urllib.request.urlopen") as send:
            for point in points:
                with self.subTest(point=point.__dict__):
                    with self.assertRaisesRegex(ValueError, "line protocol"):
                        FerriteClient().write_point(point)
            send.assert_not_called()
        self.assertEqual(Point("cpu").tag("host", "node-1").field("text", "ready").to_line_protocol(),
                         'cpu,host=node-1 text="ready"')
        self.assertEqual(Point("cpu").tag("host", "id=1").field("text", "a=b").to_line_protocol(),
                         'cpu,host=id=1 text="a=b"')

    def test_validation(self):
        with self.assertRaises(ValueError):
            Point("")

        with self.assertRaises(ValueError):
            Point("empty").to_line_protocol()


class TestClient(unittest.TestCase):

    def test_write_preserves_proxy_error_and_closes_response(self):
        body = io.BytesIO(b"upstream caf\xe9 unavailable")
        failure = urllib.error.HTTPError(
            "http://127.0.0.1:8086/write", 503, "Unavailable", {}, body
        )
        with patch("ferrite.client.urllib.request.urlopen", side_effect=failure):
            with self.assertRaisesRegex(RuntimeError, r"Write failed: upstream .* unavailable") as caught:
                FerriteClient().write_line("temperature value=20i")
        self.assertIs(caught.exception.__cause__, failure)
        self.assertEqual(caught.exception.__cause__.code, 503)
        self.assertTrue(body.closed)

    def test_write_preserves_status_when_the_proxy_sends_an_empty_body(self):
        body = io.BytesIO(b"  \n")
        failure = urllib.error.HTTPError(
            "http://127.0.0.1:8086/write", 503, "Service Unavailable", {}, body
        )
        with patch("ferrite.client.urllib.request.urlopen", side_effect=failure):
            with self.assertRaisesRegex(RuntimeError, r"HTTP 503: Service Unavailable") as caught:
                FerriteClient().write_line("temperature value=20i")
        self.assertIs(caught.exception.__cause__, failure)
        self.assertTrue(body.closed)

    def test_json_clients_reject_invalid_success_envelopes(self):
        client = FerriteClient()
        for path, call in (
            ("/query", lambda: client.query("temperature", 0, 1)),
            ("/query", lambda: client.query_windowed("temperature", "1m")),
            ("/health", client.health),
        ):
            with patch("ferrite.client.urllib.request.urlopen") as send:
                response = send.return_value.__enter__.return_value
                response.read.return_value = b'{"points":[]}'
                self.assertEqual(call(), {"points": []})
                for body, detail in (
                    (b'[]', "expected a JSON object"),
                    (b'null', "expected a JSON object"),
                    (b'<html>', "invalid UTF-8 or JSON"),
                    (bytes([255]), "invalid UTF-8 or JSON"),
                ):
                    with self.subTest(path=path, call=call, body=body):
                        response.read.return_value = body
                        with self.assertRaisesRegex(RuntimeError, f"{path}: {detail}"):
                            call()

    def test_json_clients_reject_nonfinite_numbers(self):
        client = FerriteClient()
        for call in (client.health, lambda: client.query("test")):
            with patch("ferrite.client.urllib.request.urlopen") as send:
                response = send.return_value.__enter__.return_value
                for value in (b"NaN", b"Infinity", b"-Infinity", b"1e999", b"-1e999"):
                    with self.subTest(value=value, call=call):
                        response.read.return_value = b'{"points":[{"value":' + value + b'}]}'
                        with self.assertRaisesRegex(RuntimeError, "invalid UTF-8 or JSON"):
                            call()
                response.read.return_value = b'{"points":[{"value":-1.25e2}]}'
                self.assertEqual(call(), {"points": [{"value": -125.0}]})

    def test_json_clients_reject_duplicate_keys_in_every_object(self):
        client = FerriteClient()
        for call in (client.health, lambda: client.query("x"),
                     lambda: client.query_windowed("x", "1m")):
            with patch("ferrite.client.urllib.request.urlopen") as send:
                response = send.return_value.__enter__.return_value
                for body in (b'{"points":[],"points":[1]}',
                             b'{"points":[{"value":1,"value":2}]}',
                             b'{"ok":true,"o\\u006b":false}'):
                    with self.subTest(body=body, call=call):
                        response.read.return_value = body
                        with self.assertRaisesRegex(RuntimeError, "invalid UTF-8 or JSON"):
                            call()
                response.read.return_value = b'{"points":[{"value":1},{"value":2}]}'
                self.assertEqual(call(), {"points":[{"value":1},{"value":2}]})

    def test_url_host_formatting(self):
        for host, authority in (("127.0.0.1", "127.0.0.1"),
                                ("localhost", "localhost"),
                                ("::1", "[::1]"),
                                ("[::1]", "[::1]")):
            with self.subTest(host=host):
                self.assertEqual(FerriteClient(host, 9000).base_url,
                                 f"http://{authority}:9000")


if __name__ == "__main__":
    unittest.main()
