package com.panamamatrix.marketdata;

import java.util.Arrays;

/**
 * Zero-allocation latency sample recorder supporting exact percentile calculation
 * (p50 / p99 / p99.9 / max / mean) for single-consumer pipeline benchmarking.
 */
public final class LatencyHistogram {

    private final long[] samplesNanos;
    private int count;
    private long totalRecorded;
    private long minNanos = Long.MAX_VALUE;
    private long maxNanos = Long.MIN_VALUE;
    private double sumNanos;

    public LatencyHistogram(int maxSamples) {
        if (maxSamples <= 0) {
            throw new IllegalArgumentException("maxSamples must be > 0, got: " + maxSamples);
        }
        this.samplesNanos = new long[maxSamples];
    }

    public void record(long latencyNanos) {
        long val = Math.max(0L, latencyNanos);
        if (count < samplesNanos.length) {
            samplesNanos[count++] = val;
        }
        totalRecorded++;
        sumNanos += val;
        if (val < minNanos) minNanos = val;
        if (val > maxNanos) maxNanos = val;
    }

    public long totalRecorded() {
        return totalRecorded;
    }

    public Summary summarize() {
        if (totalRecorded == 0L || count == 0) {
            return new Summary(0L, 0L, 0.0, 0L, 0L, 0L, 0L);
        }
        long[] copy = Arrays.copyOf(samplesNanos, count);
        Arrays.sort(copy);
        return new Summary(
                totalRecorded,
                minNanos,
                sumNanos / totalRecorded,
                percentile(copy, 50.0),
                percentile(copy, 95.0),
                percentile(copy, 99.0),
                percentile(copy, 99.9),
                maxNanos
        );
    }

    private static long percentile(long[] sorted, double pct) {
        int n = sorted.length;
        int idx = (int) Math.ceil((pct / 100.0) * n) - 1;
        idx = Math.max(0, Math.min(n - 1, idx));
        return sorted[idx];
    }

    public record Summary(
            long count,
            long minNanos,
            double meanNanos,
            long p50Nanos,
            long p95Nanos,
            long p99Nanos,
            long p999Nanos,
            long maxNanos
    ) {
        public Summary(
                long count,
                long minNanos,
                double meanNanos,
                long p50Nanos,
                long p99Nanos,
                long p999Nanos,
                long maxNanos
        ) {
            this(count, minNanos, meanNanos, p50Nanos, p99Nanos, p99Nanos, p999Nanos, maxNanos);
        }

        public double minMicros() { return minNanos / 1_000.0; }
        public double meanMicros() { return meanNanos / 1_000.0; }
        public double p50Micros() { return p50Nanos / 1_000.0; }
        public double p95Micros() { return p95Nanos / 1_000.0; }
        public double p99Micros() { return p99Nanos / 1_000.0; }
        public double p999Micros() { return p999Nanos / 1_000.0; }
        public double maxMicros() { return maxNanos / 1_000.0; }
    }
}
