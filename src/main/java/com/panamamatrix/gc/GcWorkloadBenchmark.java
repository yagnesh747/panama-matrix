package com.panamamatrix.gc;

import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.pricing.VectorizedPricingEngine;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.SplittableRandom;

/**
 * Controlled workload runner to compare Garbage Collectors (Generational ZGC vs G1GC vs ParallelGC)
 * across heap sizes and on-heap vs off-heap pricing allocations.
 *
 * <p>Reports real wall-clock time, throughput, iteration latency (p50/p95/p99), and observed
 * GC pause counts, total pause time, and max/p99 pause durations from {@link GcMonitor}.
 */
public final class GcWorkloadBenchmark {

    private static volatile Object blackhole;

    private GcWorkloadBenchmark() {
    }

    public static void main(String[] args) {
        int iterations = args.length > 0 ? Integer.parseInt(args[0]) : 600;
        int batchSize = args.length > 1 ? Integer.parseInt(args[1]) : 16_384;
        boolean allocateOnHeapChurn = args.length <= 2 || Boolean.parseBoolean(args[2]);

        run(iterations, batchSize, allocateOnHeapChurn);
    }

    public static GcWorkloadResult run(int iterations, int batchSize, boolean allocateOnHeapChurn) {
        if (iterations <= 0 || batchSize <= 0) {
            throw new IllegalArgumentException("iterations and batchSize must be > 0");
        }

        SplittableRandom rng = new SplittableRandom(2026L);
        float[] s = new float[batchSize];
        float[] k = new float[batchSize];
        float[] r = new float[batchSize];
        float[] v = new float[batchSize];
        float[] t = new float[batchSize];
        float[] out = new float[batchSize];
        for (int i = 0; i < batchSize; i++) {
            s[i] = (float) rng.nextDouble(70.0, 130.0);
            k[i] = (float) rng.nextDouble(70.0, 130.0);
            r[i] = (float) rng.nextDouble(0.0, 0.10);
            v[i] = (float) rng.nextDouble(0.05, 0.60);
            t[i] = (float) rng.nextDouble(0.10, 2.5);
        }

        // Warmup
        for (int i = 0; i < 40; i++) {
            VectorizedPricingEngine.priceBatch(s, k, r, v, t, OptionType.CALL, out);
        }

        long[] iterLatencies = new long[iterations];
        long totalAllocatedObjects = 0L;
        long totalOptionsPriced = 0L;
        long startNanos;
        long elapsedNanos;
        GcMonitor.GcSnapshot before;
        GcMonitor.DeltaStats delta;
        GcMonitor.GcSnapshot after;

        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(16L * MemoryConfig.ONE_MIB));
             GcMonitor monitor = new GcMonitor()) {
            MemorySegment ss = copyToSlice(mgr, s);
            MemorySegment sk = copyToSlice(mgr, k);
            MemorySegment sr = copyToSlice(mgr, r);
            MemorySegment sv = copyToSlice(mgr, v);
            MemorySegment st = copyToSlice(mgr, t);
            MemorySegment so = mgr.allocateFloatArraySlice(batchSize);

            // Short-lived ring simulating moderate heap churn (tick envelopes / risk report DTOs)
            byte[][] retentionRing = allocateOnHeapChurn ? new byte[256][] : null;

            monitor.resetObservedPauses();
            before = GcMonitor.capture();
            startNanos = System.nanoTime();

            for (int i = 0; i < iterations; i++) {
                long t0 = System.nanoTime();

                if (allocateOnHeapChurn) {
                    // Allocate ~1.5 MiB/iter of transient short-lived objects + ~64 KiB longer-lived churn
                    for (int c = 0; c < 64; c++) {
                        blackhole = new byte[24 * 1024];
                        totalAllocatedObjects++;
                    }
                    retentionRing[i & 255] = new byte[64 * 1024];
                    totalAllocatedObjects++;
                }

                VectorizedPricingEngine.priceBatchOffHeap(ss, sk, sr, sv, st, OptionType.CALL, so, batchSize);
                totalOptionsPriced += batchSize;
                iterLatencies[i] = System.nanoTime() - t0;
            }

            elapsedNanos = System.nanoTime() - startNanos;
            delta = monitor.deltaSince(before);
            after = GcMonitor.capture();
        }

        java.util.Arrays.sort(iterLatencies);
        double p50Ms = iterLatencies[Math.min(iterations - 1, (int) (iterations * 0.50))] / 1_000_000.0;
        double p95Ms = iterLatencies[Math.min(iterations - 1, (int) (iterations * 0.95))] / 1_000_000.0;
        double p99Ms = iterLatencies[Math.min(iterations - 1, (int) (iterations * 0.99))] / 1_000_000.0;
        double maxMs = iterLatencies[iterations - 1] / 1_000_000.0;
        double elapsedMs = elapsedNanos / 1_000_000.0;
        double optsPerSec = (totalOptionsPriced * 1_000_000_000.0) / Math.max(1L, elapsedNanos);

        GcWorkloadResult res = new GcWorkloadResult(
                after.collectorFamily(),
                after.heapMaxMiB(),
                iterations,
                batchSize,
                allocateOnHeapChurn,
                totalAllocatedObjects,
                elapsedMs,
                optsPerSec,
                p50Ms,
                p95Ms,
                p99Ms,
                maxMs,
                delta.pauseCount(),
                delta.pauseTotalMillis(),
                delta.maxObservedPauseMillis(),
                delta.p99ObservedPauseMillis(),
                delta.cycleCount(),
                delta.cycleTotalMillis()
        );

        System.out.printf(
                "GC=%s | HeapMax=%.0fMiB | Churn=%s | Elapsed=%.1fms | Opts/s=%,.0f | Iter(ms): p50=%.3f p95=%.3f p99=%.3f max=%.3f | Pauses=%d (total=%dms, max=%.1fms, p99=%.1fms) | Cycles=%d (%dms)%n",
                res.collector(), res.heapMaxMiB(), res.onHeapChurn(), res.elapsedMillis(), res.optionsPerSecond(),
                res.p50Ms(), res.p95Ms(), res.p99Ms(), res.maxMs(),
                res.pauseCount(), res.pauseTotalMs(), res.maxPauseMs(), res.p99PauseMs(),
                res.cycleCount(), res.cycleTotalMs()
        );
        return res;
    }

    private static MemorySegment copyToSlice(OffHeapMemoryManager mgr, float[] src) {
        MemorySegment slice = mgr.allocateFloatArraySlice(src.length);
        MemorySegment.copy(src, 0, slice, ValueLayout.JAVA_FLOAT, 0, src.length);
        return slice;
    }

    public record GcWorkloadResult(
            String collector,
            double heapMaxMiB,
            int iterations,
            int batchSize,
            boolean onHeapChurn,
            long allocatedObjects,
            double elapsedMillis,
            double optionsPerSecond,
            double p50Ms,
            double p95Ms,
            double p99Ms,
            double maxMs,
            long pauseCount,
            long pauseTotalMs,
            double maxPauseMs,
            double p99PauseMs,
            long cycleCount,
            long cycleTotalMs
    ) {
    }
}
