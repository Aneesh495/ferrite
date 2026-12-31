package org.ferrite.analytics

import spock.lang.Specification

class AnalyticsSpec extends Specification {

    def "TDigest should estimate median and extreme percentiles accurately"() {
        given:
        TDigest digest = new TDigest(100.0d)
        Random rng = new Random(42L)

        when: "adding 1000 uniform samples in [0, 1000]"
        1000.times {
            digest.add(rng.nextDouble() * 1000.0d)
        }

        then: "percentiles match uniform distribution expectations within tolerance"
        digest.size() == 1000L
        Math.abs(digest.quantile(0.5d) - 500.0d) < 50.0d
        Math.abs(digest.quantile(0.99d) - 990.0d) < 25.0d
        Math.abs(digest.quantile(0.01d) - 10.0d) < 25.0d
    }

    def "TDigest should merge two digests correctly"() {
        given:
        TDigest d1 = new TDigest(100.0d)
        TDigest d2 = new TDigest(100.0d)

        when:
        500.times { d1.add(it as double) }
        500.times { d2.add((it + 500) as double) }
        d1.merge(d2)

        then:
        d1.size() == 1000L
        Math.abs(d1.quantile(0.5d) - 500.0d) < 15.0d
    }

    def "HyperLogLog should estimate cardinality within expected standard error"() {
        given: "HLL with 12 bits precision (4096 registers, ~1.6% standard error)"
        HyperLogLog hll = new HyperLogLog(12)
        int uniqueCount = 50000

        when: "adding unique metrics"
        uniqueCount.times { i ->
            hll.offer("metric.host-${i}.cpu")
        }

        then: "estimate is within 3% of actual cardinality"
        long estimate = hll.cardinality()
        double errorPct = Math.abs(estimate - uniqueCount) / (double) uniqueCount
        errorPct < 0.03d
    }

    def "HyperLogLog should support union merge"() {
        given:
        HyperLogLog hll1 = new HyperLogLog(10)
        HyperLogLog hll2 = new HyperLogLog(10)

        when:
        10000.times { hll1.offer("item-${it}") }
        10000.times { hll2.offer("item-${it + 5000}") } // 5000 overlap, total 15000
        hll1.merge(hll2)

        then:
        long estimate = hll1.cardinality()
        double errorPct = Math.abs(estimate - 15000) / 15000.0d
        errorPct < 0.05d
    }

    def "CountMinSketch should bound point query frequencies"() {
        given:
        CountMinSketch cms = new CountMinSketch(0.001d, 0.99d)

        when: "inserting frequencies"
        cms.add("req:login", 500L)
        cms.add("req:search", 2500L)
        cms.add("req:checkout", 50L)

        then: "estimates are greater than or equal to true count"
        cms.estimate("req:login") >= 500L
        cms.estimate("req:search") >= 2500L
        cms.estimate("req:checkout") >= 50L

        and: "rare items have near-zero frequency"
        cms.estimate("req:unknown") < 10L
    }

    def "HoltWinters should forecast linear trend accurately"() {
        given:
        HoltWinters hw = new HoltWinters(0.5d, 0.3d)
        double[] linearData = new double[50]
        for (int i = 0; i < 50; i++) {
            linearData[i] = 10.0d + 2.5d * (double) i
        }

        when:
        hw.fit(linearData)
        double next1 = hw.forecast(1)
        double next5 = hw.forecast(5)

        then: "next step should be approximately 10 + 2.5 * 50 = 135"
        Math.abs(next1 - 135.0d) < 1.0d
        Math.abs(next5 - 145.0d) < 2.0d
    }

    def "HoltWinters short seasonal refit discards previous seasonal indices"() {
        given:
        HoltWinters reused = new HoltWinters(0.5d, 0.3d, 0.2d, 3)
        HoltWinters fresh = new HoltWinters(0.5d, 0.3d, 0.2d, 3)
        reused.fit([10.0d, 30.0d, 80.0d, 10.0d, 30.0d, 80.0d] as double[])
        double[] replacement = [100.0d, 101.0d] as double[]

        when:
        reused.fit(replacement)
        fresh.fit(replacement)

        then:
        (1..6).every { reused.forecast(it) == fresh.forecast(it) }
        reused.sampleCount == fresh.sampleCount
        reused.residualVariance == fresh.residualVariance

        when:
        double r = reused.update(105.0d)
        double f = fresh.update(105.0d)

        then:
        r == f
        reused.forecast(1) == fresh.forecast(1)
        reused.residualVariance == fresh.residualVariance
    }

    def "HoltWinters should detect injected anomalies"() {
        given:
        HoltWinters hw = new HoltWinters(0.3d, 0.1d)
        for (int i = 0; i < 30; i++) {
            hw.update(100.0d + (i % 2 == 0 ? 1.0d : -1.0d))
        }

        expect:
        !hw.isAnomaly(100.5d)
        hw.isAnomaly(500.0d, 3.0d) // massive spike
    }

