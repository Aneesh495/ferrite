package org.ferrite.analytics

import groovy.transform.CompileStatic

import java.util.Arrays

/**
 * Online streaming T-Digest algorithm for extreme percentile estimation (p50, p95, p99, p99.9).
 * Maintains sub-linear memory bounds and constant-time sample ingestion.
 */
@CompileStatic
class TDigest implements Serializable {
    private static final long serialVersionUID = 1L

    static class Centroid implements Comparable<Centroid>, Serializable {
        private static final long serialVersionUID = 1L
        double mean
        double weight

        Centroid(double mean, double weight) {
            this.mean = mean
            this.weight = weight
        }

        void add(double x, double w) {
            this.weight += w
            double fraction = (double) (w / this.weight)
            this.mean = TDigest.blend(this.mean, x, fraction)
        }

        @Override
        int compareTo(Centroid o) {
            Double.compare(this.mean, o.mean)
        }
    }

    // Finite convex combinations should not overflow because an endpoint
    // difference or an unnormalized weighted increment exceeds binary64.
    private static double blend(double a, double b, double fraction) {
        if (!Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(fraction)) {
            return a + fraction * (b - a)
        }
        if (fraction == 0.0d || a == b) return a
        if (fraction == 1.0d) return b
        if (fraction == 0.5d) {
            double sum = a + b
            return Double.isFinite(sum) ? (double) (sum / 2.0d) : (double) (a / 2.0d + b / 2.0d)
        }
        double span = b - a
        return Double.isFinite(span) ? Math.fma(fraction, span, a) :
                (1.0d - fraction) * a + fraction * b
    }

    private final double compression
    private final List<Centroid> centroids
    private double totalWeight
    // Older serialized sketches did not record original extrema. The
    // default false value from deserialization preserves their legacy
    // endpoint estimates rather than inventing exact historical bounds.
    private boolean extremaKnown = true
    private double minimum = Double.POSITIVE_INFINITY
    private double maximum = Double.NEGATIVE_INFINITY
    private final double[] tempValues
    private final double[] tempWeights
    private int tempCount

    TDigest() {
        this(100.0d)
    }

    TDigest(double compression) {
        if (!Double.isFinite(compression) || compression <= 0.0d || compression > (double) Integer.MAX_VALUE / 5.0d) {
            throw new IllegalArgumentException("Compression factor must be finite, positive and fit the buffer capacity: ${compression}")
        }
        this.compression = compression
        this.centroids = new ArrayList<Centroid>()
        this.totalWeight = 0.0d
        int tempCapacity = Math.max(1, (int) (compression * 5.0d))
        this.tempValues = new double[tempCapacity]
        this.tempWeights = new double[tempCapacity]
        this.tempCount = 0
    }

    void add(double value) {
        add(value, 1.0d)
    }

    void add(double value, double weight) {
        if (!Double.isFinite(weight)) {
            throw new IllegalArgumentException("Observation weight must be finite")
        }
        if (Double.isNaN(value) || weight <= 0.0d) return
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Observation must be finite")
        double nextWeight = totalWeight + weight
        if (!Double.isFinite(nextWeight)) {
            throw new IllegalArgumentException("Total observation weight overflow")
        }
        if (totalWeight == 0.0d) {
            extremaKnown = true
            minimum = value
            maximum = value
        } else if (extremaKnown) {
            minimum = Math.min(minimum, value)
            maximum = Math.max(maximum, value)
        }
        tempValues[tempCount] = value
        tempWeights[tempCount] = weight
        tempCount++
        totalWeight = nextWeight

        if (tempCount >= tempValues.length) {
            compress()
        }
    }

    void compress() {
        if (tempCount == 0 && centroids.isEmpty()) return

        List<Centroid> all = new ArrayList<Centroid>(centroids.size() + tempCount)
        all.addAll(centroids)
        for (int i = 0; i < tempCount; i++) {
            all.add(new Centroid(tempValues[i], tempWeights[i]))
        }
        Collections.sort(all)

        centroids.clear()
        tempCount = 0

        if (all.isEmpty()) return

        Centroid cur = all.get(0)
        double weightSoFar = 0.0d

        for (int i = 1; i < all.size(); i++) {
            Centroid next = all.get(i)
            double proposedWeight = cur.weight + next.weight
            double q0 = weightSoFar / totalWeight
            double q1 = (weightSoFar + proposedWeight) / totalWeight

            double minQ = Math.min((double) (q0 * (1.0d - q0)), (double) (q1 * (1.0d - q1)))
            double limit = (4.0d * (totalWeight * minQ)) / compression
            if (limit < 1.0d) limit = 1.0d

            if (proposedWeight <= limit) {
                cur.add(next.mean, next.weight)
            } else {
                centroids.add(cur)
                weightSoFar += cur.weight
                cur = next
            }
        }
        centroids.add(cur)
    }

    double quantile(double q) {
        if (!Double.isFinite(q) || q < 0.0d || q > 1.0d) {
            throw new IllegalArgumentException("Percentile fraction q must be between 0 and 1: ${q}")
        }
        if (tempCount > 0) {
            compress()
        }
        if (centroids.isEmpty()) {
            return Double.NaN
        }
        if (extremaKnown && q == 0.0d) return minimum
        if (extremaKnown && q == 1.0d) return maximum
        if (centroids.size() == 1) {
            return centroids.get(0).mean
        }

        double targetWeight = q * totalWeight
        if (targetWeight <= 0.0d) {
            return centroids.get(0).mean
        }
        if (targetWeight >= totalWeight) {
            return centroids.get(centroids.size() - 1).mean
        }

        double currentWeight = 0.0d
        for (int i = 0; i < centroids.size(); i++) {
            Centroid c = centroids.get(i)
            double halfWeight = c.weight / 2.0d
            if (currentWeight + halfWeight >= targetWeight) {
                if (i == 0) return c.mean
                Centroid prev = centroids.get(i - 1)
                double prevHalf = prev.weight / 2.0d
                double w = targetWeight - (currentWeight - prevHalf)
                double span = halfWeight + prevHalf
                double t = span > 0.0d ? (double) (w / span) : 0.0d
                return blend(prev.mean, c.mean, t)
            }
            currentWeight += c.weight
        }

        centroids.get(centroids.size() - 1).mean
    }

    void merge(TDigest other) {
        if (other == null || other.totalWeight == 0.0d) return
        // Reject an overflowing merge before compressing or modifying either
        // sketch's logical observations.
        if (!Double.isFinite(totalWeight + other.totalWeight)) {
            throw new IllegalArgumentException("Merged observation weight overflow")
        }
        boolean known = (totalWeight == 0.0d || extremaKnown) && other.extremaKnown
        double mergedMin = totalWeight == 0.0d ? other.minimum : Math.min(minimum, other.minimum)
        double mergedMax = totalWeight == 0.0d ? other.maximum : Math.max(maximum, other.maximum)
        if (other.tempCount > 0) other.compress()
        // Self-merge and auto-compression must not mutate the iterator.
        List<Centroid> snapshot = new ArrayList<Centroid>(other.centroids.size())
        for (Centroid c : other.centroids) {
            snapshot.add(new Centroid(c.mean, c.weight))
        }
        for (Centroid c : snapshot) add(c.mean, c.weight)
        extremaKnown = known
        if (known) {
            minimum = mergedMin
            maximum = mergedMax
        }
    }

    long size() {
        (long) totalWeight
    }

    double getTotalWeight() {
        totalWeight
    }

    int centroidCount() {
        centroids.size()
    }
}
