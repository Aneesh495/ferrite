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
        if (n == 0) return 0.0d
        double total = 0.0d
        double correction = 0.0d
        double[] data = vec.rawData()
        for (int i = 0; i < n; i++) {
            double value = data[i]
            if (!Double.isFinite(value)) return sum(vec) / (double) n
            double next = total + value
            correction += (Math.abs(total) >= Math.abs(value) ?
                (total - next) + value : (value - next) + total)
            total = next
        }
        // A nonzero compensation may be rounded away by forming the sum
        // before division. Accumulate the represented inputs exactly in
        // this case (and overflow), leaving exact ordinary sums fast.
        if (correction == 0.0d && Double.isFinite(total)) return total / (double) n
        BigDecimal exact = BigDecimal.ZERO
        for (int i = 0; i < n; i++) exact = exact.add(new BigDecimal(data[i]))
        exact.divide(BigDecimal.valueOf((long) n), java.math.MathContext.DECIMAL128).doubleValue()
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

    private static double dispersion(DoubleColumnVector vec, boolean squared) {
        int n = vec.size()
        if (n < 2) return 0.0d
        double[] data = vec.rawData()
        double anchor = data[0]
        double scale = 0.0d
        boolean scaledInputs = false
        for (int i = 0; i < n; i++) {
            if (!Double.isFinite(data[i])) return Double.NaN
            double delta = data[i] - anchor
            if (!Double.isFinite(delta)) scaledInputs = true
            else scale = Math.max(scale, Math.abs(delta))
        }
        if (scaledInputs) {
            scale = 0.0d
            for (int i = 0; i < n; i++) scale = Math.max(scale, Math.abs(data[i]))
        }
        if (scale == 0.0d) return 0.0d
        // Anchor first, then normalize the translated data. A rounded
        // absolute mean may erase half the variation at a large offset.
        double center = 0.0d
        for (int i = 0; i < n; i++) {
            center += scaledInputs ? data[i] / scale - anchor / scale : (data[i] - anchor) / scale
        }
        center /= (double) n
        double sumSq = 0.0d
        for (int i = 0; i < n; i++) {
            double value = scaledInputs ? data[i] / scale - anchor / scale : (data[i] - anchor) / scale
            double delta = value - center
            sumSq += delta * delta
        }
        double meanSquare = sumSq / (double) (n - 1)
        if (squared) return scale * (scale * meanSquare)
        Math.sqrt(meanSquare) * scale
    }

    static double variance(DoubleColumnVector vec) {
        dispersion(vec, true)
    }

    static double stddev(DoubleColumnVector vec) {
        dispersion(vec, false)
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
            // Compare the original timestamp labels first; signed subtraction
            // alone can reverse their ordering at opposite long extremes.
            if (tData[i] > tData[i - 1]) {
                long dtMs = tData[i] - tData[i - 1]
                double elapsed = dtMs > 0L ? (double) dtMs :
                    BigInteger.valueOf(tData[i]).subtract(BigInteger.valueOf(tData[i - 1])).doubleValue()
                double dtSec = elapsed / 1000.0
                double dv = vData[i] - vData[i - 1]
                if (!Double.isFinite(dv) && Double.isFinite(vData[i]) && Double.isFinite(vData[i - 1])) {
                    // The finite difference may exceed double range while
                    // the per-second rate is representable. Divide the exact
                    // represented samples by the exact millisecond interval.
                    BigDecimal difference = new BigDecimal(vData[i]).subtract(new BigDecimal(vData[i - 1]))
                    BigInteger elapsedExact = BigInteger.valueOf(tData[i]).subtract(BigInteger.valueOf(tData[i - 1]))
                    oData[i - 1] = difference.multiply(BigDecimal.valueOf(1000L))
                        .divide(new BigDecimal(elapsedExact), java.math.MathContext.DECIMAL128).doubleValue()
                } else {
                    oData[i - 1] = dv / dtSec
                }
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
            double value = vData[i]
            double prior = oData[i - 1]
            if (Double.isFinite(value) && Double.isFinite(prior) && alpha >= 0.0d && alpha <= 1.0d) {
                if (alpha == 0.0d || value == prior) {
                    oData[i] = prior
                    continue
                }
                if (alpha == 1.0d) {
                    oData[i] = value
                    continue
                }
                if (Math.max(Math.abs(value), Math.abs(prior)) <= Double.MIN_NORMAL) {
                    // Round the entire weighted subnormal value once, not
                    // each product independently (which can erase an atom).
                    BigDecimal weight = new BigDecimal(alpha)
                    oData[i] = new BigDecimal(value).multiply(weight)
                        .add(new BigDecimal(prior).multiply(BigDecimal.ONE.subtract(weight)))
                        .doubleValue()
                    continue
                }
            }
            oData[i] = alpha * value + oneMinusAlpha * prior
        }
    }

    private VectorizedMath() {}
}
