package com.panamamatrix.gc;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GcMonitorTest {

    @Test
    void recommendsVersionAppropriateGenerationalZgcFlags() {
        List<String> jdk21Flags = GcConfig.recommendedZgcFlags(21, 512, true, null);
        assertTrue(jdk21Flags.contains("-XX:+UseZGC"));
        assertTrue(jdk21Flags.contains("-XX:+ZGenerational"));
        assertTrue(jdk21Flags.contains("-Xms512m"));
        assertTrue(jdk21Flags.contains("-Xmx512m"));
        assertTrue(jdk21Flags.contains("jdk.incubator.vector"));

        List<String> jdk25Flags = GcConfig.recommendedZgcFlags(25, 1024, false, "gc.log");
        assertTrue(jdk25Flags.contains("-XX:+UseZGC"));
        assertFalse(jdk25Flags.contains("-XX:+ZGenerational"),
                "JDK 24+ removed -XX:+ZGenerational; must not emit deprecated flag");
        assertTrue(jdk25Flags.contains("-Xms1024m"));
        assertTrue(jdk25Flags.stream().anyMatch(f -> f.startsWith("-Xlog:")));

        assertThrows(IllegalArgumentException.class, () -> GcConfig.recommendedZgcFlags(17, 512, false, null));
        assertThrows(IllegalArgumentException.class, () -> GcConfig.recommendedZgcFlags(25, 16, false, null));
    }

    @Test
    void capturesGcSnapshotAndDeltaCleanly() {
        try (GcMonitor monitor = new GcMonitor()) {
            assertFalse(monitor.collectorNames().isEmpty());
            GcMonitor.GcSnapshot before = GcMonitor.capture();
            assertNotNull(before.collectorFamily());
            assertTrue(before.heapCommittedBytes() > 0L);
            assertFalse(before.beans().isEmpty());
            assertFalse(before.pools().isEmpty());

            GcMonitor.DeltaStats delta = monitor.deltaSince(before);
            assertTrue(delta.pauseCount() >= 0L);
            assertTrue(delta.pauseTotalMillis() >= 0L);
        }
    }

    @Test
    void gcWorkloadBenchmarkExecutesAndReportsValidMetrics() {
        GcWorkloadBenchmark.GcWorkloadResult res = GcWorkloadBenchmark.run(20, 1024, false);
        assertEquals(20, res.iterations());
        assertEquals(1024, res.batchSize());
        assertTrue(res.elapsedMillis() > 0.0);
        assertTrue(res.optionsPerSecond() > 0.0);
        assertTrue(res.p50Ms() <= res.p95Ms());
        assertTrue(res.p95Ms() <= res.p99Ms());
    }
}
