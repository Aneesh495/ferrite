package org.ferrite.vector

import spock.lang.Specification

class VectorSpec extends Specification {

    def "should test double and long column vectors with null bitmaps"() {
        given:
        def dVec = new DoubleColumnVector(16)
        def lVec = new LongColumnVector(16)

        when:
        dVec.append(1.5)
        dVec.append(2.5)
        dVec.append(3.5)
        dVec.setNullAt(1)

        lVec.append(100L)
        lVec.append(200L)

        then:
        dVec.size() == 3
        dVec.getDouble(0) == 1.5
        !dVec.isNullAt(0)
        dVec.isNullAt(1)
        !dVec.isNullAt(2)

        lVec.size() == 2
        lVec.getLong(1) == 200L
    }

    def "should test packed string column vector"() {
        given:
        def sVec = new StringColumnVector(8)

        when:
        sVec.append("us-east-1")
        sVec.append(null)
        sVec.append("prod-worker-99")

        then:
        sVec.size() == 3
        sVec.getString(0) == "us-east-1"
        sVec.isNullAt(1)
        sVec.getString(1) == null
        sVec.getString(2) == "prod-worker-99"
    }

    def "should test columnar batch with selection vector"() {
        given:
        def ts = new TimestampColumnVector([1000L, 2000L, 3000L, 4000L, 5000L] as long[])
        def vals = new DoubleColumnVector([10.0, 50.0, 20.0, 80.0, 30.0] as double[])
        def batch = ColumnarBatch.of(["timestamp", "val"] as String[], [ts, vals] as ColumnVector[], 5)

        expect:
        batch.numRows() == 5
        batch.numColumns() == 2
        batch.doubleColumn("val").getDouble(3) == 80.0

        when:
        int[] sel = new int[5]
        int matches = VectorizedMath.filterGreaterThan(vals, 25.0, sel) // Should match indices 1 (50.0), 3 (80.0), 4 (30.0)
        batch.setSelection(sel, matches)

        then:
        matches == 3
        batch.numRows() == 3
        batch.getActualRowIndex(0) == 1
        batch.getActualRowIndex(1) == 3
        batch.getActualRowIndex(2) == 4
    }

    def "should compute vectorized statistics accurately"() {
        given:
        def vals = new DoubleColumnVector([2.0, 4.0, 4.0, 4.0, 5.0, 5.0, 7.0, 9.0] as double[])

        expect:
        VectorizedMath.sum(vals) == 40.0
        VectorizedMath.mean(vals) == 5.0
        VectorizedMath.min(vals) == 2.0
        VectorizedMath.max(vals) == 9.0
        Math.abs(VectorizedMath.variance(vals) - 4.57142857) < 1e-6
        Math.abs(VectorizedMath.stddev(vals) - 2.1380899) < 1e-6
    }

    def "finite vector means retain extreme scale and signed cancellation"() {
        expect:
        VectorizedMath.mean(new DoubleColumnVector([Double.MAX_VALUE, Double.MAX_VALUE] as double[])) == Double.MAX_VALUE
        VectorizedMath.mean(new DoubleColumnVector([Double.MIN_VALUE, Double.MIN_VALUE] as double[])) == Double.MIN_VALUE
        Math.abs(VectorizedMath.mean(new DoubleColumnVector([1e16, 1.0, -1e16] as double[])) - 1.0d / 3.0d) < 1e-15d
        VectorizedMath.mean(new DoubleColumnVector([-Double.MAX_VALUE, Double.MAX_VALUE] as double[])) == 0.0
    }

