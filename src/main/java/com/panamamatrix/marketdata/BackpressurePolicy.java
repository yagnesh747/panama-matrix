package com.panamamatrix.marketdata;

/**
 * Defines how {@link MarketDataProducer} handles a full Disruptor ring buffer.
 */
public enum BackpressurePolicy {
    /**
     * Calls {@code ringBuffer.next()}, blocking until the consumer frees a slot. Zero drops.
     */
    BLOCK,

    /**
     * Calls {@code ringBuffer.tryNext()}; if the ring is full, immediately drops the tick
     * and increments the dropped counter so the producer never stalls.
     */
    DROP_NEW,

    /**
     * Retries {@code ringBuffer.tryNext()} up to a bounded spin/yield budget before dropping
     * and incrementing the dropped counter. Balances tail latency and loss rate.
     */
    RETRY_THEN_DROP
}