    def "CUSUMDetector should signal persistent mean shifts"() {
        given:
        CUSUMDetector detector = new CUSUMDetector(1.0d, 8.0d, 50.0d, false)

        when: "ingesting baseline data around mean 50"
        boolean normalAlarm = false
        20.times {
            if (detector.update(50.0d + (it % 2 == 0 ? 0.5d : -0.5d))) {
                normalAlarm = true
            }
        }

        then: "no alarm raised during normal operation"
        !normalAlarm

        when: "a persistent shift to 65 occurs"
        boolean shiftDetected = false
        15.times {
            if (detector.update(65.0d)) {
                shiftDetected = true
            }
        }

        then: "alarm is raised"
        shiftDetected
    }

    def "CUSUMDetector preserves a known baseline and measures the entire stream"() {
        given:
        CUSUMDetector fixed = new CUSUMDetector(0.0d, 5.0d, 10.0d, false)
        CUSUMDetector spread = new CUSUMDetector(1.0d, 5.0d, 0.0d, false)
        CUSUMDetector adaptive = new CUSUMDetector(0.0d, 5.0d, 0.0d, true)

        expect:
        fixed.update(20.0d)
        fixed.getTargetMean() == 10.0d

        when:
        40.times { spread.update(it % 2 == 0 ? 1.0d : -1.0d) }
        40.times { adaptive.update(10.0d) }

        then:
        spread.getSampleCount() == 40L
        spread.getTargetMean() == 0.0d
        Math.abs(spread.getStandardDeviation() - Math.sqrt(40.0d / 39.0d)) < 1.0e-12d
        adaptive.getTargetMean() == 10.0d
        adaptive.getStandardDeviation() == 0.0d
    }

    def "EWMABands should adapt volatility and flag spikes"() {
        given:
        EWMABands bands = new EWMABands(0.2d, 0.1d, 3.0d)

        when: "feeding steady signal"
        30.times { bands.update(10.0d) }

        then:
        Math.abs(bands.getMean() - 10.0d) < 0.1d

        and: "a sharp spike breaches bands"
        bands.update(50.0d) == true
    }

    def "TDigest finite interpolation and weighted means avoid overflowing differences"() {
        given:
        TDigest digest = new TDigest(100.0d)
        digest.add(-1.0e308d)
        digest.add(1.0e308d)
        TDigest.Centroid pair = new TDigest.Centroid(1.0e308d, 1.0d)
        TDigest.Centroid weighted = new TDigest.Centroid(1.0d, 1.0e308d)

        when:
        pair.add(-1.0e308d, 1.0d)
        weighted.add(3.0d, 1.0e308d / 2.0d)

        then:
        digest.quantile(0.0d) == -1.0e308d
        digest.quantile(0.5d) == 0.0d
        digest.quantile(1.0d) == 1.0e308d
        pair.mean == 0.0d
        Math.abs(weighted.mean - (5.0d / 3.0d)) < 1.0e-14d
        weighted.weight == 1.5e308d
    }

    def "TDigest supports a positive fractional compression without a zero-capacity buffer"() {
        given:
        TDigest digest = new TDigest(0.1d)

        when:
        digest.add(1.0d)
        digest.add(3.0d)

        then:
        digest.getTotalWeight() == 2.0d
        digest.quantile(0.5d) == 2.0d
    }

    def "TDigest rejects nonfinite compression and mass without mutating observations"() {
        given:
        TDigest digest = new TDigest()
        digest.add(7.0d, Double.MAX_VALUE)

        when:
        new TDigest(Double.NaN)

        then:
        thrown(IllegalArgumentException)

        when:
        new TDigest(Double.POSITIVE_INFINITY)

        then:
        thrown(IllegalArgumentException)

        when:
        digest.add(9.0d, Double.NaN)

        then:
        thrown(IllegalArgumentException)
        digest.getTotalWeight() == Double.MAX_VALUE
        digest.quantile(0.5d) == 7.0d

        when:
        digest.add(9.0d, Double.POSITIVE_INFINITY)

        then:
        thrown(IllegalArgumentException)
        digest.getTotalWeight() == Double.MAX_VALUE
        digest.quantile(0.5d) == 7.0d

        when:
        digest.add(9.0d, Double.MAX_VALUE)

        then:
        thrown(IllegalArgumentException)
        digest.getTotalWeight() == Double.MAX_VALUE
        digest.quantile(0.5d) == 7.0d
    }
    def "EWMA rejects nonfinite observations before mutating its fitted state"() {
        given:
        EWMABands bands = new EWMABands()
        bands.update(8.0d)
        bands.update(10.0d)
        double mean = bands.mean
        double variance = bands.variance

        when:
        bands.update(Double.NaN)

        then:
        thrown(IllegalArgumentException)
        bands.sampleCount == 2L
        bands.mean == mean
        bands.variance == variance

        when:
        new EWMABands(Double.NaN, 0.2d, 3.0d)

        then:
        thrown(IllegalArgumentException)
    }