    def "sample standard deviation does not inherit variance overflow or underflow"() {
        expect:
        Math.abs(VectorizedMath.stddev(new DoubleColumnVector([-1e200d, 1e200d] as double[])) / 1e200d - Math.sqrt(2.0d)) < 1e-14d
        Math.abs(VectorizedMath.stddev(new DoubleColumnVector([-1e-200d, 1e-200d] as double[])) / 1e-200d - Math.sqrt(2.0d)) < 1e-14d
        VectorizedMath.stddev(new DoubleColumnVector([Double.MAX_VALUE, Double.MAX_VALUE] as double[])) == 0.0d
        VectorizedMath.stddev(new DoubleColumnVector([1.0d, 1.0d, 1.0d] as double[])) == 0.0d
    }

    def "sample variance scales before squaring and dividing"() {
        given:
        def large = new DoubleColumnVector([-1e154d, 1e154d, -1e154d, 1e154d] as double[])
        def tiny = new DoubleColumnVector([-1.5e-162d, 1.5e-162d] as double[])

        expect:
        Double.isFinite(VectorizedMath.variance(large))
        Math.abs(VectorizedMath.variance(large) / 1e308d - 4.0d / 3.0d) < 1e-14d
        VectorizedMath.variance(tiny) == Double.MIN_VALUE
        VectorizedMath.variance(new DoubleColumnVector([Double.MAX_VALUE, Double.MAX_VALUE] as double[])) == 0.0d
        Double.isInfinite(VectorizedMath.variance(new DoubleColumnVector([-1e200d, 1e200d] as double[])))
    }

    def "should compute per-second rate derivative correctly"() {
        given:
        // Timestamps 10 seconds apart with counter increasing by 100 per step
        def ts = new TimestampColumnVector([0L, 10000L, 20000L] as long[])
        def vals = new DoubleColumnVector([1000.0, 1100.0, 1200.0] as double[])
        def rateOut = new DoubleColumnVector(2)

        when:
        VectorizedMath.rate(ts, vals, rateOut)

        then:
        rateOut.size() == 2
        // 100 delta / 10 sec = 10.0 per second
        rateOut.getDouble(0) == 10.0
        rateOut.getDouble(1) == 10.0
    }

    def "should compute EWMA smoothing correctly"() {
        given:
        def vals = new DoubleColumnVector([10.0, 20.0, 30.0] as double[])
        def out = new DoubleColumnVector(3)

        when:
        VectorizedMath.ewma(vals, 0.5, out)

        then:
        out.size() == 3
        out.getDouble(0) == 10.0
        out.getDouble(1) == 15.0 // 0.5 * 20 + 0.5 * 10 = 15
        out.getDouble(2) == 22.5 // 0.5 * 30 + 0.5 * 15 = 22.5
    }

    def "finite compensated vector sums recover overflowed cancellations"() {
        given:
        double m = Double.MAX_VALUE
        double u = Double.MIN_VALUE

        expect:
        VectorizedMath.sum(new DoubleColumnVector([1e16d, 1.0d, -1e16d] as double[])) == 1.0d
        VectorizedMath.sum(new DoubleColumnVector([m, m, -m] as double[])) == m
        VectorizedMath.sum(new DoubleColumnVector([m, m, -m, -m, u] as double[])) == u
        VectorizedMath.sum(new DoubleColumnVector([-m, -m, m, m, -u] as double[])) == -u
        Double.isInfinite(VectorizedMath.sum(new DoubleColumnVector([m, m] as double[])))
        Double.isNaN(VectorizedMath.sum(new DoubleColumnVector([Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY] as double[])))
        VectorizedMath.sum(new DoubleColumnVector([1.0d, 2.0d, 3.0d] as double[])) == 6.0d
    }

    def "finite vector mean retains small residual after cancelling giant values"() {
        given:
        double m = Double.MAX_VALUE
        double residual = 1e-100d

        expect:
        VectorizedMath.mean(new DoubleColumnVector([m, residual, -m] as double[])) == residual / 3.0d
        VectorizedMath.mean(new DoubleColumnVector([-m, -residual, m] as double[])) == -residual / 3.0d
        VectorizedMath.mean(new DoubleColumnVector([m, m, -m, -m, residual] as double[])) == residual / 5.0d
        VectorizedMath.mean(new DoubleColumnVector([m, m] as double[])) == m
        VectorizedMath.mean(new DoubleColumnVector([1.0d, 2.0d, 3.0d] as double[])) == 2.0d
    }

