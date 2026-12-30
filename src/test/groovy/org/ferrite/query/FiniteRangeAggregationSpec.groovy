package org.ferrite.query

import org.ferrite.vector.ColumnVector
import org.ferrite.vector.ColumnarBatch
import org.ferrite.vector.DoubleColumnVector
import org.ferrite.vector.TimestampColumnVector
import spock.lang.Specification

import java.math.MathContext
import java.math.RoundingMode

class FiniteRangeAggregationSpec extends Specification {
    private static class Fixture implements PhysicalOperator {
        final List<ColumnarBatch> batches
        int cursor
        Fixture(List<ColumnarBatch> batches) { this.batches = batches }
        void open() { cursor = 0 }
        ColumnarBatch next() { cursor < batches.size() ? batches.get(cursor++) : null }
        void close() {}
    }

    private static ColumnarBatch batch(double[] values) {
        ColumnarBatch.of(["value"] as String[], [new DoubleColumnVector(values)] as ColumnVector[], values.length)
    }

    private static double aggregate(double[] values, AggregationType kind, int split) {
        List<ColumnarBatch> batches = []
        for (int i = 0; i < values.length; i += split) {
            batches.add(batch(Arrays.copyOfRange(values, i, Math.min(i + split, values.length))))
        }
        def op = new AggregateOperator(new Fixture(batches), kind)
        op.open()
        double first = op.next().doubleColumn(kind.name().toLowerCase()).getDouble(0)
        assert op.next() == null
        op.close()
        op.open()
        assert op.next().doubleColumn(kind.name().toLowerCase()).getDouble(0) == first
        op.close()
        first
    }

    def "finite vector aggregate returns representable sums and means after extreme cancellation"() {
        given:
        double m = Double.MAX_VALUE
        double u = Double.MIN_VALUE
        List<double[]> fixtures = [
            [m, m, -m] as double[],
            [m, m] as double[],
            [m, -m] as double[],
            [m, m, -m, -m, 3.0d] as double[],
            [u, u, -u] as double[],
            [u, u, u] as double[],
            [1.0e308d, 1.0d, -1.0e308d] as double[],
            [Math.scalb(1.0d, 53), 1.0d, 1.0d] as double[]
        ]

        expect:
        for (double[] values : fixtures) {
            BigDecimal expected = BigDecimal.ZERO
            for (double v : values) expected = expected.add(new BigDecimal(v))
            double mean = expected.divide(BigDecimal.valueOf(values.length), new MathContext(1200, RoundingMode.HALF_EVEN)).doubleValue()
            for (int split : [1, 2, values.length]) {
                assert Double.doubleToLongBits(aggregate(values, AggregationType.SUM, split)) == Double.doubleToLongBits(expected.doubleValue())
                assert Double.doubleToLongBits(aggregate(values, AggregationType.AVG, split)) == Double.doubleToLongBits(mean)
            }
        }
    }
    def "finite standard deviation uses exact sample moments without overflowing squares"() {
        given:
        double origin = Math.scalb(1.0d, 52)
        double u = Double.MIN_VALUE
        double m = Double.MAX_VALUE
        List<double[]> fixtures = [
            [-1.0e200d, 1.0e200d] as double[],
            [-m, m] as double[],
            [-m, 0.0d, m] as double[],
            [m, m, m] as double[],
            [origin, origin+1.0d, origin+2.0d] as double[],
            [u, 2.0d*u, 3.0d*u] as double[],
            [u] as double[]
        ]
        Random rng = new Random(1403L)
        for (int trial = 0; trial < 64; trial++) {
            double[] values = new double[2 + trial % 7]
            for (int j = 0; j < values.length; j++) {
                double v
                do { v = Double.longBitsToDouble(rng.nextLong()) } while (!Double.isFinite(v))
                values[j] = v
            }
            fixtures.add(values)
        }
        MathContext precision = new MathContext(1200, RoundingMode.HALF_EVEN)

        expect:
        for (double[] values : fixtures) {
            BigDecimal sum = BigDecimal.ZERO
            BigDecimal squares = BigDecimal.ZERO
            for (double v : values) {
                BigDecimal exact = new BigDecimal(v)
                sum = sum.add(exact)
                squares = squares.add(exact.multiply(exact))
            }
            BigDecimal n = BigDecimal.valueOf(values.length)
            BigDecimal variance = values.length < 2 ? BigDecimal.ZERO :
                n.multiply(squares).subtract(sum.multiply(sum)).divide(n.multiply(n.subtract(BigDecimal.ONE)), precision)
            double expected = variance.sqrt(precision).doubleValue()
            for (int split : [1, 2, values.length]) {
                assert Double.doubleToLongBits(aggregate(values, AggregationType.STDDEV, split)) == Double.doubleToLongBits(expected)
            }
        }
    }
    private static List<Double> window(double[] values, AggregationType kind, int split, long window, long slide) {
        List<ColumnarBatch> batches = []
        for (int i = 0; i < values.length; i += split) {
            int end = Math.min(i + split, values.length)
            long[] timestamps = new long[end - i]
            for (int j = i; j < end; j++) timestamps[j-i] = j
            batches.add(ColumnarBatch.of(["timestamp", "value"] as String[],
                [new TimestampColumnVector(timestamps), new DoubleColumnVector(Arrays.copyOfRange(values,i,end))] as ColumnVector[], end-i))
        }
        def op = new WindowOperator(new Fixture(batches), window, slide, kind)
        op.open()
        List<Double> out = []
        ColumnarBatch row
        while ((row = op.next()) != null) {
            for (int i=0; i<row.numRows(); i++) out.add(row.doubleColumn("value").getDouble(i))
        }
        op.close()
        out
    }

