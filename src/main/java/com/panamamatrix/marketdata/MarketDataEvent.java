package com.panamamatrix.marketdata;

/**
 * Preallocated mutable Disruptor ring buffer event.
 * Uses primitive fields and an integer {@code symbolId} to guarantee zero per-tick allocation.
 */
public final class MarketDataEvent {

    private int symbolId;
    private double price;
    private long timestampNanos;
    private int volume;
    private long ingressNanos;

    public void populate(int symbolId, double price, long timestampNanos, int volume, long ingressNanos) {
        this.symbolId = symbolId;
        this.price = price;
        this.timestampNanos = timestampNanos;
        this.volume = volume;
        this.ingressNanos = ingressNanos;
    }

    public int symbolId() {
        return symbolId;
    }

    public double price() {
        return price;
    }

    public long timestampNanos() {
        return timestampNanos;
    }

    public int volume() {
        return volume;
    }

    public long ingressNanos() {
        return ingressNanos;
    }
}
