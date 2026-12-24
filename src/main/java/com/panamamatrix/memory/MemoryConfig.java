package com.panamamatrix.memory;

/**
 * Configuration for {@link OffHeapMemoryManager}.
 *
 * @param capacityBytes        buffer capacity in bytes (1 .. 2 GiB)
 * @param sharedAcrossThreads  true to use {@link java.lang.foreign.Arena#ofShared()},
 *                             false to use {@link java.lang.foreign.Arena#ofConfined()}
 * @param alignmentBytes       base byte alignment (power of 2, &gt;= 8; default 64 for cache lines &amp; AVX2)
 * @param safetyMarginBytes    minimum free physical RAM to leave untouched after allocation
 * @param allowLargeAllocation opt-in flag required for allocations exceeding 256 MiB
 */
public record MemoryConfig(
        long capacityBytes,
        boolean sharedAcrossThreads,
        long alignmentBytes,
        long safetyMarginBytes,
        boolean allowLargeAllocation
) {
    public static final long ONE_MIB = 1024L * 1024L;
    public static final long DEFAULT_CAPACITY_BYTES = 16L * ONE_MIB;
    public static final long LARGE_ALLOCATION_THRESHOLD_BYTES = 256L * ONE_MIB;
    public static final long MAX_CAPACITY_BYTES = 2L * 1024L * 1024L * 1024L; // 2 GiB hard limit
    public static final long DEFAULT_ALIGNMENT_BYTES = 64L; // cache line & AVX2-friendly
    public static final long DEFAULT_SAFETY_MARGIN_BYTES = 256L * ONE_MIB;

    public MemoryConfig {
        if (capacityBytes <= 0L) {
            throw new IllegalArgumentException("capacityBytes must be > 0, got: " + capacityBytes);
        }
        if (capacityBytes > MAX_CAPACITY_BYTES) {
            throw new IllegalArgumentException(
                    "capacityBytes exceeds 2 GiB limit (" + MAX_CAPACITY_BYTES + "), got: " + capacityBytes);
        }
        if (capacityBytes > LARGE_ALLOCATION_THRESHOLD_BYTES && !allowLargeAllocation) {
            throw new IllegalArgumentException(
                    "Allocation of " + capacityBytes + " bytes exceeds " + LARGE_ALLOCATION_THRESHOLD_BYTES
                            + " bytes. Set allowLargeAllocation=true (opt-in) to allocate up to 2 GiB.");
        }
        if (alignmentBytes < 8L || Long.bitCount(alignmentBytes) != 1) {
            throw new IllegalArgumentException(
                    "alignmentBytes must be a power of 2 >= 8, got: " + alignmentBytes);
        }
        if (safetyMarginBytes < 0L) {
            throw new IllegalArgumentException(
                    "safetyMarginBytes must be >= 0, got: " + safetyMarginBytes);
        }
    }

    public static MemoryConfig defaultConfined(long capacityBytes) {
        return new MemoryConfig(
                capacityBytes,
                false,
                DEFAULT_ALIGNMENT_BYTES,
                DEFAULT_SAFETY_MARGIN_BYTES,
                false
        );
    }

    public static MemoryConfig defaultShared(long capacityBytes) {
        return new MemoryConfig(
                capacityBytes,
                true,
                DEFAULT_ALIGNMENT_BYTES,
                DEFAULT_SAFETY_MARGIN_BYTES,
                false
        );
    }

    public static MemoryConfig optInLarge(long capacityBytes, boolean sharedAcrossThreads) {
        return new MemoryConfig(
                capacityBytes,
                sharedAcrossThreads,
                DEFAULT_ALIGNMENT_BYTES,
                DEFAULT_SAFETY_MARGIN_BYTES,
                true
        );
    }
}
