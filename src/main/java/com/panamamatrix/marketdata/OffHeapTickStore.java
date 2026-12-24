package com.panamamatrix.marketdata;

import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.MarketTick;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Off-heap circular ring storage for market data ticks using {@link OffHeapMemoryManager}
 * backed by {@link java.lang.foreign.Arena#ofShared()}.
 *
 * <p>Fixed 32-byte record layout (two records per 64-byte CPU cache line):
 * <pre>
 *   +0  int    symbolId       (4 bytes)
 *   +4  int    volume         (4 bytes)
 *   +8  double price          (8 bytes)
 *   +16 long   timestampNanos (8 bytes)
 *   +24 long   ingressNanos   (8 bytes)
 * </pre>
 */
public final class OffHeapTickStore implements AutoCloseable {

    public static final int RECORD_BYTES = 32;
    private static final int OFF_SYMBOL_ID = 0;
    private static final int OFF_VOLUME = 4;
    private static final int OFF_PRICE = 8;
    private static final int OFF_TIMESTAMP = 16;
    private static final int OFF_INGRESS = 24;

    private final int capacity;
    private final int mask;
    private final OffHeapMemoryManager memory;
    private final MemorySegment segment;
    private final AtomicLong totalStored = new AtomicLong(0L);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public OffHeapTickStore(int capacityPowerOfTwo) {
        if (capacityPowerOfTwo <= 0 || Integer.bitCount(capacityPowerOfTwo) != 1) {
            throw new IllegalArgumentException(
                    "capacity must be a positive power of 2, got: " + capacityPowerOfTwo);
        }
        this.capacity = capacityPowerOfTwo;
        this.mask = capacityPowerOfTwo - 1;
        long totalBytes = (long) capacityPowerOfTwo * RECORD_BYTES;
        MemoryConfig cfg = totalBytes > MemoryConfig.LARGE_ALLOCATION_THRESHOLD_BYTES
                ? MemoryConfig.optInLarge(totalBytes, true)
                : MemoryConfig.defaultShared(totalBytes);
        this.memory = new OffHeapMemoryManager(cfg);
        this.segment = memory.segment();
    }

    /**
     * Writes a tick directly into the next off-heap slot (single-consumer writer).
     * Uses a single open-check and direct {@link MemorySegment} writes (5x fewer volatile/bounds checks).
     * Returns the zero-based record index written.
     */
    public long store(int symbolId, double price, long timestampNanos, int volume, long ingressNanos) {
        if (closed.get()) {
            throw new IllegalStateException("OffHeapTickStore has already been closed");
        }
        long seq = totalStored.getPlain();
        long base = (seq & mask) * RECORD_BYTES;
        segment.set(ValueLayout.JAVA_INT, base + OFF_SYMBOL_ID, symbolId);
        segment.set(ValueLayout.JAVA_INT, base + OFF_VOLUME, volume);
        segment.set(ValueLayout.JAVA_DOUBLE, base + OFF_PRICE, price);
        segment.set(ValueLayout.JAVA_LONG, base + OFF_TIMESTAMP, timestampNanos);
        segment.set(ValueLayout.JAVA_LONG, base + OFF_INGRESS, ingressNanos);
        totalStored.lazySet(seq + 1L);
        return seq;
    }

    public MarketTick read(long sequence) {
        if (closed.get()) {
            throw new IllegalStateException("OffHeapTickStore has already been closed");
        }
        long stored = totalStored.get();
        if (sequence < 0L || sequence >= stored) {
            throw new IndexOutOfBoundsException("Tick sequence " + sequence + " not available (totalStored=" + stored + ")");
        }
        if (stored - sequence > capacity) {
            throw new IllegalStateException(
                    "Tick sequence " + sequence + " was overwritten (totalStored=" + stored + ", capacity=" + capacity + ")");
        }
        long base = (sequence & mask) * RECORD_BYTES;
        return new MarketTick(
                segment.get(ValueLayout.JAVA_INT, base + OFF_SYMBOL_ID),
                segment.get(ValueLayout.JAVA_DOUBLE, base + OFF_PRICE),
                segment.get(ValueLayout.JAVA_LONG, base + OFF_TIMESTAMP),
                segment.get(ValueLayout.JAVA_INT, base + OFF_VOLUME),
                segment.get(ValueLayout.JAVA_LONG, base + OFF_INGRESS)
        );
    }

    public long totalStored() {
        return totalStored.get();
    }

    public int capacity() {
        return capacity;
    }

    public long capacityBytes() {
        return memory.capacityBytes();
    }

    public boolean isClosed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            memory.close();
        }
    }
}
