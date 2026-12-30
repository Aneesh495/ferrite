package org.ferrite.query

import org.ferrite.vector.ColumnVector
import org.ferrite.vector.ColumnarBatch
import org.ferrite.vector.DoubleColumnVector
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
}
