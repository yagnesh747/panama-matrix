package com.panamamatrix.marketdata;

import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.MarketTick;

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
    private final AtomicLong totalStored = new AtomicLong(0L);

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
    }

    /**
     * Writes a tick directly into the next off-heap slot (single-consumer writer).
     * Returns the zero-based record index written.
     */
    public long store(int symbolId, double price, long timestampNanos, int volume, long ingressNanos) {
        long seq = totalStored.get();
        long slot = seq & mask;
        long base = slot * RECORD_BYTES;
        memory.setIntAtOffset(base + OFF_SYMBOL_ID, symbolId);
        memory.setIntAtOffset(base + OFF_VOLUME, volume);
        memory.setDoubleAtOffset(base + OFF_PRICE, price);
        memory.setLongAtOffset(base + OFF_TIMESTAMP, timestampNanos);
        memory.setLongAtOffset(base + OFF_INGRESS, ingressNanos);
        totalStored.lazySet(seq + 1L);
        return seq;
    }

    public MarketTick read(long sequence) {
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
                memory.getIntAtOffset(base + OFF_SYMBOL_ID),
                memory.getDoubleAtOffset(base + OFF_PRICE),
                memory.getLongAtOffset(base + OFF_TIMESTAMP),
                memory.getIntAtOffset(base + OFF_VOLUME),
                memory.getLongAtOffset(base + OFF_INGRESS)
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

    @Override
    public void close() {
        memory.close();
    }
}
