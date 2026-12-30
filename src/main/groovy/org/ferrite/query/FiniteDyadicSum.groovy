package org.ferrite.query

import groovy.transform.CompileStatic

/**
 * Exact finite binary64 sum in units of 2^-1074, independent of batch
 * partition and input ordering. Only the final requested ratio is rounded.
 * Integer width is bounded by the exponent range plus the stream count.
 */
@CompileStatic
final class FiniteDyadicSum {
    private BigInteger units = BigInteger.ZERO

    void add(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Expected finite coefficient")
        long bits = Double.doubleToRawLongBits(value)
        int exponent = (int) ((bits >>> 52) & 0x7ffL)
        long mantissa = bits & 0x000fffffffffffffL
        if (exponent != 0) mantissa |= (1L << 52)
        BigInteger increment = BigInteger.valueOf(mantissa).shiftLeft(Math.max(0, exponent - 1))
        units = bits < 0L ? units.subtract(increment) : units.add(increment)
    }

    double sum() { roundedRatio(1L) }

    double mean(long count) {
        if (count <= 0L) throw new IllegalArgumentException("Count must be positive")
        roundedRatio(count)
    }

    // Scale the integer quotient to at most 53 significant bits, then
    // round the exact rational remainder to nearest, ties to even.
    // For subnormals the quotient grid remains one unit of 2^-1074.
    private double roundedRatio(long count) {
        if (units.signum() == 0) return 0.0d
        BigInteger magnitude = units.abs()
        BigInteger denominator = BigInteger.valueOf(count)
        int k = magnitude.bitLength() - denominator.bitLength()
        if (k > 52 && magnitude.compareTo(denominator.shiftLeft(k)) < 0) k--
        int shift = Math.max(0, k - 52)
        BigInteger divisor = denominator.shiftLeft(shift)
        BigInteger[] qr = magnitude.divideAndRemainder(divisor)
        BigInteger rounded = qr[0]
        int comparison = qr[1].shiftLeft(1).compareTo(divisor)
        if (comparison > 0 || (comparison == 0 && rounded.testBit(0))) rounded = rounded.add(BigInteger.ONE)
        if (rounded.bitLength() > 53) {
            rounded = rounded.shiftRight(1)
            shift++
        }
        double value = Math.scalb(rounded.doubleValue(), shift - 1074)
        units.signum() < 0 ? -value : value
    }
}
