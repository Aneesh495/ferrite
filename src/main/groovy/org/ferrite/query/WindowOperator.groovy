package org.ferrite.query

import groovy.transform.CompileStatic
import org.ferrite.vector.ColumnVector
import org.ferrite.vector.ColumnarBatch
import org.ferrite.vector.DoubleColumnVector
import org.ferrite.vector.TimestampColumnVector

/**
 * Temporal window aggregation operator supporting tumbling and sliding windows.
 */
@CompileStatic
class WindowOperator implements PhysicalOperator {
    private final PhysicalOperator child
    private final long windowSizeMs
    private final long slideMs
    private final AggregationType aggregationType

    private boolean consumed = false
    private final Map<Long, WindowSummary> windowBuckets = new TreeMap<>()
    private Iterator<Map.Entry<Long, WindowSummary>> bucketIterator

    WindowOperator(PhysicalOperator child, long windowSizeMs, AggregationType aggregationType) {
        this(child, windowSizeMs, windowSizeMs, aggregationType)
    }

    WindowOperator(PhysicalOperator child, long windowSizeMs, long slideMs, AggregationType aggregationType) {
        if (child == null || windowSizeMs <= 0L || slideMs <= 0L || aggregationType == null) {
            throw new IllegalArgumentException("Invalid window parameters")
        }
        this.child = child
        this.windowSizeMs = windowSizeMs
        this.slideMs = slideMs
        this.aggregationType = aggregationType
    }

    @Override
    void open() {
        child.open()
        windowBuckets.clear()
        consumed = false
    }

    @Override
    ColumnarBatch next() {
        if (!consumed) {
            consumeChildBatches()
            consumed = true
            bucketIterator = windowBuckets.entrySet().iterator()
        }

        if (!bucketIterator.hasNext()) {
            return null
        }

        int maxBatch = 1024
        List<Long> tsList = new ArrayList<>()
        List<Double> valList = new ArrayList<>()

        while (bucketIterator.hasNext() && tsList.size() < maxBatch) {
            Map.Entry<Long, WindowSummary> entry = bucketIterator.next()
            long windowStart = entry.key
            double aggregatedVal = entry.value.result()
            tsList.add(windowStart)
            valList.add(aggregatedVal)
        }

        int count = tsList.size()
        long[] tsArr = new long[count]
        double[] valArr = new double[count]
        for (int i = 0; i < count; i++) {
            tsArr[i] = tsList.get(i)
            valArr[i] = valList.get(i)
        }

        TimestampColumnVector tsVec = new TimestampColumnVector(tsArr)
        DoubleColumnVector valVec = new DoubleColumnVector(valArr)

        ColumnarBatch.of(
                ["timestamp", "value"] as String[],
                [tsVec, valVec] as ColumnVector[],
                count
        )
    }

    private void consumeChildBatches() {
        ColumnarBatch batch
        while ((batch = child.next()) != null) {
            TimestampColumnVector tsCol = (TimestampColumnVector) batch.column("timestamp")
            DoubleColumnVector valCol = (DoubleColumnVector) batch.column("value")
            if (tsCol == null || valCol == null) continue

            int n = batch.numRows()
            for (int r = 0; r < n; r++) {
                int actualRow = batch.getActualRowIndex(r)
                if (valCol.isNullAt(actualRow)) continue

                long ts = tsCol.getLong(actualRow)
                double val = valCol.getDouble(actualRow)

                // Assign to tumbling or sliding window buckets
                if (slideMs == windowSizeMs) {
                    long bucket = (long) (ts / (double) windowSizeMs) * windowSizeMs
                    WindowSummary summary = windowBuckets.computeIfAbsent(bucket, { k -> new WindowSummary(aggregationType) })
                    summary.add(val)
                } else {
                    long firstBucket = (long) (((double) (ts - windowSizeMs + slideMs) / (double) slideMs)) * slideMs
                    long lastBucket = (long) (((double) ts / (double) slideMs)) * slideMs
                    for (long b = firstBucket; b <= lastBucket; b += slideMs) {
                        if (ts >= b && ts < b + windowSizeMs) {
                            WindowSummary summary = windowBuckets.computeIfAbsent(b, { k -> new WindowSummary(aggregationType) })
                            summary.add(val)
                        }
                    }
                }
            }
        }
    }

    @Override
    void close() {
        child.close()
        windowBuckets.clear()
    }
}
