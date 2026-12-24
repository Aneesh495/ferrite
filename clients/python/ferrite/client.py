"""
Ferrite Python Client Implementation.
Provides both HTTP REST and native binary TCP socket communication.
"""

import json
import math
import operator
import socket
import struct
import time
import urllib.error
import urllib.parse
import urllib.request
from typing import Dict, List, Optional, Union


def _integer_timestamp(value: int) -> int:
    if isinstance(value, bool):
        raise TypeError("Point requires an integer timestamp, not a boolean")
    try:
        return operator.index(value)
    except TypeError as error:
        raise TypeError("Point requires an integer timestamp") from error


def _reject_nonfinite_json(value: str):
    raise ValueError(f"Nonfinite JSON number: {value}")


def _unique_json_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate JSON key: {key!r}")
        result[key] = value
    return result


def _finite_json_float(value: str) -> float:
    result = float(value)
    if not math.isfinite(result):
        _reject_nonfinite_json(value)
    return result


def _require_line_token(value: str, *, label: str, allow_empty: bool = False, key: bool = False) -> None:
    # The current server parser splits spaces and commas before looking at
    # quotes; its escape pass also removes backslashes. Reject tokens that
    # cannot round-trip instead of silently changing fields or adding rows.
    if (not isinstance(value, str) or (not allow_empty and not value)
            or (key and "=" in value)
            or any(ch.isspace() or ch in ',\"\\' for ch in value)
            or any(ord(ch) < 32 or ord(ch) == 127 for ch in value)):
        raise ValueError(f"{label} cannot be represented by Ferrite line protocol")


class Point:
    """Represents a single telemetry measurement point.

    Tokens containing unsupported delimiters, whitespace or control
    characters are rejected before sending; the server cannot round-trip
    those tokens through its current line protocol parser.
    """

    def __init__(self, metric_name: str):
        if not metric_name or not metric_name.strip() or metric_name.lstrip().startswith("#"):
            raise ValueError("Metric name cannot be empty or start a comment")
        self.metric_name = metric_name
        self.tags: Dict[str, str] = {}
        self.fields: Dict[str, Union[float, int, bool, str]] = {}
        self.timestamp_ns: Optional[int] = None

    def tag(self, key: str, value: str) -> "Point":
        """Adds a dimension label."""
        self.tags[key] = str(value)
        return self

    def field(self, key: str, value: Union[float, int, bool, str]) -> "Point":
        """Adds a field value."""
        self.fields[key] = value
        return self

    def time(self, timestamp_ms: int) -> "Point":
        """Sets point timestamp in epoch milliseconds."""
        self.timestamp_ns = _integer_timestamp(timestamp_ms) * 1_000_000
        return self

    def time_ns(self, timestamp_ns: int) -> "Point":
        """Sets point timestamp in epoch nanoseconds."""
        self.timestamp_ns = _integer_timestamp(timestamp_ns)
        return self

    def to_line_protocol(self) -> str:
        """Serializes point into InfluxDB line protocol format."""
        if not self.fields:
            raise ValueError("Point requires at least one field")

        _require_line_token(self.metric_name, label="Measurement")
        buf = self.metric_name
        if self.tags:
            for key, value in self.tags.items():
                _require_line_token(key, label="Tag key", key=True)
                _require_line_token(value, label="Tag value")
            tag_pairs = [f"{k}={v}" for k, v in sorted(self.tags.items())]
            buf += "," + ",".join(tag_pairs)

        field_pairs = []
        for k, v in sorted(self.fields.items()):
            _require_line_token(k, label="Field key", key=True)
            if isinstance(v, bool):
                field_pairs.append(f"{k}={'t' if v else 'f'}")
            elif isinstance(v, int):
                if not -(2**63) <= v < 2**63:
                    raise ValueError(f"Field {k!r} requires a signed 64-bit integer")
                field_pairs.append(f"{k}={v}i")
            elif isinstance(v, float):
                if not math.isfinite(v):
                    raise ValueError(f"Field {k!r} requires a finite reading")
                field_pairs.append(f"{k}={v}")
            else:
                _require_line_token(v, label="String field", allow_empty=True)
                field_pairs.append(f'{k}="{v}"')
        buf += " " + ",".join(field_pairs)

        if self.timestamp_ns is not None:
            if not -(2**63) <= self.timestamp_ns < 2**63:
                raise ValueError("Timestamp requires a signed 64-bit integer")
            buf += f" {self.timestamp_ns}"
        return buf


