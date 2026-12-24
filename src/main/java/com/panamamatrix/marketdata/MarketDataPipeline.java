package com.panamamatrix.marketdata;

import com.lmax.disruptor.BlockingWaitStrategy;
import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.TimeoutException;
import com.lmax.disruptor.WaitStrategy;
import com.lmax.disruptor.YieldingWaitStrategy;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import com.panamamatrix.gc.GcMonitor;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.SymbolRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end Disruptor market data pipeline: ingest -> off-heap store -> fused price &amp; Greeks -> report.
 * Distinguishes queueing latency, pure compute latency, and end-to-end latency, and captures GC deltas.
 */
public final class MarketDataPipeline implements AutoCloseable {

    private final SymbolRegistry symbols;
    private final OffHeapTickStore tickStore;
    private final LatencyHistogram endToEndLatency;
    private final LatencyHistogram queueLatency;
    private final LatencyHistogram computeLatency;
    private final Disruptor<MarketDataEvent> disruptor;
    private final MarketDataProducer producer;
    private final MarketDataConsumer consumer;
    private boolean started;
    private boolean closed;

    public record PipelineReport(
            int totalTicksRequested,
            long publishedTicks,
            long droppedTicks,
            long processedTicks,
            long offHeapTicksStored,
            long elapsedNanos,
            double throughputTicksPerSec,
            BackpressurePolicy backpressurePolicy,
            LatencyHistogram.Summary latencySummary,
            LatencyHistogram.Summary queueLatencySummary,
            LatencyHistogram.Summary computeLatencySummary,
            GcMonitor.DeltaStats gcDelta,
            List<SymbolSnapshot> snapshots
    ) {
        public double elapsedMillis() {
            return elapsedNanos / 1_000_000.0;
        }
    }

    public record SymbolSnapshot(
            String symbol,
            double lastSpot,
            double optionPrice,
            double delta,
            double gamma,
            double vega,
            double thetaPerDay
    ) {
    }