    def "HoltWinters rejects invalid refits and observations atomically"() {
        given:
        HoltWinters hw = new HoltWinters(0.5d, 0.2d)
        hw.fit([1.0d, 2.0d, 3.0d] as double[])
        double forecast = hw.forecast(1)
        double level = hw.level
        double variance = hw.residualVariance

        when:
        hw.fit([4.0d, 5.0d, Double.POSITIVE_INFINITY] as double[])

        then:
        thrown(IllegalArgumentException)
        hw.forecast(1) == forecast
        hw.level == level
        hw.residualVariance == variance

        when:
        hw.update(Double.NaN)

        then:
        thrown(IllegalArgumentException)
        hw.forecast(1) == forecast

        when:
        new HoltWinters(0.5d, Double.NaN)

        then:
        thrown(IllegalArgumentException)
    }


    def "CountMinSketch preserves the largest representable count"() {
        given:
        CountMinSketch sketch = new CountMinSketch(3, 32)

        when:
        sketch.add("only", Long.MAX_VALUE)

        then:
        sketch.totalCount == Long.MAX_VALUE
        sketch.estimate("only") == Long.MAX_VALUE
    }

    def "CountMinSketch rejects count overflow before mutating any counters"() {
        given:
        CountMinSketch sketch = new CountMinSketch(3, 32)
        sketch.add("only", Long.MAX_VALUE - 1L)

        when:
        sketch.add("other", 2L)

        then:
        thrown(ArithmeticException)
        sketch.totalCount == Long.MAX_VALUE - 1L
        sketch.estimate("only") == Long.MAX_VALUE - 1L
    }

    def "CountMinSketch requires positive dimensions and finite parameters"() {
        when:
        new CountMinSketch(0, 4)

        then:
        thrown(IllegalArgumentException)

        when:
        new CountMinSketch(Double.NaN, 0.9d)

        then:
        thrown(IllegalArgumentException)
    }
    def "HyperLogLog retains the all-zero suffix rank in high-range mixtures"() {
        expect:
        for (int p : [4, 5, 6]) {
            int m = 1 << p
            int ordinaryRank = 64 - p - 4
            int zeroSuffixRank = 64 - p + 1
            double alpha = p == 4 ? 0.673d : p == 5 ? 0.697d : 0.709d
            double space = Math.scalb(1.0d, 64)
            for (int count : [1, m >> 2, m >> 1]) {
                HyperLogLog sketch = new HyperLogLog(p)
                HyperLogLog other = new HyperLogLog(p)
                for (int index = 0; index < m; index++) {
                    long prefix = ((long) index) << (64 - p)
                    // A suffix with precisely ordinaryRank-1 leading zeros,
                    // or the all-zero suffix with the additional possible rank.
                    long hash = index < count ? prefix :
                            prefix | (1L << (64 - p - ordinaryRank))
                    if ((index & 1) == 0) sketch.offerHash(hash)
                    else other.offerHash(hash)
                }
                sketch.merge(other)
                double sum = count * Math.scalb(1.0d, -zeroSuffixRank) +
                        (m - count) * Math.scalb(1.0d, -ordinaryRank)
                double raw = alpha * m * m / sum
                long expected = Math.round(-space * Math.log1p(-raw / space))
                assert Math.abs((double) sketch.cardinality() - expected) <= 1e-12d * expected
                assert sketch.cardinality() > 0L
            }
            HyperLogLog saturated = new HyperLogLog(p)
            for (int index = 0; index < m; index++) {
                saturated.offerHash(((long) index) << (64 - p))
            }
            assert saturated.cardinality() == Long.MAX_VALUE
        }
    }

    def "TDigest retains exact observed extrema through fractional compression and merging"() {
        given:
        TDigest left = new TDigest(0.1d)
        TDigest right = new TDigest(0.1d)
        [-9.0d, 3.0d, 12.0d, 30.0d].each { left.add(it as double, 0.25d) }
        [-100.0d, 70.0d, 120.0d].each { right.add(it as double, 0.25d) }

        when:
        left.compress()
        right.compress()

        then:
        left.quantile(0.0d) == -9.0d
        left.quantile(1.0d) == 30.0d
        right.quantile(0.0d) == -100.0d
        right.quantile(1.0d) == 120.0d

        when:
        left.merge(right)

        then:
        left.getTotalWeight() == 1.75d
        left.quantile(0.0d) == -100.0d
        left.quantile(1.0d) == 120.0d
        left.quantile(0.01d) <= left.quantile(0.5d)
        left.quantile(0.5d) <= left.quantile(0.99d)
        right.getTotalWeight() == 0.75d

        when:
        left.merge(left)

        then:
        left.getTotalWeight() == 3.5d
        left.quantile(0.0d) == -100.0d
        left.quantile(1.0d) == 120.0d
    }

    def "TDigest rejects undefined percentile and overflowing merge before changing the destination"() {
        given:
        TDigest a = new TDigest()
        TDigest b = new TDigest()
        a.add(-2.0d, Double.MAX_VALUE)
        b.add(8.0d, Double.MAX_VALUE)

        when:
        a.quantile(Double.NaN)

        then:
        thrown(IllegalArgumentException)

        when:
        a.merge(b)

        then:
        thrown(IllegalArgumentException)
        a.getTotalWeight() == Double.MAX_VALUE
        a.quantile(0.0d) == -2.0d
        a.quantile(1.0d) == -2.0d
    }

}
