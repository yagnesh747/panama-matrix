package com.panamamatrix.marketdata;

import com.panamamatrix.model.MarketTick;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OffHeapTickStoreTest {

    @Test
    void storesAndReadsTicksAndWrapsRingCleanly() {
        try (OffHeapTickStore store = new OffHeapTickStore(8)) {
            assertEquals(8 * OffHeapTickStore.RECORD_BYTES, store.capacityBytes());

            for (int i = 0; i < 12; i++) {
                long seq = store.store(i % 4, 100.0 + i, 1_000L + i, 10 * i, 2_000L + i);
                assertEquals(i, seq);
            }

            assertEquals(12L, store.totalStored());
            assertThrows(IllegalStateException.class, () -> store.read(0)); // overwritten

            MarketTick tick = store.read(11);
            assertEquals(3, tick.symbolId());
            assertEquals(111.0, tick.price(), 0.0);
            assertEquals(1_011L, tick.timestampNanos());
            assertEquals(110, tick.volume());
            assertEquals(2_011L, tick.ingressNanos());
        }
    }

    @Test
    void rejectsNonPowerOfTwoCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new OffHeapTickStore(0));
        assertThrows(IllegalArgumentException.class, () -> new OffHeapTickStore(10));
    }

    @Test
    void closeIsIdempotentAndRejectsUseAfterClose() {
        OffHeapTickStore store = new OffHeapTickStore(4);
        assertFalse(store.isClosed());
        store.store(0, 100.0, 1L, 10, 2L);
        store.close();
        assertTrue(store.isClosed());
        assertDoesNotThrow(store::close);
        assertThrows(IllegalStateException.class, () -> store.store(0, 101.0, 3L, 10, 4L));
        assertThrows(IllegalStateException.class, () -> store.read(0));
    }
}
