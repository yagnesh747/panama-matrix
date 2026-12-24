package com.panamamatrix.marketdata;

import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.SymbolRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MarketDataPipelineTest {

    @Test
    void endToEndBlockingPipelineProcessesAllTicksWithZeroDrops() {
        List<String> tickers = List.of("AAPL", "MSFT", "GOOG", "NVDA");
        double[] initSpots = {185.0, 410.0, 175.0, 130.0};
        SymbolRegistry registry = new SymbolRegistry(tickers);
        var specs = MarketDataPipeline.defaultSpecs(initSpots, OptionType.CALL);

        try (MarketDataPipeline pipeline = new MarketDataPipeline(
                registry,
                specs,
                1024,
                4096,
                50_000,
                BackpressurePolicy.BLOCK,
                MarketDataPipeline.parseWaitStrategy("YIELDING")
        )) {
            MarketDataPipeline.PipelineReport report = pipeline.runMockSimulation(20_000, 42L, initSpots);

            assertEquals(20_000L, report.publishedTicks());
            assertEquals(0L, report.droppedTicks());
            assertEquals(20_000L, report.processedTicks());
            assertEquals(20_000L, report.offHeapTicksStored());
            assertTrue(report.throughputTicksPerSec() > 0.0);
            assertEquals(20_000L, report.latencySummary().count());
            assertTrue(report.latencySummary().p50Nanos() <= report.latencySummary().p99Nanos());
            assertTrue(report.latencySummary().p99Nanos() <= report.latencySummary().p999Nanos());
            assertEquals(4, report.snapshots().size());
            for (var snap : report.snapshots()) {
                assertTrue(snap.lastSpot() > 0.0);
                assertTrue(snap.optionPrice() >= 0.0);
                assertTrue(snap.delta() >= 0.0 && snap.delta() <= 1.0);
                assertTrue(snap.gamma() >= 0.0);
                assertTrue(snap.vega() >= 0.0);
            }
        }
    }

    @Test
    void dropNewPolicyCountsDropsUnderTinyRingBuffer() {
        List<String> tickers = List.of("AAPL", "MSFT");
        double[] initSpots = {150.0, 300.0};
        SymbolRegistry registry = new SymbolRegistry(tickers);
        var specs = MarketDataPipeline.defaultSpecs(initSpots, OptionType.PUT);

        try (MarketDataPipeline pipeline = new MarketDataPipeline(
                registry,
                specs,
                4, // deliberately tiny ring to exercise backpressure path
                1024,
                50_000,
                BackpressurePolicy.DROP_NEW,
                MarketDataPipeline.parseWaitStrategy("BLOCKING")
        )) {
            var report = pipeline.runMockSimulation(50_000, 7L, initSpots);
            assertEquals(50_000L, report.publishedTicks() + report.droppedTicks());
            assertEquals(report.publishedTicks(), report.processedTicks());
        }
    }
}
