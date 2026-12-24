package com.panamamatrix.marketdata;

import com.lmax.disruptor.EventHandler;
import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.pricing.BlackScholesPricer;
import com.panamamatrix.pricing.GreeksCalculator;

import java.util.concurrent.atomic.LongAdder;

/**
 * Single-threaded Disruptor consumer that:
 * <ol>
 *     <li>Stores incoming ticks directly off-heap in {@link OffHeapTickStore},</li>
 *     <li>Prices an option anchored on the instrument's strike/rate/vol/expiry,</li>
 *     <li>Computes analytical Greeks (Delta, Gamma, Vega, Theta),</li>
 *     <li>Records end-to-end tick-to-price latency in {@link LatencyHistogram}.</li>
 * </ol>
 */
public final class MarketDataConsumer implements EventHandler<MarketDataEvent> {

    private final OffHeapTickStore tickStore;
    private final InstrumentSpec[] instruments;
    private final LatencyHistogram latencyHistogram;
    private final LongAdder processedCount = new LongAdder();

    // Latest outputs per symbol ID (primitive arrays, zero per-tick allocation)
    private final double[] latestPrice;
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
            LatencyHistogram latencyHistogram
    ) {
        if (tickStore == null || instruments == null || instruments.length == 0 || latencyHistogram == null) {
            throw new IllegalArgumentException("Arguments must not be null/empty");
        }
        this.tickStore = tickStore;
        this.instruments = instruments.clone();
        this.latencyHistogram = latencyHistogram;

        int n = instruments.length;
        this.latestPrice = new double[n];
        this.latestOptionPrice = new double[n];
        this.latestDelta = new double[n];
        this.latestGamma = new double[n];
        this.latestVega = new double[n];
        this.latestThetaPerDay = new double[n];
    }

    @Override
    public void onEvent(MarketDataEvent event, long sequence, boolean endOfBatch) {
        int id = event.symbolId();
        double spot = event.price();
        long ts = event.timestampNanos();
        int volume = event.volume();
        long ingress = event.ingressNanos();

        // 1. Persist off-heap
        tickStore.store(id, spot, ts, volume, ingress);

        // 2. Price option & calculate Greeks using primitive spec (zero allocation)
        InstrumentSpec spec = instruments[id];
        double optionValue = BlackScholesPricer.price(
                spot, spec.strike(), spec.rate(), spec.volatility(), spec.timeToExpiry(), spec.type());
        GreeksResult greeks = GreeksCalculator.calculate(
                spot, spec.strike(), spec.rate(), spec.volatility(), spec.timeToExpiry(), spec.type());

        latestPrice[id] = spot;
        latestOptionPrice[id] = optionValue;
        latestDelta[id] = greeks.delta();
        latestGamma[id] = greeks.gamma();
        latestVega[id] = greeks.vega();
        latestThetaPerDay[id] = greeks.thetaPerDay();

        // 3. Record end-to-end latency (ingest -> store -> price -> greeks)
        long latencyNanos = System.nanoTime() - ingress;
        latencyHistogram.record(latencyNanos);
        processedCount.increment();
    }

    public long processedCount() {
        return processedCount.sum();
    }

    public double latestPrice(int symbolId) {
        return latestPrice[symbolId];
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
