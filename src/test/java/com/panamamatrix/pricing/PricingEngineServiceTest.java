package com.panamamatrix.pricing;

import com.panamamatrix.marketdata.BackpressurePolicy;
import com.panamamatrix.model.ExecutionMode;
import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.nativeinterop.NativeMathOps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PricingEngineServiceTest {

    @Test
    void completeLifecycleAndAllExecutionModesWork() {
        try (PricingEngineService engine = new PricingEngineService()) {
            assertFalse(engine.isRunning());
            engine.start();
            assertTrue(engine.isRunning());

            engine.configureInstrument(new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL));
            engine.configureMonteCarlo(50_000, 123L, true);
            engine.allocateOffHeap(64 * 1024, false, false);
            assertEquals(64 * 1024, engine.allocatedOffHeapBytes());

            assertEquals(10.450583572185565, engine.priceAnalytical().price(), 1e-10);
            assertTrue(engine.priceMonteCarlo().zScore() <= 3.0);

            GreeksResult g = engine.calculateGreeks();
            GreeksResult fd = engine.calculateFiniteDifferenceGreeks();
            assertEquals(fd.delta(), g.delta(), 1e-4);

            var scalar = engine.priceBatch(2048, OptionType.CALL, ExecutionMode.SCALAR, 42L);
            assertEquals(0.0f, scalar.maxAbsDiffVsScalar(), 0.0f);

            var simd = engine.priceBatch(2048, OptionType.CALL, ExecutionMode.SIMD, 42L);
            assertTrue(simd.maxAbsDiffVsScalar() < 2e-3f,
                    () -> "SIMD max diff too high: " + simd.maxAbsDiffVsScalar());

            if (NativeMathOps.isAvailable()) {
                var nativeC = engine.priceBatch(2048, OptionType.CALL, ExecutionMode.NATIVE_C, 42L);
                assertTrue(nativeC.maxAbsDiffVsScalar() < 1e-4f,
                        () -> "Native C max diff too high: " + nativeC.maxAbsDiffVsScalar());
            }

            var report = engine.runPipeline(5_000, 1024, 8192, BackpressurePolicy.BLOCK, "YIELDING", OptionType.CALL, 7L);
            assertEquals(5_000L, report.processedTicks());
            assertEquals(0L, report.droppedTicks());
            assertTrue(report.computeLatencySummary().count() == 5_000L);
            assertTrue(report.queueLatencySummary().count() == 5_000L);
            assertTrue(report.latencySummary().p50Nanos() <= report.latencySummary().p95Nanos());
            assertTrue(report.latencySummary().p95Nanos() <= report.latencySummary().p99Nanos());

            engine.stop();
            assertFalse(engine.isRunning());
            assertEquals(0L, engine.allocatedOffHeapBytes());
        }
    }

    @Test
    void rejectsInvalidConfigurationsCleanly() {
        try (PricingEngineService engine = new PricingEngineService()) {
            engine.start();
            assertThrows(IllegalArgumentException.class, () -> engine.configureInstrument(null));
            assertThrows(IllegalArgumentException.class, () -> engine.configureMonteCarlo(0, 1L, true));
            assertThrows(IllegalArgumentException.class, () -> engine.priceBatch(0, OptionType.CALL, ExecutionMode.SCALAR, 1L));
            assertThrows(IllegalArgumentException.class, () -> ExecutionMode.parse("QUANTUM"));
        }
    }
}
