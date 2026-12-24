package com.panamamatrix.marketdata;

import com.lmax.disruptor.InsufficientCapacityException;
import com.lmax.disruptor.RingBuffer;

import java.util.concurrent.atomic.LongAdder;

/**
 * Publishes mock or live market data ticks into the Disruptor ring buffer using
 * preallocated {@link MarketDataEvent} slots and an explicit {@link BackpressurePolicy}.
 */
public final class MarketDataProducer {

    private final RingBuffer<MarketDataEvent> ringBuffer;
    private final BackpressurePolicy policy;
    private final int maxRetries;
    private final LongAdder publishedCount = new LongAdder();
    private final LongAdder droppedCount = new LongAdder();

    public MarketDataProducer(
            RingBuffer<MarketDataEvent> ringBuffer,
            BackpressurePolicy policy,
            int maxRetries
    ) {
        if (ringBuffer == null) {
            throw new IllegalArgumentException("ringBuffer must not be null");
        }
        if (policy == null) {
            throw new IllegalArgumentException("policy must not be null");
        }
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must be >= 0");
        }
        this.ringBuffer = ringBuffer;
        this.policy = policy;
        this.maxRetries = maxRetries;
    }

    public MarketDataProducer(RingBuffer<MarketDataEvent> ringBuffer, BackpressurePolicy policy) {
        this(ringBuffer, policy, 64);
    }

    /**
     * Publishes a single tick according to the configured {@link BackpressurePolicy}.
     * Returns {@code true} if published, {@code false} if dropped.
     */
    public boolean publish(int symbolId, double price, long timestampNanos, int volume) {
        long ingressNanos = System.nanoTime();
        long seq;

        switch (policy) {
            case BLOCK -> {
                seq = ringBuffer.next();
            }
            case DROP_NEW -> {
                try {
                    seq = ringBuffer.tryNext();
                } catch (InsufficientCapacityException e) {
                    droppedCount.increment();
                    return false;
                }
            }
            case RETRY_THEN_DROP -> {
                long claimed = -1L;
                for (int attempt = 0; attempt <= maxRetries; attempt++) {
                    try {
                        claimed = ringBuffer.tryNext();
                        break;
                    } catch (InsufficientCapacityException e) {
                        if (attempt < maxRetries) {
                            if (attempt < 16) {
                                Thread.onSpinWait();
                            } else {
                                Thread.yield();
                            }
                        }
                    }
                }
                if (claimed < 0L) {
                    droppedCount.increment();
                    return false;
                }
                seq = claimed;
            }
            default -> throw new IllegalStateException("Unhandled policy: " + policy);
        }

        try {
            MarketDataEvent event = ringBuffer.get(seq);
            event.populate(symbolId, price, timestampNanos, volume, ingressNanos);
        } finally {
            ringBuffer.publish(seq);
        }
        publishedCount.increment();
        return true;
    }

    public BackpressurePolicy policy() {
        return policy;
    }

    public long publishedCount() {
        return publishedCount.sum();
    }

    public long droppedCount() {
        return droppedCount.sum();
    }
}