    def "sample dispersion centers translated values before rounding the mean"() {
        given:
        double a = 1e16d
        def pair = new DoubleColumnVector([a, a+2.0d] as double[])
        def reversed = new DoubleColumnVector([a+2.0d, a] as double[])

        expect:
        VectorizedMath.variance(pair) == 2.0d
        VectorizedMath.variance(reversed) == 2.0d
        Math.abs(VectorizedMath.stddev(pair) - Math.sqrt(2.0d)) < 1e-15d
        VectorizedMath.variance(new DoubleColumnVector([0.0d, 2.0d] as double[])) == 2.0d
        Double.isFinite(VectorizedMath.stddev(new DoubleColumnVector([-1e308d, 1e308d] as double[])))
    }

    def "EWMA preserves subnormal constants and complete weighted ties"() {
        given:
        double u = Double.MIN_VALUE
        def out = new DoubleColumnVector(2)

        when:
        VectorizedMath.ewma(new DoubleColumnVector([u, u] as double[]), 0.5d, out)

        then:
        out.getDouble(1) == u

        when:
        VectorizedMath.ewma(new DoubleColumnVector([u, 2.0d*u] as double[]), 0.5d, out)

        then:
        out.getDouble(1) == 2.0d*u

        when:
        VectorizedMath.ewma(new DoubleColumnVector([2.0d*u, 3.0d*u] as double[]), 0.25d, out)

        then:
        out.getDouble(1) == 2.0d*u

        when:
        VectorizedMath.ewma(new DoubleColumnVector([-u, -u] as double[]), 0.5d, out)

        then:
        out.getDouble(1) == -u
    }

    def "rate preserves elapsed time across the signed timestamp boundary"() {
        given:
        def ts = new TimestampColumnVector([Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MIN_VALUE + 1L] as long[])
        def vals = new DoubleColumnVector([0.0d, 1.0d, 2.0d, 3.0d] as double[])
        def out = new DoubleColumnVector(3)
        double expected = 1000.0d / Math.pow(2.0d, 64.0d)

        when:
        VectorizedMath.rate(ts, vals, out)

        then:
        out.size() == 3
        Math.abs(out.getDouble(0) / expected - 1.0d) < 1e-15d
        out.getDouble(1) == 0.0d
        out.getDouble(2) == 1000.0d
    }
    def "mean retains finite compensated residual before division"() {
        given:
        double a = Math.pow(2.0d, 53.0d)
        double expected = 3002399751580331.0d

        expect:
        VectorizedMath.mean(new DoubleColumnVector([a, 1.0d, 0.0d] as double[])) == expected
        VectorizedMath.mean(new DoubleColumnVector([0.0d, -1.0d, -a] as double[])) == -expected
        VectorizedMath.mean(new DoubleColumnVector([a, 1.0d, -a] as double[])) == 1.0d / 3.0d
        VectorizedMath.mean(new DoubleColumnVector([1.0d, 2.0d, 3.0d] as double[])) == 2.0d
    }

    def "rate scales opposite finite extremes before rounding an overflowing delta"() {
        given:
        double m = Double.MAX_VALUE
        def times = new TimestampColumnVector([0L, 4000L, 8000L, 8001L] as long[])
        def values = new DoubleColumnVector([-m, m, -m, m] as double[])
        def out = new DoubleColumnVector(3)

        when:
        VectorizedMath.rate(times, values, out)

        then:
        out.size() == 3
        out.getDouble(0) == m / 2.0d
        out.getDouble(1) == -m / 2.0d
        Double.isInfinite(out.getDouble(2)) && out.getDouble(2) > 0.0d
    }
}
