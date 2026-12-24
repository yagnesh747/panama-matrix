package com.panamamatrix.memory;

import com.sun.management.OperatingSystemMXBean;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages contiguous off-heap memory backed by Java FFM {@link Arena} and {@link MemorySegment}.
 *
 * <p>Thread confinement matches the {@link MemoryConfig#sharedAcrossThreads()} flag:
 * <ul>
 *     <li>Single-threaded pipelines use {@link Arena#ofConfined()} for zero-overhead deterministic safety.</li>
 *     <li>Multi-threaded pipelines (e.g. Disruptor producer/consumer sharing) use {@link Arena#ofShared()}.</li>
 * </ul>
 *
 * <p>All offsets are tracked in {@code long} to prevent signed 32-bit integer overflow when
 * allocating buffers up to the 2 GiB cap. Base allocations are 64-byte aligned (cache-line
 * and AVX2 friendly).
 */
public final class OffHeapMemoryManager implements AutoCloseable {

    private static final ValueLayout.OfFloat FLOAT_LAYOUT = ValueLayout.JAVA_FLOAT;
    private static final ValueLayout.OfDouble DOUBLE_LAYOUT = ValueLayout.JAVA_DOUBLE;
    private static final ValueLayout.OfInt INT_LAYOUT = ValueLayout.JAVA_INT;
    private static final ValueLayout.OfLong LONG_LAYOUT = ValueLayout.JAVA_LONG;

    private final MemoryConfig config;
    private final Arena arena;
    private final MemorySegment baseSegment;
    private final long capacityBytes;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private long bumpOffset;

    public OffHeapMemoryManager(MemoryConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("MemoryConfig must not be null");
        }
        this.config = config;
        this.capacityBytes = config.capacityBytes();
        verifyAvailableRam(this.capacityBytes, config.safetyMarginBytes());

        this.arena = config.sharedAcrossThreads() ? Arena.ofShared() : Arena.ofConfined();
        try {
            this.baseSegment = arena.allocate(capacityBytes, config.alignmentBytes());
        } catch (Throwable t) {
            arena.close();
            throw t;
        }
        this.bumpOffset = 0L;
    }

    public OffHeapMemoryManager(long capacityBytes) {
        this(MemoryConfig.defaultConfined(capacityBytes));
    }

    /**
     * Queries OS free physical RAM via {@link OperatingSystemMXBean} and verifies that allocating
     * {@code requestedBytes} leaves at least {@code safetyMarginBytes} free.
     */
    public static long queryAvailablePhysicalRamBytes() {
        java.lang.management.OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof OperatingSystemMXBean osBean) {
            long free = osBean.getFreeMemorySize();
            if (free > 0L) {
                return free;
            }
        }
        return -1L;
    }

    public static long queryTotalPhysicalRamBytes() {
        java.lang.management.OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof OperatingSystemMXBean osBean) {
            long total = osBean.getTotalMemorySize();
            if (total > 0L) {
                return total;
            }
        }
        return -1L;
    }

    static void verifyAvailableRam(long requestedBytes, long safetyMarginBytes) {
        long availableBytes = queryAvailablePhysicalRamBytes();
        if (availableBytes <= 0L) {
            // Unable to determine OS free RAM on this JVM/platform; skip rather than falsely failing.
            return;
        }
        long requiredBytes;
        try {
            requiredBytes = Math.addExact(requestedBytes, safetyMarginBytes);
        } catch (ArithmeticException e) {
            throw new IllegalStateException("Requested memory plus safety margin overflows long", e);
        }
        if (availableBytes < requiredBytes) {
            throw new IllegalStateException(String.format(
                    "Insufficient available physical RAM: requested %,d bytes (+ %,d bytes safety margin = %,d bytes), "
                            + "but only %,d bytes reported free.",
                    requestedBytes, safetyMarginBytes, requiredBytes, availableBytes));
        }
    }

    public MemoryConfig config() {
        return config;
    }

    public long capacityBytes() {
        return capacityBytes;
    }

    public long floatCapacity() {
        return capacityBytes / Float.BYTES;
    }

    public long doubleCapacity() {
        return capacityBytes / Double.BYTES;
    }

    public long bumpOffsetBytes() {
        return bumpOffset;
    }

    public long remainingBytes() {
        return capacityBytes - bumpOffset;
    }

    public boolean isShared() {
        return config.sharedAcrossThreads();
    }

    public boolean isClosed() {
        return closed.get();
    }

    /**
     * Returns the underlying {@link MemorySegment} for direct FFM/Vector API interop.
     */
    public MemorySegment segment() {
        ensureOpen();
        return baseSegment;
    }

    /**
     * Returns the backing {@link Arena}.
     */
    public Arena arena() {
        ensureOpen();
        return arena;
    }

    /**
     * Carves an aligned slice from the bump allocator. Not thread-safe; call from the owning
     * setup thread before handing slices to workers.
     */
    public MemorySegment allocateSlice(long byteSize, long alignmentBytes) {
        ensureOpen();
        if (byteSize < 0L) {
            throw new IllegalArgumentException("byteSize must be >= 0, got: " + byteSize);
        }
        if (alignmentBytes < 1L || Long.bitCount(alignmentBytes) != 1) {
            throw new IllegalArgumentException("alignmentBytes must be a power of 2 >= 1, got: " + alignmentBytes);
        }
        long alignedStart = alignUp(bumpOffset, alignmentBytes);
        long end;
        try {
            end = Math.addExact(alignedStart, byteSize);
        } catch (ArithmeticException e) {
            throw new OutOfMemoryError("Off-heap slice offset overflow");
        }
        if (end > capacityBytes) {
            throw new IllegalStateException(String.format(
                    "Off-heap arena exhausted: requested %,d bytes (aligned start %,d), capacity %,d bytes",
                    byteSize, alignedStart, capacityBytes));
        }
        bumpOffset = end;
        return baseSegment.asSlice(alignedStart, byteSize);
    }

    public MemorySegment allocateFloatArraySlice(int elementCount) {
        if (elementCount < 0) {
            throw new IllegalArgumentException("elementCount must be >= 0, got: " + elementCount);
        }
        return allocateSlice((long) elementCount * Float.BYTES, Math.max(Float.BYTES, config.alignmentBytes()));
    }

    public MemorySegment allocateDoubleArraySlice(int elementCount) {
        if (elementCount < 0) {
            throw new IllegalArgumentException("elementCount must be >= 0, got: " + elementCount);
        }
        return allocateSlice((long) elementCount * Double.BYTES, Math.max(Double.BYTES, config.alignmentBytes()));
    }

    /**
     * Resets the bump allocator pointer to 0 without freeing native memory.
     */
    public void resetBumpAllocator() {
        ensureOpen();
        bumpOffset = 0L;
    }

    /**
     * Zero-fills the entire off-heap buffer.
     */
    public void zeroFill() {
        ensureOpen();
        baseSegment.fill((byte) 0);
    }

    // --- Indexed contiguous float access ---

    public void setFloat(long index, float value) {
        ensureOpen();
        long offset = checkedElementOffset(index, Float.BYTES);
        baseSegment.set(FLOAT_LAYOUT, offset, value);
    }

    public float getFloat(long index) {
        ensureOpen();
        long offset = checkedElementOffset(index, Float.BYTES);
        return baseSegment.get(FLOAT_LAYOUT, offset);
    }

    public void writeFloats(long startIndex, float[] src, int srcOffset, int length) {
        ensureOpen();
        if (src == null) {
            throw new IllegalArgumentException("src array must not be null");
        }
        if (srcOffset < 0 || length < 0 || srcOffset + (long) length > src.length) {
            throw new IndexOutOfBoundsException("Invalid source range: offset=" + srcOffset + ", length=" + length);
        }
        long byteOffset = checkedRangeByteOffset(startIndex, length, Float.BYTES);
        MemorySegment.copy(src, srcOffset, baseSegment, FLOAT_LAYOUT, byteOffset, length);
    }

    public void readFloats(long startIndex, float[] dst, int dstOffset, int length) {
        ensureOpen();
        if (dst == null) {
            throw new IllegalArgumentException("dst array must not be null");
        }
        if (dstOffset < 0 || length < 0 || dstOffset + (long) length > dst.length) {
            throw new IndexOutOfBoundsException("Invalid destination range: offset=" + dstOffset + ", length=" + length);
        }
        long byteOffset = checkedRangeByteOffset(startIndex, length, Float.BYTES);
        MemorySegment.copy(baseSegment, FLOAT_LAYOUT, byteOffset, dst, dstOffset, length);
    }

    // --- Indexed contiguous double access ---

    public void setDouble(long index, double value) {
        ensureOpen();
        long offset = checkedElementOffset(index, Double.BYTES);
        baseSegment.set(DOUBLE_LAYOUT, offset, value);
    }

    public double getDouble(long index) {
        ensureOpen();
        long offset = checkedElementOffset(index, Double.BYTES);
        return baseSegment.get(DOUBLE_LAYOUT, offset);
    }

    public void writeDoubles(long startIndex, double[] src, int srcOffset, int length) {
        ensureOpen();
        if (src == null) {
            throw new IllegalArgumentException("src array must not be null");
        }
        if (srcOffset < 0 || length < 0 || srcOffset + (long) length > src.length) {
            throw new IndexOutOfBoundsException("Invalid source range: offset=" + srcOffset + ", length=" + length);
        }
        long byteOffset = checkedRangeByteOffset(startIndex, length, Double.BYTES);
        MemorySegment.copy(src, srcOffset, baseSegment, DOUBLE_LAYOUT, byteOffset, length);
    }

    public void readDoubles(long startIndex, double[] dst, int dstOffset, int length) {
        ensureOpen();
        if (dst == null) {
            throw new IllegalArgumentException("dst array must not be null");
        }
        if (dstOffset < 0 || length < 0 || dstOffset + (long) length > dst.length) {
            throw new IndexOutOfBoundsException("Invalid destination range: offset=" + dstOffset + ", length=" + length);
        }
        long byteOffset = checkedRangeByteOffset(startIndex, length, Double.BYTES);
        MemorySegment.copy(baseSegment, DOUBLE_LAYOUT, byteOffset, dst, dstOffset, length);
    }

    // --- Raw byte-offset access helpers (used by off-heap market data store) ---

    public void setIntAtOffset(long byteOffset, int value) {
        ensureOpen();
        checkRawRange(byteOffset, Integer.BYTES);
        baseSegment.set(INT_LAYOUT, byteOffset, value);
    }

    public int getIntAtOffset(long byteOffset) {
        ensureOpen();
        checkRawRange(byteOffset, Integer.BYTES);
        return baseSegment.get(INT_LAYOUT, byteOffset);
    }

    public void setLongAtOffset(long byteOffset, long value) {
        ensureOpen();
        checkRawRange(byteOffset, Long.BYTES);
        baseSegment.set(LONG_LAYOUT, byteOffset, value);
    }

    public long getLongAtOffset(long byteOffset) {
        ensureOpen();
        checkRawRange(byteOffset, Long.BYTES);
        return baseSegment.get(LONG_LAYOUT, byteOffset);
    }

    public void setDoubleAtOffset(long byteOffset, double value) {
        ensureOpen();
        checkRawRange(byteOffset, Double.BYTES);
        baseSegment.set(DOUBLE_LAYOUT, byteOffset, value);
    }

    public double getDoubleAtOffset(long byteOffset) {
        ensureOpen();
        checkRawRange(byteOffset, Double.BYTES);
        return baseSegment.get(DOUBLE_LAYOUT, byteOffset);
    }

    private long checkedElementOffset(long index, int elementBytes) {
        if (index < 0L) {
            throw new IndexOutOfBoundsException("Negative index: " + index);
        }
        long maxElements = capacityBytes / elementBytes;
        if (index >= maxElements) {
            throw new IndexOutOfBoundsException(
                    "Index " + index + " out of bounds for capacity of " + maxElements
                            + " elements (" + elementBytes + " bytes each)");
        }
        return index * elementBytes;
    }

    private long checkedRangeByteOffset(long startIndex, int length, int elementBytes) {
        if (startIndex < 0L) {
            throw new IndexOutOfBoundsException("Negative startIndex: " + startIndex);
        }
        long maxElements = capacityBytes / elementBytes;
        if (startIndex > maxElements || length > maxElements - startIndex) {
            throw new IndexOutOfBoundsException(
                    "Range [" + startIndex + ", " + (startIndex + (long) length) + ") out of bounds for "
                            + maxElements + " elements (" + elementBytes + " bytes each)");
        }
        return startIndex * elementBytes;
    }

    private void checkRawRange(long byteOffset, long byteLength) {
        if (byteOffset < 0L || byteLength < 0L || byteOffset > capacityBytes - byteLength) {
            throw new IndexOutOfBoundsException(
                    "Byte range [" + byteOffset + ", " + (byteOffset + byteLength)
                            + ") out of bounds for capacity " + capacityBytes);
        }
    }

    private static long alignUp(long value, long alignment) {
        long mask = alignment - 1L;
        return (value + mask) & ~mask;
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("OffHeapMemoryManager has already been closed");
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            arena.close();
        }
    }
}
