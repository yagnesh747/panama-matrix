package com.panamamatrix.marketdata;

import com.lmax.disruptor.EventHandler;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.pricing.GreeksCalculator;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Single-threaded Disruptor consumer optimized for zero per-tick allocation:
 * <ol>
 *     <li>Stores incoming ticks directly off-heap in {@link OffHeapTickStore},</li>
 *     <li>Computes Black-Scholes price and all Greeks in a single fused pass via
 *         {@link GreeksCalculator#calculatePriceAndGreeksInto} (zero record allocation),</li>
 *     <li>Records separate queueing, compute, and end-to-end latencies.</li>
 * </ol>
 */
public final class MarketDataConsumer implements EventHandler<MarketDataEvent> {

    private final OffHeapTickStore tickStore;
    private final InstrumentSpec[] instruments;
    private final LatencyHistogram endToEndLatency;
    private final LatencyHistogram queueLatency;
    private final LatencyHistogram computeLatency;
    private final AtomicLong processedCount = new AtomicLong(0L);

    // Latest outputs per symbol ID (primitive arrays, zero per-tick allocation)
    private final double[] latestPrice;
    private final int[] latestVolume;
    private final long[] latestTimestampNanos;
    private final double[] latestOptionPrice;
    private final double[] latestDelta;
    private final double[] latestGamma;
    private final double[] latestVega;
    private final double[] latestThetaPerDay;

    public record InstrumentSpec(double strike, double rate, double volatility, double timeToExpiry, OptionType type) {
    }

    public MarketDataConsumer(
            OffHeapTickStore tickStore,
            InstrumentSpec[] instruments,
            LatencyHistogram endToEndLatency
    ) {
        this(tickStore, instruments, endToEndLatency, null, null);
    }

    public MarketDataConsumer(
            OffHeapTickStore tickStore,
            InstrumentSpec[] instruments,
            LatencyHistogram endToEndLatency,
            LatencyHistogram queueLatency,
            LatencyHistogram computeLatency
    ) {
        if (tickStore == null || instruments == null || instruments.length == 0 || endToEndLatency == null) {
            throw new IllegalArgumentException("Arguments must not be null/empty");
        }
        this.tickStore = tickStore;
        this.instruments = instruments.clone();
        this.endToEndLatency = endToEndLatency;
        this.queueLatency = queueLatency;
        this.computeLatency = computeLatency;

        int n = instruments.length;
        this.latestPrice = new double[n];
        this.latestVolume = new int[n];
        this.latestTimestampNanos = new long[n];
        this.latestOptionPrice = new double[n];
        this.latestDelta = new double[n];
        this.latestGamma = new double[n];
        this.latestVega = new double[n];
        this.latestThetaPerDay = new double[n];
    }

    @Override
    public void onEvent(MarketDataEvent event, long sequence, boolean endOfBatch) {
        long pickupNanos = System.nanoTime();
        int id = event.symbolId();
        double spot = event.price();
        long ts = event.timestampNanos();
        int volume = event.volume();
        long ingress = event.ingressNanos();

        if (queueLatency != null) {
            queueLatency.record(pickupNanos - ingress);
        }

        // 1. Persist off-heap
        tickStore.store(id, spot, ts, volume, ingress);
        latestVolume[id] = volume;
        latestTimestampNanos[id] = ts;

        // 2. Fused zero-allocation price + Greeks calculation (single pass, no record object)
        InstrumentSpec spec = instruments[id];
        GreeksCalculator.calculatePriceAndGreeksInto(
                spot, spec.strike(), spec.rate(), spec.volatility(), spec.timeToExpiry(), spec.type(),
                id, latestPrice, latestOptionPrice, latestDelta, latestGamma, latestVega, latestThetaPerDay
        );

        long doneNanos = System.nanoTime();
        if (computeLatency != null) {
            computeLatency.record(doneNanos - pickupNanos);
        }
        endToEndLatency.record(doneNanos - ingress);
        processedCount.lazySet(processedCount.getPlain() + 1L);
    }

    public long processedCount() {
        return processedCount.get();
    }

    public double latestPrice(int symbolId) {
        return latestPrice[symbolId];
    }

    public int latestVolume(int symbolId) {
        return latestVolume[symbolId];
    }

    public long latestTimestampNanos(int symbolId) {
        return latestTimestampNanos[symbolId];
    }

    public double latestOptionPrice(int symbolId) {
        return latestOptionPrice[symbolId];
    }

    public double latestDelta(int symbolId) {
        return latestDelta[symbolId];
    }

    public double latestGamma(int symbolId) {
        return latestGamma[symbolId];
    }

    public double latestVega(int symbolId) {
        return latestVega[symbolId];
    }

    public double latestThetaPerDay(int symbolId) {
        return latestThetaPerDay[symbolId];
    }
}
