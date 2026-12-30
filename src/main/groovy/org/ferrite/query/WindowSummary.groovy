package org.ferrite.query

import groovy.transform.CompileStatic

/** Constant-state summary per allocated synthetic numeric window, with
 * exact finite arithmetic for the requested sum, mean, or sample deviation. */
@CompileStatic
final class WindowSummary {
    private final AggregationType kind
    private final FiniteDyadicSum finite
    private boolean allFinite = true
    private long count = 0L
    private double fallback = 0.0d
    private double minimum = Double.MAX_VALUE
    private double maximum = -Double.MAX_VALUE
    private double last = 0.0d

    WindowSummary(AggregationType kind) {
        this.kind = kind
        this.finite = kind == AggregationType.SUM || kind == AggregationType.AVG || kind == AggregationType.STDDEV ?
            new FiniteDyadicSum(kind == AggregationType.STDDEV) : null
    }

    void add(double value) {
        count++
        if (finite != null) {
            fallback += value
            if (allFinite) {
                if (Double.isFinite(value)) finite.add(value)
                else allFinite = false
            }
        }
        if (value < minimum) minimum = value
        if (value > maximum) maximum = value
        last = value
    }

    double result() {
        if (count == 0L) return 0.0d
        switch (kind) {
            case AggregationType.COUNT: return (double) count
            case AggregationType.MIN: return minimum
            case AggregationType.MAX: return maximum
            case AggregationType.LAST: return last
            case AggregationType.SUM: return allFinite ? finite.sum() : fallback
            case AggregationType.STDDEV: return count < 2L ? 0.0d : (allFinite ? finite.standardDeviation(count) : Double.NaN)
            case AggregationType.AVG:
            default: return allFinite ? finite.mean(count) : fallback / (double) count
        }
    }
}
