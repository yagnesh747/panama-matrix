package com.panamamatrix.model;

/**
 * Snapshot representation of a single market data tick (for reporting/tests;
 * the Disruptor hot path uses preallocated {@code MarketDataEvent} and integer symbol IDs).
 */
public record MarketTick(
        int symbolId,
        double price,
        long timestampNanos,
        int volume,
        long ingressNanos
) {
}