    def "window sums and means preserve finite cancellation across partitions"() {
        given:
        double m = Double.MAX_VALUE
        double[] values = [m,m,-m,-m,3.0d,1.0d] as double[]

        expect:
        for (int split : [1,2,6]) {
            assert window(values, AggregationType.SUM, split, 6L, 6L) == [4.0d]
            assert window(values, AggregationType.AVG, split, 6L, 6L) == [4.0d/6.0d]
        }
    }

    def "window sample deviation shares exact finite statistics across overlapping buckets"() {
        given:
        double[] simple = [1.0d,2.0d,3.0d,4.0d] as double[]

        expect:
        for (int split : [1,2,6]) {
            assert window(simple, AggregationType.STDDEV, split, 4L, 4L) == [Math.sqrt(5.0d/3.0d)]
            assert window(simple, AggregationType.STDDEV, split, 3L, 1L) == [0.0d,Math.sqrt(0.5d),1.0d,1.0d,Math.sqrt(0.5d),0.0d]
            assert window(simple, AggregationType.COUNT, split, 3L, 1L) == [1.0d,2.0d,3.0d,3.0d,2.0d,1.0d]
            assert window(simple, AggregationType.LAST, split, 3L, 1L) == [1.0d,2.0d,3.0d,4.0d,4.0d,4.0d]
        }
    }
    private static Map<Long, Double> windowStarts(long[] times, long width, long slide) {
        double[] values = new double[times.length]
        Arrays.fill(values, 1.0d)
        def batch = ColumnarBatch.of(["timestamp", "value"] as String[],
            [new TimestampColumnVector(times), new DoubleColumnVector(values)] as ColumnVector[], times.length)
        def op = new WindowOperator(new Fixture([batch]), width, slide, AggregationType.COUNT)
        op.open()
        Map<Long, Double> out = new TreeMap<>()
        ColumnarBatch row
        while ((row = op.next()) != null) {
            def ts = (TimestampColumnVector) row.column("timestamp")
            for (int i = 0; i < row.numRows(); i++) out.put(ts.getLong(i), row.doubleColumn("value").getDouble(i))
        }
        op.close()
        out
    }

    def "signed grid rollups agree with independent finite enumeration"() {
        given:
        long[] times = (-30L..30L).toArray() as long[]

        expect:
        for (long width : 1L..12L) {
            for (long slide : 1L..12L) {
                Map<Long, Double> expected = new TreeMap<>()
                for (long k : -50L..50L) {
                    long start = k * slide
                    long count = 0L
                    for (long timestamp : times) {
                        if (start <= timestamp && timestamp < start + width) count++
                    }
                    if (count > 0) expected.put(start, (double) count)
                }
                assert windowStarts(times, width, slide) == expected
            }
        }
    }

    def "signed long endpoints preserve exact representable window starts"() {
        given:
        long[] times = [Long.MIN_VALUE, Long.MIN_VALUE + 1L, -9007199254740993L,
                        9007199254740993L, Long.MAX_VALUE - 1L, Long.MAX_VALUE] as long[]
        BigInteger min = BigInteger.valueOf(Long.MIN_VALUE)
        BigInteger max = BigInteger.valueOf(Long.MAX_VALUE)

        expect:
        for (long width : [1L, 3L, 7L, 12L]) {
            for (long slide : [1L, 2L, 5L, 12L]) {
                Map<Long, Double> expected = new TreeMap<>()
                for (long ts : times) {
                    BigInteger t = BigInteger.valueOf(ts)
                    BigInteger step = BigInteger.valueOf(slide)
                    BigInteger limit = BigInteger.valueOf(width)
                    BigInteger quotient = t.divide(step)
                    if (t.signum() < 0 && t.remainder(step).signum() != 0) quotient = quotient.subtract(BigInteger.ONE)
                    for (long shift : -16L..1L) {
                        BigInteger candidate = quotient.add(BigInteger.valueOf(shift)).multiply(step)
                        if (candidate < min || candidate > max || candidate > t || t >= candidate.add(limit)) continue
                        long key = candidate.longValueExact()
                        expected.put(key, (expected.get(key) ?: 0.0d) + 1.0d)
                    }
                }
                assert windowStarts(times, width, slide) == expected
            }
        }
    }

}