    public MarketDataPipeline(
            SymbolRegistry symbols,
            MarketDataConsumer.InstrumentSpec[] instruments,
            int ringBufferSize,
            int offHeapTickCapacity,
            int maxLatencySamples,
            BackpressurePolicy policy,
            WaitStrategy waitStrategy
    ) {
        if (ringBufferSize <= 0 || Integer.bitCount(ringBufferSize) != 1) {
            throw new IllegalArgumentException("ringBufferSize must be a positive power of 2, got: " + ringBufferSize);
        }
        this.symbols = symbols;
        this.tickStore = new OffHeapTickStore(offHeapTickCapacity);
        this.endToEndLatency = new LatencyHistogram(maxLatencySamples);
        this.queueLatency = new LatencyHistogram(maxLatencySamples);
        this.computeLatency = new LatencyHistogram(maxLatencySamples);
        this.consumer = new MarketDataConsumer(tickStore, instruments, endToEndLatency, queueLatency, computeLatency);

        AtomicInteger threadNum = new AtomicInteger(1);
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "panama-disruptor-" + threadNum.getAndIncrement());
            t.setDaemon(true);
            return t;
        };

        this.disruptor = new Disruptor<>(
                MarketDataEvent::new,
                ringBufferSize,
                tf,
                ProducerType.SINGLE,
                waitStrategy != null ? waitStrategy : new YieldingWaitStrategy()
        );
        this.disruptor.handleEventsWith(consumer);
        RingBuffer<MarketDataEvent> ringBuffer = this.disruptor.getRingBuffer();
        this.producer = new MarketDataProducer(ringBuffer, policy);
    }

    public void start() {
        if (!started) {
            disruptor.start();
            started = true;
        }
    }

    public MarketDataProducer producer() {
        return producer;
    }

    public MarketDataConsumer consumer() {
        return consumer;
    }

    public OffHeapTickStore tickStore() {
        return tickStore;
    }

    public RingBuffer<MarketDataEvent> ringBuffer() {
        return disruptor.getRingBuffer();
    }

    public int ringBufferSize() {
        return disruptor.getRingBuffer().getBufferSize();
    }

    public long ringRemainingCapacity() {
        return disruptor.getRingBuffer().remainingCapacity();
    }

    public SymbolRegistry symbols() {
        return symbols;
    }

    public LatencyHistogram latencyHistogram() {
        return endToEndLatency;
    }

    public LatencyHistogram queueLatencyHistogram() {
        return queueLatency;
    }

    public LatencyHistogram computeLatencyHistogram() {
        return computeLatency;
    }

    /**
     * Generates mock ticks for multiple instruments using a deterministic seed and runs the
     * full ingest -&gt; store -&gt; fused price/Greeks pipeline end to end.
     */
    public PipelineReport runMockSimulation(int totalTicks, long seed, double[] initialSpots) {
        start();
        SplittableRandom rng = new SplittableRandom(seed);
        int symCount = symbols.size();
        double[] spots = initialSpots.clone();

        GcMonitor.DeltaStats gcDelta;
        long startNanos;
        long elapsedNanos;
        long expected;
        try (GcMonitor gcMonitor = new GcMonitor()) {
            GcMonitor.GcSnapshot gcBefore = GcMonitor.capture();
            startNanos = System.nanoTime();
            for (int i = 0; i < totalTicks; i++) {
                int id = i % symCount;
                double shock = (rng.nextDouble() - 0.5) * 0.004;
                spots[id] = Math.max(1.0, spots[id] * (1.0 + shock));
                int volume = 100 + rng.nextInt(900);
                producer.publish(id, spots[id], System.nanoTime(), volume);
            }

            expected = producer.publishedCount();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (consumer.processedCount() < expected && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            elapsedNanos = System.nanoTime() - startNanos;
            gcDelta = gcMonitor.deltaSince(gcBefore);
        }

        long processed = consumer.processedCount();
        double throughput = elapsedNanos > 0 ? (processed * 1_000_000_000.0) / elapsedNanos : 0.0;

        List<SymbolSnapshot> snapshots = new ArrayList<>(symCount);
        for (int id = 0; id < symCount; id++) {
            snapshots.add(new SymbolSnapshot(
                    symbols.symbolOf(id),
                    consumer.latestPrice(id),
                    consumer.latestOptionPrice(id),
                    consumer.latestDelta(id),
                    consumer.latestGamma(id),
                    consumer.latestVega(id),
                    consumer.latestThetaPerDay(id)
            ));
        }

        return new PipelineReport(
                totalTicks,
                expected,
                producer.droppedCount(),
                processed,
                tickStore.totalStored(),
                elapsedNanos,
                throughput,
                producer.policy(),
                endToEndLatency.summarize(),
                queueLatency.summarize(),
                computeLatency.summarize(),
                gcDelta,
                snapshots
        );
    }

    public static WaitStrategy parseWaitStrategy(String name) {
        if (name == null || name.isBlank()) {
            return new YieldingWaitStrategy();
        }
        return switch (name.trim().toUpperCase(Locale.ROOT)) {
            case "BLOCKING" -> new BlockingWaitStrategy();
            case "YIELDING" -> new YieldingWaitStrategy();
            case "BUSY_SPIN", "BUSYSPIN" -> new BusySpinWaitStrategy();
            default -> throw new IllegalArgumentException("Unknown wait strategy: " + name);
        };
    }

    public static MarketDataConsumer.InstrumentSpec[] defaultSpecs(double[] spots, OptionType type) {
        MarketDataConsumer.InstrumentSpec[] specs = new MarketDataConsumer.InstrumentSpec[spots.length];
        for (int i = 0; i < spots.length; i++) {
            specs[i] = new MarketDataConsumer.InstrumentSpec(spots[i], 0.05, 0.22, 0.5, type);
        }
        return specs;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (started) {
            try {
                disruptor.shutdown(5, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                disruptor.halt();
            }
        }
        tickStore.close();
    }
}
