package com.panamamatrix.web;

import com.panamamatrix.marketdata.BackpressurePolicy;
import com.panamamatrix.marketdata.MarketDataPipeline;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.SymbolRegistry;

import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * Manages a continuous mock market data feed streaming through the real LMAX Disruptor
 * {@link MarketDataPipeline} and {@link com.panamamatrix.marketdata.OffHeapTickStore}.
 * Allows the dashboard to start/stop/inspect real-time symbol updates, ring buffer utilization,
 * dropped ticks, and latency percentiles without blocking HTTP request threads.
 */
public final class LiveMarketFeed implements AutoCloseable {

    private static final List<String> TICKERS = List.of("AAPL", "MSFT", "GOOG", "NVDA", "META", "AMZN");
    private static final double[] BASE_SPOTS = {185.0, 410.0, 175.0, 130.0, 520.0, 180.0};

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong incomingCount = new AtomicLong(0L);
    private volatile int ticksPerSecond = 2_000;
    private volatile long startedAtMillis = 0L;
    private volatile OptionType optionType = OptionType.CALL;
    private volatile BackpressurePolicy policy = BackpressurePolicy.DROP_NEW;
    private volatile MarketDataPipeline pipeline;
    private volatile Thread publisherThread;
    private final double[] prevSpots = BASE_SPOTS.clone();

    public record LiveState(
            boolean running,
            int ticksPerSecond,
            OptionType optionType,
            BackpressurePolicy policy,
            int ringSize,
            long ringRemaining,
            double ringUtilizationPct,
            long incomingTicks,
            long publishedTicks,
            long processedTicks,
            long droppedTicks,
            long offHeapStored,
            long offHeapBytes,
            long uptimeMillis,
            long minLatencyUs,
            double p50QueueUs,
            double p95QueueUs,
            double p99QueueUs,
            double p50ComputeUs,
            double p95ComputeUs,
            double p99ComputeUs,
            double p50E2eUs,
            double p95E2eUs,
            double p99E2eUs,
            List<TickerSnapshot> tickers
    ) {
    }

    public record TickerSnapshot(
            String symbol,
            double spot,
            double prevSpot,
            int volume,
            long timestampEpochMs,
            double optionPrice,
            double delta,
            double gamma,
            double vega,
            double thetaDay
    ) {
    }

    public synchronized void start(int rateTicksPerSec, OptionType type, BackpressurePolicy backpressure, int ringSize) {
        if (running.get()) {
            stop();
        }
        int safeRate = Math.max(10, Math.min(250_000, rateTicksPerSec));
        int safeRing = (ringSize >= 64 && Integer.bitCount(ringSize) == 1) ? ringSize : 4096;
        this.ticksPerSecond = safeRate;
        this.optionType = type != null ? type : OptionType.CALL;
        this.policy = backpressure != null ? backpressure : BackpressurePolicy.DROP_NEW;
        this.incomingCount.set(0L);
        System.arraycopy(BASE_SPOTS, 0, prevSpots, 0, BASE_SPOTS.length);

        SymbolRegistry registry = new SymbolRegistry(TICKERS);
        var specs = MarketDataPipeline.defaultSpecs(BASE_SPOTS, this.optionType);
        MarketDataPipeline p = new MarketDataPipeline(
                registry,
                specs,
                safeRing,
                131_072,
                100_000,
                this.policy,
                MarketDataPipeline.parseWaitStrategy("YIELDING")
        );
        p.start();
        this.pipeline = p;
        this.startedAtMillis = System.currentTimeMillis();
        this.running.set(true);

        Thread t = new Thread(() -> publishLoop(p, safeRate), "panama-live-feed");
        t.setDaemon(true);
        this.publisherThread = t;
        t.start();
    }

    private void publishLoop(MarketDataPipeline p, int rate) {
        SplittableRandom rng = new SplittableRandom(System.nanoTime());
        double[] spots = BASE_SPOTS.clone();
        long intervalNanos = Math.max(1L, 1_000_000_000L / rate);
        int symCount = TICKERS.size();
        int idx = 0;
        long nextTickAt = System.nanoTime();

        while (running.get()) {
            int batch = rate >= 10_000 ? 64 : (rate >= 2_000 ? 8 : 1);
            for (int b = 0; b < batch && running.get(); b++) {
                int id = idx % symCount;
                idx++;
                double drift = (rng.nextDouble() - 0.5) * 0.0025;
                spots[id] = Math.max(1.0, spots[id] * (1.0 + drift));
                int vol = 100 + rng.nextInt(1_900);
                incomingCount.incrementAndGet();
                p.producer().publish(id, spots[id], System.currentTimeMillis(), vol);
            }
            nextTickAt += intervalNanos * batch;
            long wait = nextTickAt - System.nanoTime();
            if (wait > 50_000L) {
                LockSupport.parkNanos(wait);
            } else if (wait < -TimeUnit.MILLISECONDS.toNanos(50)) {
                nextTickAt = System.nanoTime();
            }
        }
    }

    public synchronized void stop() {
        running.set(false);
        Thread t = publisherThread;
        publisherThread = null;
        if (t != null) {
            try {
                t.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        MarketDataPipeline p = pipeline;
        pipeline = null;
        if (p != null) {
            p.close();
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public LiveState snapshot() {
        MarketDataPipeline p = pipeline;
        if (p == null) {
            return new LiveState(
                    false, ticksPerSecond, optionType, policy,
                    0, 0, 0.0,
                    0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    List.of()
            );
        }

        int ringSize = p.ringBufferSize();
        long remaining = p.ringRemainingCapacity();
        long used = Math.max(0L, ringSize - remaining);
        double utilPct = ringSize > 0 ? (used * 100.0) / ringSize : 0.0;

        var q = p.queueLatencyHistogram().summarize();
        var c = p.computeLatencyHistogram().summarize();
        var e = p.latencyHistogram().summarize();

        List<TickerSnapshot> list = new java.util.ArrayList<>(TICKERS.size());
        for (int i = 0; i < TICKERS.size(); i++) {
            double spot = p.consumer().latestPrice(i);
            if (spot <= 0.0) spot = BASE_SPOTS[i];
            double prev = prevSpots[i];
            prevSpots[i] = spot;
            list.add(new TickerSnapshot(
                    TICKERS.get(i),
                    spot,
                    prev,
                    p.consumer().latestVolume(i),
                    p.consumer().latestTimestampNanos(i),
                    p.consumer().latestOptionPrice(i),
                    p.consumer().latestDelta(i),
                    p.consumer().latestGamma(i),
                    p.consumer().latestVega(i),
                    p.consumer().latestThetaPerDay(i)
            ));
        }

        return new LiveState(
                running.get(),
                ticksPerSecond,
                optionType,
                policy,
                ringSize,
                remaining,
                utilPct,
                incomingCount.get(),
                p.producer().publishedCount(),
                p.consumer().processedCount(),
                p.producer().droppedCount(),
                p.tickStore().totalStored(),
                p.tickStore().capacityBytes(),
                running.get() ? Math.max(0L, System.currentTimeMillis() - startedAtMillis) : 0L,
                e.minNanos() / 1_000L,
                q.p50Micros(), q.p95Micros(), q.p99Micros(),
                c.p50Micros(), c.p95Micros(), c.p99Micros(),
                e.p50Micros(), e.p95Micros(), e.p99Micros(),
                list
        );
    }

    @Override
    public void close() {
        stop();
    }
}
