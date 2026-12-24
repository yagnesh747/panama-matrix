package com.panamamatrix.pricing;

import com.panamamatrix.gc.GcMonitor;
import com.panamamatrix.marketdata.BackpressurePolicy;
import com.panamamatrix.marketdata.MarketDataPipeline;
import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.ExecutionMode;
import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.PricingResult;
import com.panamamatrix.model.SymbolRegistry;
import com.panamamatrix.nativeinterop.NativeMathOps;
import com.panamamatrix.simulation.MonteCarloEngine;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Unified lifecycle facade integrating all PanamaMatrix modules:
 * off-heap memory, Black-Scholes, Monte Carlo, SIMD, Native C (FFM),
 * Greeks, LMAX Disruptor market data pipeline, and GC monitoring.
 */
public final class PricingEngineService implements AutoCloseable {

    private boolean running;
    private OptionParams activeInstrument = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
    private int mcPaths = 1_000_000;
    private long mcSeed = 42L;
    private boolean mcAntithetic = true;
    private ExecutionMode executionMode = ExecutionMode.SIMD;
    private OffHeapMemoryManager managedMemory;
    private final GcMonitor gcMonitor = new GcMonitor();

    public record BatchPricingSummary(
            ExecutionMode mode,
            OptionType type,
            int batchSize,
            long elapsedNanos,
            double throughputOptionsPerSec,
            float sampleFirstPrice,
            float maxAbsDiffVsScalar
    ) {
        public double elapsedMillis() {
            return elapsedNanos / 1_000_000.0;
        }
    }

    public synchronized void start() {
        if (!running) {
            running = true;
        }
    }

    public synchronized void stop() {
        if (managedMemory != null) {
            managedMemory.close();
            managedMemory = null;
        }
        running = false;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    public synchronized OptionParams activeInstrument() {
        return activeInstrument;
    }

    public synchronized void configureInstrument(OptionParams params) {
        if (params == null) {
            throw new IllegalArgumentException("OptionParams must not be null");
        }
        this.activeInstrument = params;
    }

    public synchronized void configureMonteCarlo(int paths, long seed, boolean antithetic) {
        if (paths <= 0) {
            throw new IllegalArgumentException("Monte Carlo paths must be > 0, got: " + paths);
        }
        this.mcPaths = paths;
        this.mcSeed = seed;
        this.mcAntithetic = antithetic;
    }

    public synchronized int mcPaths() {
        return mcPaths;
    }

    public synchronized long mcSeed() {
        return mcSeed;
    }

    public synchronized boolean mcAntithetic() {
        return mcAntithetic;
    }

    public synchronized ExecutionMode executionMode() {
        return executionMode;
    }

    public synchronized void setExecutionMode(ExecutionMode mode) {
        if (mode == null) {
            throw new IllegalArgumentException("ExecutionMode must not be null");
        }
        if (mode == ExecutionMode.NATIVE_C && !NativeMathOps.isAvailable()) {
            throw new IllegalStateException("NATIVE_C mode requested, but native library is unavailable: "
                    + NativeMathOps.statusSummary());
        }
        this.executionMode = mode;
    }

    public synchronized OffHeapMemoryManager allocateOffHeap(long bytes, boolean shared, boolean allowLarge) {
        if (managedMemory != null) {
            managedMemory.close();
        }
        MemoryConfig cfg = allowLarge
                ? MemoryConfig.optInLarge(bytes, shared)
                : (shared ? MemoryConfig.defaultShared(bytes) : MemoryConfig.defaultConfined(bytes));
        managedMemory = new OffHeapMemoryManager(cfg);
        return managedMemory;
    }

    public synchronized long allocatedOffHeapBytes() {
        return managedMemory == null ? 0L : managedMemory.capacityBytes();
    }

    public synchronized PricingResult priceAnalytical() {
        return BlackScholesPricer.priceWithStats(activeInstrument);
    }

    public synchronized PricingResult priceMonteCarlo() {
        return MonteCarloEngine.priceScalar(activeInstrument, mcPaths, mcSeed, mcAntithetic);
    }

    public synchronized GreeksResult calculateGreeks() {
        return GreeksCalculator.calculate(activeInstrument);
    }

    public synchronized GreeksResult calculateFiniteDifferenceGreeks() {
        return GreeksCalculator.calculateFiniteDifference(activeInstrument);
    }

    /**
     * Executes batch Black-Scholes pricing using the selected {@link ExecutionMode}
     * ({@code SCALAR}, {@code SIMD}, or {@code NATIVE_C}) and compares numerical accuracy
     * against the double-precision scalar reference.
     */
    public BatchPricingSummary priceBatch(int batchSize, OptionType type, ExecutionMode mode, long seed) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be > 0, got: " + batchSize);
        }
        if (mode == null) {
            throw new IllegalArgumentException("mode must not be null");
        }
        if (type == null) {
            throw new IllegalArgumentException("type must not be null");
        }
        if (mode == ExecutionMode.NATIVE_C && !NativeMathOps.isAvailable()) {
            throw new IllegalStateException("Native C library unavailable: " + NativeMathOps.statusSummary());
        }

