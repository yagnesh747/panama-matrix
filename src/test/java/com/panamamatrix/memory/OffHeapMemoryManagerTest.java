package com.panamamatrix.memory;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class OffHeapMemoryManagerTest {

    @Test
    void contiguousFloatAndDoubleReadWrite() {
        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(64 * 1024))) {
            assertFalse(mgr.isShared());
            assertFalse(mgr.isClosed());

            for (int i = 0; i < 128; i++) {
                mgr.setFloat(i, i * 1.25f);
            }
            for (int i = 0; i < 128; i++) {
                assertEquals(i * 1.25f, mgr.getFloat(i), 0.0f);
            }

            double[] src = {1.5, -2.75, Math.PI, 42.125, 1e12};
            mgr.writeDoubles(100, src, 0, src.length);
            double[] dst = new double[src.length];
            mgr.readDoubles(100, dst, 0, dst.length);
            assertArrayEquals(src, dst, 0.0);

            float[] fSrc = {0.5f, 1.5f, -3.25f, 99.75f};
            mgr.writeFloats(500, fSrc, 0, fSrc.length);
            float[] fDst = new float[fSrc.length];
            mgr.readFloats(500, fDst, 0, fDst.length);
            assertArrayEquals(fSrc, fDst, 0.0f);
        }
    }

    @Test
    void alignedSliceBumpAllocatorAndReset() {
        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(16 * 1024))) {
            MemorySegment s1 = mgr.allocateFloatArraySlice(17);
            MemorySegment s2 = mgr.allocateDoubleArraySlice(8);

            assertEquals(17L * Float.BYTES, s1.byteSize());
            assertEquals(8L * Double.BYTES, s2.byteSize());
            assertEquals(0L, s1.address() % 64L);
            assertEquals(0L, s2.address() % 64L);

            s1.setAtIndex(ValueLayout.JAVA_FLOAT, 16, 7.5f);
            assertEquals(7.5f, s1.getAtIndex(ValueLayout.JAVA_FLOAT, 16));

            mgr.resetBumpAllocator();
            assertEquals(0L, mgr.bumpOffsetBytes());
            assertEquals(mgr.capacityBytes(), mgr.remainingBytes());

            assertThrows(IllegalStateException.class, () -> mgr.allocateSlice(32 * 1024, 64));
        }
    }

    @Test
    void boundsChecksThrowExplicitExceptions() {
        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(256))) {
            assertThrows(IndexOutOfBoundsException.class, () -> mgr.getFloat(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> mgr.setFloat(64, 1.0f)); // 256 / 4 = 64
            assertThrows(IndexOutOfBoundsException.class, () -> mgr.getDouble(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> mgr.setDouble(32, 1.0)); // 256 / 8 = 32
            assertThrows(IndexOutOfBoundsException.class, () -> mgr.writeFloats(62, new float[4], 0, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> mgr.readDoubles(30, new double[4], 0, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> mgr.getIntAtOffset(253));
        }
    }

    @Test
    void closeIsIdempotentAndPreventsUseAfterClose() {
        OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(4096));
        mgr.setDouble(0, 9.9);
        assertEquals(9.9, mgr.getDouble(0));

        mgr.close();
        assertTrue(mgr.isClosed());
        assertDoesNotThrow(mgr::close);

        assertThrows(IllegalStateException.class, () -> mgr.getDouble(0));
        assertThrows(IllegalStateException.class, () -> mgr.setFloat(0, 1.0f));
        assertThrows(IllegalStateException.class, mgr::segment);
    }

    @Test
    void confinedArenaRejectsCrossThreadAccessWhileSharedAllowsIt() throws InterruptedException {
        try (OffHeapMemoryManager confined = new OffHeapMemoryManager(MemoryConfig.defaultConfined(4096))) {
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread t = new Thread(() -> {
                try {
                    confined.setDouble(0, 1.0);
                } catch (Throwable ex) {
                    err.set(ex);
                }
            });
            t.start();
            t.join();
            assertInstanceOf(WrongThreadException.class, err.get());
        }

        try (OffHeapMemoryManager shared = new OffHeapMemoryManager(MemoryConfig.defaultShared(4096))) {
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread t = new Thread(() -> {
                try {
                    shared.setDouble(0, 123.5);
                } catch (Throwable ex) {
                    err.set(ex);
                }
            });
            t.start();
            t.join();
            assertNull(err.get());
            assertEquals(123.5, shared.getDouble(0));
        }
    }

    @Test
    void enforcesLargeAllocationOptInAndTwoGbHardLimit() {
        long overThreshold = MemoryConfig.LARGE_ALLOCATION_THRESHOLD_BYTES + 1024;
        assertThrows(IllegalArgumentException.class, () -> MemoryConfig.defaultConfined(overThreshold));
        assertThrows(IllegalArgumentException.class,
                () -> MemoryConfig.optInLarge(MemoryConfig.MAX_CAPACITY_BYTES + 1, false));
        assertThrows(IllegalArgumentException.class, () -> MemoryConfig.defaultConfined(0));
        assertThrows(IllegalArgumentException.class, () -> MemoryConfig.defaultConfined(-100));

        assertThrows(IllegalStateException.class,
                () -> OffHeapMemoryManager.verifyAvailableRam(Long.MAX_VALUE / 4, 256L * MemoryConfig.ONE_MIB));
    }

    @Test
    void zeroFillClearsExistingData() {
        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(4096))) {
            mgr.setDouble(0, 42.0);
            mgr.setFloat(100, -19.5f);
            mgr.zeroFill();
            assertEquals(0.0, mgr.getDouble(0));
            assertEquals(0.0f, mgr.getFloat(100));
        }
    }
}
