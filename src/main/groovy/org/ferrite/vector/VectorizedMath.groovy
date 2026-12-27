package org.ferrite.vector

import groovy.transform.CompileStatic

/**
 * High-performance primitive vectorized math kernels.
 * Implements cache-aligned SIMD-friendly linear algebra, filters, rate derivations, and EWMA.
 */
@CompileStatic
class VectorizedMath {

    static void add(DoubleColumnVector a, DoubleColumnVector b, DoubleColumnVector out) {
        int n = Math.min(a.size(), b.size())
        out.setSize(n)
        double[] aData = a.rawData()
        double[] bData = b.rawData()
        double[] outData = out.rawData()

        for (int i = 0; i < n; i++) {
            outData[i] = aData[i] + bData[i]
        }
    }

    static void subtract(DoubleColumnVector a, DoubleColumnVector b, DoubleColumnVector out) {
        int n = Math.min(a.size(), b.size())
        out.setSize(n)
        double[] aData = a.rawData()
        double[] bData = b.rawData()
        double[] outData = out.rawData()

        for (int i = 0; i < n; i++) {
            outData[i] = aData[i] - bData[i]
        }
    }

    static void multiplyScalar(DoubleColumnVector a, double scalar, DoubleColumnVector out) {
        int n = a.size()
        out.setSize(n)
        double[] aData = a.rawData()
        double[] outData = out.rawData()

        for (int i = 0; i < n; i++) {
            outData[i] = aData[i] * scalar
        }
    }

    static double sum(DoubleColumnVector vec) {
        double total = 0.0d
        double correction = 0.0d
        double[] data = vec.rawData()
        int n = vec.size()
        for (int i = 0; i < n; i++) {
            double value = data[i]
            if (!Double.isFinite(value)) {
                double raw = 0.0d
                for (int j = 0; j < n; j++) raw += data[j]
                return raw
            }
            double next = total + value
            correction += (Math.abs(total) >= Math.abs(value) ?
                (total - next) + value : (value - next) + total)
            total = next
        }
        double result = total + correction
        if (Double.isFinite(result)) return result
        BigDecimal exact = BigDecimal.ZERO
        for (int i = 0; i < n; i++) exact = exact.add(new BigDecimal(data[i]))
        exact.doubleValue()
    }

    static double mean(DoubleColumnVector vec) {
        int n = vec.size()
        if (n == 0) return 0.0
        // Normalize before summing so a finite mean cannot overflow its
        // intermediate sum. Compensation preserves signed small residuals.
        double[] data = vec.rawData()
        double scale = 0.0
        for (int i = 0; i < n; i++) {
            if (!Double.isFinite(data[i])) return sum(vec) / (double) n
            scale = Math.max(scale, Math.abs(data[i]))
        }
        if (scale == 0.0) return 0.0
        double total = 0.0
        double correction = 0.0
        for (int i = 0; i < n; i++) {
            double value = data[i] / scale
            double next = total + value
            correction += (Math.abs(total) >= Math.abs(value) ?
                (total - next) + value : (value - next) + total)
            total = next
        }
        ((total + correction) / (double) n) * scale
    }

    static double min(DoubleColumnVector vec) {
        int n = vec.size()
        if (n == 0) return 0.0
        double[] data = vec.rawData()
        double m = data[0]
        for (int i = 1; i < n; i++) {
            if (data[i] < m) m = data[i]
        }
        m
    }

    static double max(DoubleColumnVector vec) {
        int n = vec.size()
        if (n == 0) return 0.0
        double[] data = vec.rawData()
        double m = data[0]
        for (int i = 1; i < n; i++) {
            if (data[i] > m) m = data[i]
        }
        m
    }

    static double variance(DoubleColumnVector vec) {
        int n = vec.size()
        if (n < 2) return 0.0
        double m = mean(vec)
        double[] data = vec.rawData()
        // Normalize deviations before squaring and divide the normalized
        // sum first; the variance may fit even when its numerator does not.
        double scale = 0.0d
        for (int i = 0; i < n; i++) {
            scale = Math.max(scale, Math.abs(data[i] - m))
        }
        if (!Double.isFinite(scale) || scale == 0.0d) return scale
        double sumSq = 0.0d
        for (int i = 0; i < n; i++) {
            double normalized = (data[i] - m) / scale
            sumSq += normalized * normalized
        }
        scale * (scale * (sumSq / (double) (n - 1)))
    }

    static double stddev(DoubleColumnVector vec) {
        int n = vec.size()
        if (n < 2) return 0.0
        double m = mean(vec)
        if (!Double.isFinite(m)) return Math.sqrt(variance(vec))
        double[] values = vec.rawData()
        double scale = 0.0
        boolean scaledInputs = false
        for (int i = 0; i < n; i++) {
            if (!Double.isFinite(values[i])) return Math.sqrt(variance(vec))
            double delta = values[i] - m
            if (!Double.isFinite(delta)) scaledInputs = true
            else scale = Math.max(scale, Math.abs(delta))
        }
        if (scaledInputs) {
            scale = Math.abs(m)
            for (int i = 0; i < n; i++) scale = Math.max(scale, Math.abs(values[i]))
        }
        if (scale == 0.0) return 0.0
        double sumSq = 0.0
        for (int i = 0; i < n; i++) {
            double delta = scaledInputs ? values[i] / scale - m / scale : (values[i] - m) / scale
            sumSq += delta * delta
        }
        Math.sqrt(sumSq / (double) (n - 1)) * scale
    }

    static int filterGreaterThan(DoubleColumnVector vec, double threshold, int[] outSelection) {
        double[] data = vec.rawData()
        int n = vec.size()
        int count = 0
        for (int i = 0; i < n; i++) {
            if (data[i] > threshold) {
                outSelection[count++] = i
            }
        }
        count
    }

    static int filterInRange(TimestampColumnVector ts, long fromEpochMs, long toEpochMs, int[] outSelection) {
        long[] data = ts.rawData()
        int n = ts.size()
        int count = 0
        for (int i = 0; i < n; i++) {
            long t = data[i]
            if (t >= fromEpochMs && t <= toEpochMs) {
                outSelection[count++] = i
            }
        }
        count
    }

    static void rate(TimestampColumnVector ts, DoubleColumnVector val, DoubleColumnVector out) {
        int n = Math.min(ts.size(), val.size())
        if (n < 2) {
            out.setSize(0)
            return
        }

        out.setSize(n - 1)
        long[] tData = ts.rawData()
        double[] vData = val.rawData()
        double[] oData = out.rawData()

        for (int i = 1; i < n; i++) {
            long dtMs = tData[i] - tData[i - 1]
            if (dtMs > 0L) {
                double dtSec = (double) dtMs / 1000.0
                double dv = vData[i] - vData[i - 1]
                oData[i - 1] = dv / dtSec
            } else {
                oData[i - 1] = 0.0
            }
        }
    }

    static void ewma(DoubleColumnVector val, double alpha, DoubleColumnVector out) {
        int n = val.size()
        if (n == 0) {
            out.setSize(0)
            return
        }

        out.setSize(n)
        double[] vData = val.rawData()
        double[] oData = out.rawData()

        oData[0] = vData[0]
        double oneMinusAlpha = 1.0 - alpha

        for (int i = 1; i < n; i++) {
            oData[i] = alpha * vData[i] + oneMinusAlpha * oData[i - 1]
        }
    }

    private VectorizedMath() {}
}