        SplittableRandom rng = new SplittableRandom(seed);
        float[] s = new float[batchSize];
        float[] k = new float[batchSize];
        float[] r = new float[batchSize];
        float[] v = new float[batchSize];
        float[] t = new float[batchSize];
        float[] ref = new float[batchSize];
        float[] out = new float[batchSize];
        for (int i = 0; i < batchSize; i++) {
            s[i] = (float) rng.nextDouble(70.0, 130.0);
            k[i] = (float) rng.nextDouble(70.0, 130.0);
            r[i] = (float) rng.nextDouble(0.0, 0.10);
            v[i] = (float) rng.nextDouble(0.05, 0.60);
            t[i] = (float) rng.nextDouble(0.10, 2.5);
        }

        BlackScholesPricer.priceBatchScalar(s, k, r, v, t, type, ref);

        long startNanos;
        long elapsedNanos;
        switch (mode) {
            case SCALAR -> {
                startNanos = System.nanoTime();
                BlackScholesPricer.priceBatchScalar(s, k, r, v, t, type, out);
                elapsedNanos = System.nanoTime() - startNanos;
            }
            case SIMD -> {
                long segBytes = 6L * ((long) batchSize * Float.BYTES + 64L);
                try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(
                        segBytes > MemoryConfig.LARGE_ALLOCATION_THRESHOLD_BYTES
                                ? MemoryConfig.optInLarge(segBytes, false)
                                : MemoryConfig.defaultConfined(Math.max(segBytes, 4096L)))) {
                    MemorySegment ss = copyToSlice(mgr, s);
                    MemorySegment sk = copyToSlice(mgr, k);
                    MemorySegment sr = copyToSlice(mgr, r);
                    MemorySegment sv = copyToSlice(mgr, v);
                    MemorySegment st = copyToSlice(mgr, t);
                    MemorySegment so = mgr.allocateFloatArraySlice(batchSize);

                    startNanos = System.nanoTime();
                    VectorizedPricingEngine.priceBatchOffHeap(ss, sk, sr, sv, st, type, so, batchSize);
                    elapsedNanos = System.nanoTime() - startNanos;
                    MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, out, 0, batchSize);
                }
            }
            case NATIVE_C -> {
                long segBytes = 6L * ((long) batchSize * Float.BYTES + 64L);
                try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(
                        segBytes > MemoryConfig.LARGE_ALLOCATION_THRESHOLD_BYTES
                                ? MemoryConfig.optInLarge(segBytes, false)
                                : MemoryConfig.defaultConfined(Math.max(segBytes, 4096L)))) {
                    MemorySegment ss = copyToSlice(mgr, s);
                    MemorySegment sk = copyToSlice(mgr, k);
                    MemorySegment sr = copyToSlice(mgr, r);
                    MemorySegment sv = copyToSlice(mgr, v);
                    MemorySegment st = copyToSlice(mgr, t);
                    MemorySegment so = mgr.allocateFloatArraySlice(batchSize);

                    startNanos = System.nanoTime();
                    if (type == OptionType.CALL) {
                        NativeMathOps.bsCallBatch(ss, sk, sr, sv, st, so, batchSize);
                    } else {
                        NativeMathOps.bsPutBatch(ss, sk, sr, sv, st, so, batchSize);
                    }
                    elapsedNanos = System.nanoTime() - startNanos;
                    MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, out, 0, batchSize);
                }
            }
            default -> throw new IllegalStateException("Unhandled mode: " + mode);
        }

        float maxDiff = 0.0f;
        for (int i = 0; i < batchSize; i++) {
            float diff = Math.abs(out[i] - ref[i]);
            if (diff > maxDiff) maxDiff = diff;
        }
        double throughput = elapsedNanos > 0 ? (batchSize * 1_000_000_000.0) / elapsedNanos : 0.0;
        return new BatchPricingSummary(mode, type, batchSize, elapsedNanos, throughput, out[0], maxDiff);
    }

    public record BackendBatchResult(
            String mode,
            OptionType type,
            int batchSize,
            long elapsedNanos,
            double throughputOptionsPerSec,
            double speedupVsScalar,
            float sampleFirstPrice,
            float maxAbsDiffVsScalar
    ) {
        public double elapsedMillis() {
            return elapsedNanos / 1_000_000.0;
        }
    }

    /**
     * Benchmarks all 4 backends (Java Scalar, Java SIMD Array, Java SIMD Off-Heap, Native C FFM)
     * on the exact same randomly generated option inputs, with optional warmup iterations for steady-state timing.
     */
    public List<BackendBatchResult> compareAllBackends(int batchSize, OptionType type, long seed, boolean warmup) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be > 0, got: " + batchSize);
        }
        if (type == null) {
            throw new IllegalArgumentException("type must not be null");
        }
        SplittableRandom rng = new SplittableRandom(seed);
        float[] s = new float[batchSize];
        float[] k = new float[batchSize];
        float[] r = new float[batchSize];
        float[] v = new float[batchSize];
        float[] t = new float[batchSize];
        float[] ref = new float[batchSize];
        float[] out = new float[batchSize];
        for (int i = 0; i < batchSize; i++) {
            s[i] = (float) rng.nextDouble(70.0, 130.0);
            k[i] = (float) rng.nextDouble(70.0, 130.0);
            r[i] = (float) rng.nextDouble(0.0, 0.10);
            v[i] = (float) rng.nextDouble(0.05, 0.60);
            t[i] = (float) rng.nextDouble(0.10, 2.5);
        }

        BlackScholesPricer.priceBatchScalar(s, k, r, v, t, type, ref);
        List<BackendBatchResult> results = new java.util.ArrayList<>(4);

        long segBytes = 6L * ((long) batchSize * Float.BYTES + 64L);
        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(
                segBytes > MemoryConfig.LARGE_ALLOCATION_THRESHOLD_BYTES
                        ? MemoryConfig.optInLarge(segBytes, false)
                        : MemoryConfig.defaultConfined(Math.max(segBytes, 4096L)))) {
            MemorySegment ss = copyToSlice(mgr, s);
            MemorySegment sk = copyToSlice(mgr, k);
            MemorySegment sr = copyToSlice(mgr, r);
            MemorySegment sv = copyToSlice(mgr, v);
            MemorySegment st = copyToSlice(mgr, t);
            MemorySegment so = mgr.allocateFloatArraySlice(batchSize);

            int runs = warmup ? 3 : 1;
            int warm = warmup ? 2 : 0;

            // 1. Java Scalar
            for (int w = 0; w < warm; w++) {
                BlackScholesPricer.priceBatchScalar(s, k, r, v, t, type, out);
            }
            long scalarNs = Long.MAX_VALUE;
            for (int i = 0; i < runs; i++) {
                long t0 = System.nanoTime();
                BlackScholesPricer.priceBatchScalar(s, k, r, v, t, type, out);
                scalarNs = Math.min(scalarNs, System.nanoTime() - t0);
            }
            results.add(buildBackendResult("SCALAR", type, batchSize, scalarNs, scalarNs, out[0], maxDiff(out, ref)));

            // 2. Java SIMD Array
            for (int w = 0; w < warm; w++) {
                VectorizedPricingEngine.priceBatch(s, k, r, v, t, type, out);
            }
            long simdArrNs = Long.MAX_VALUE;
            for (int i = 0; i < runs; i++) {
                long t0 = System.nanoTime();
                VectorizedPricingEngine.priceBatch(s, k, r, v, t, type, out);
                simdArrNs = Math.min(simdArrNs, System.nanoTime() - t0);
            }
            results.add(buildBackendResult("SIMD_ARRAY", type, batchSize, simdArrNs, scalarNs, out[0], maxDiff(out, ref)));

            // 3. Java SIMD Off-Heap (MemorySegment)
            for (int w = 0; w < warm; w++) {
                VectorizedPricingEngine.priceBatchOffHeap(ss, sk, sr, sv, st, type, so, batchSize);
            }
            long simdSegNs = Long.MAX_VALUE;
            for (int i = 0; i < runs; i++) {
                long t0 = System.nanoTime();
                VectorizedPricingEngine.priceBatchOffHeap(ss, sk, sr, sv, st, type, so, batchSize);
                simdSegNs = Math.min(simdSegNs, System.nanoTime() - t0);
            }
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, out, 0, batchSize);
            results.add(buildBackendResult("SIMD_OFFHEAP", type, batchSize, simdSegNs, scalarNs, out[0], maxDiff(out, ref)));

            // 4. Native C FFM
            if (NativeMathOps.isAvailable()) {
                for (int w = 0; w < warm; w++) {
                    if (type == OptionType.CALL) {
                        NativeMathOps.bsCallBatch(ss, sk, sr, sv, st, so, batchSize);
                    } else {
                        NativeMathOps.bsPutBatch(ss, sk, sr, sv, st, so, batchSize);
                    }
                }
                long natNs = Long.MAX_VALUE;
                for (int i = 0; i < runs; i++) {
                    long t0 = System.nanoTime();
                    if (type == OptionType.CALL) {
                        NativeMathOps.bsCallBatch(ss, sk, sr, sv, st, so, batchSize);
                    } else {
                        NativeMathOps.bsPutBatch(ss, sk, sr, sv, st, so, batchSize);
                    }
                    natNs = Math.min(natNs, System.nanoTime() - t0);
                }
                MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, out, 0, batchSize);
                results.add(buildBackendResult("NATIVE_C", type, batchSize, natNs, scalarNs, out[0], maxDiff(out, ref)));
            }
        }
        return results;
    }

    private static BackendBatchResult buildBackendResult(
            String mode, OptionType type, int batchSize, long elapsedNs, long scalarNs, float first, float maxDiff) {
        long safeNs = Math.max(1L, elapsedNs);
        double tp = (batchSize * 1_000_000_000.0) / safeNs;
        double speedup = (double) scalarNs / safeNs;
        return new BackendBatchResult(mode, type, batchSize, safeNs, tp, speedup, first, maxDiff);
    }

    private static float maxDiff(float[] out, float[] ref) {
        float max = 0.0f;
        for (int i = 0; i < out.length; i++) {
            float d = Math.abs(out[i] - ref[i]);
            if (d > max) max = d;
        }
        return max;
    }

    public synchronized void releaseOffHeap() {
        if (managedMemory != null) {
            managedMemory.close();
            managedMemory = null;
        }
    }

    public MarketDataPipeline.PipelineReport runPipeline(
            int ticks,
            int ringSize,
            int storeCapacity,
            BackpressurePolicy policy,
            String waitStrategyName,
            OptionType type,
            long seed
    ) {
        List<String> tickers = List.of("AAPL", "MSFT", "GOOG", "NVDA", "META", "AMZN");
        double[] initSpots = {185.0, 410.0, 175.0, 130.0, 520.0, 180.0};
        SymbolRegistry registry = new SymbolRegistry(tickers);
        var specs = MarketDataPipeline.defaultSpecs(initSpots, type);

        try (MarketDataPipeline pipeline = new MarketDataPipeline(
                registry,
                specs,
                ringSize,
                storeCapacity,
                Math.min(ticks, 500_000),
                policy,
                MarketDataPipeline.parseWaitStrategy(waitStrategyName)
        )) {
            return pipeline.runMockSimulation(ticks, seed, initSpots);
        }
    }

    public GcMonitor.GcSnapshot gcSnapshot() {
        return GcMonitor.capture();
    }

    public GcMonitor gcMonitor() {
        return gcMonitor;
    }

    private static MemorySegment copyToSlice(OffHeapMemoryManager mgr, float[] src) {
        MemorySegment slice = mgr.allocateFloatArraySlice(src.length);
        MemorySegment.copy(src, 0, slice, ValueLayout.JAVA_FLOAT, 0, src.length);
        return slice;
    }

    @Override
    public synchronized void close() {
        stop();
        gcMonitor.close();
    }
}