class FerriteClient:
    """Synchronous and batching client for Ferrite server."""

    def __init__(self, host: str = "127.0.0.1", http_port: int = 8086, timeout_sec: float = 10.0):
        self.host = host
        self.http_port = http_port
        url_host = f"[{host}]" if ":" in host and not host.startswith("[") else host
        self.base_url = f"http://{url_host}:{http_port}"
        self.timeout = timeout_sec

    def __enter__(self) -> "FerriteClient":
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        self.close()

    def write_point(self, point: Point) -> None:
        """Writes a single point."""
        self.write_line(point.to_line_protocol())

    def write_points(self, points: List[Point]) -> None:
        """Writes a batch of points; an empty batch is a no-op."""
        if not points:
            return
        payload = "\n".join(p.to_line_protocol() for p in points) + "\n"
        self.write_line(payload)

    def write_line(self, line_protocol: str) -> None:
        """Posts raw line protocol text to the /write endpoint."""
        url = f"{self.base_url}/write"
        data = line_protocol.encode("utf-8")
        req = urllib.request.Request(url, data=data, headers={"Content-Type": "text/plain"}, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                if resp.status not in (200, 204):
                    raise RuntimeError(f"Write failed with HTTP {resp.status}")
        except urllib.error.HTTPError as e:
            with e:
                message = e.read().decode("utf-8", errors="replace")
            if not message.strip():
                detail = f": {e.reason}" if e.reason else ""
                message = f"HTTP {e.code}{detail}"
            raise RuntimeError(f"Write failed: {message}") from e

    def _get_json_object(self, path: str, *, query: str = "") -> Dict:
        url = f"{self.base_url}{path}" + (f"?{query}" if query else "")
        req = urllib.request.Request(url, headers={"Accept": "application/json"}, method="GET")
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            try:
                body = json.loads(resp.read().decode("utf-8"),
                                  parse_constant=_reject_nonfinite_json,
                                  parse_float=_finite_json_float,
                                  object_pairs_hook=_unique_json_object)
            except (UnicodeDecodeError, ValueError) as error:
                raise RuntimeError(f"{path}: invalid UTF-8 or JSON") from error
        if not isinstance(body, dict):
            raise RuntimeError(f"{path}: expected a JSON object")
        return body

    def query(self, metric: str, from_ms: int = 0, to_ms: Optional[int] = None) -> Dict:
        """Queries raw metric points within a time range."""
        if to_ms is None:
            to_ms = int(time.time() * 1000)
        params = urllib.parse.urlencode({"metric": metric, "from": from_ms, "to": to_ms})
        return self._get_json_object("/query", query=params)

    def query_windowed(self, metric: str, window: str, aggregate: str = "avg") -> Dict:
        """Queries windowed aggregate rollups."""
        params = urllib.parse.urlencode({"metric": metric, "window": window, "agg": aggregate})
        return self._get_json_object("/query", query=params)

    def health(self) -> Dict:
        """Checks node health and storage stats."""
        return self._get_json_object("/health")

    def metrics(self) -> str:
        """Fetches Prometheus exposition metrics."""
        url = f"{self.base_url}/metrics"
        req = urllib.request.Request(url, method="GET")
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            return resp.read().decode("utf-8")

    def close(self) -> None:
        """Closes any persistent resources."""
        pass
