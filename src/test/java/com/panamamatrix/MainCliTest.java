package com.panamamatrix;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MainCliTest {

    @Test
    void validCliCommandsReturnZero(@TempDir Path tempDir) throws Exception {
        assertEquals(0, Main.execute(new String[]{"info"}));
        assertEquals(0, Main.execute(new String[]{"gc-stats"}));
        assertEquals(0, Main.execute(new String[]{"status"}));
        assertEquals(0, Main.execute(new String[]{"help"}));
        assertEquals(0, Main.execute(new String[]{"price", "--spot", "100", "--strike", "100", "--paths", "20000"}));
        assertEquals(0, Main.execute(new String[]{"price", "--mode", "SIMD", "--batch", "1024", "--type", "PUT"}));
        assertEquals(0, Main.execute(new String[]{"greeks", "--spot", "100", "--strike", "100", "--batch", "512"}));
        assertEquals(0, Main.execute(new String[]{"pipeline", "--ticks", "2000", "--ring", "512", "--store-cap", "4096"}));
        assertEquals(0, Main.execute(new String[]{"memory-info", "--mb", "4"}));

        Path reportFile = tempDir.resolve("report.md");
        assertEquals(0, Main.execute(new String[]{"report", "--batch", "1024", "--out", reportFile.toString()}));
        assertTrue(Files.exists(reportFile));
        assertTrue(Files.readString(reportFile).contains("Batch Black-Scholes Comparison"));
    }

    @Test
    void unknownCommandAndInvalidInputsHandledCleanly() throws Exception {
        assertEquals(1, Main.execute(new String[]{"nonexistent"}));
        assertThrows(IllegalArgumentException.class, () -> Main.execute(new String[]{"price", "--spot", "abc"}));
        assertThrows(IllegalArgumentException.class, () -> Main.execute(new String[]{"price", "--spot", "-5"}));
        assertThrows(IllegalArgumentException.class, () -> Main.execute(new String[]{"price", "--mode", "INVALID"}));
        assertThrows(IllegalArgumentException.class, () -> Main.execute(new String[]{"pipeline", "--policy", "DROP_ALL"}));
        assertThrows(IllegalArgumentException.class, () -> Main.execute(new String[]{"memory-info", "--mb", "0"}));
    }
}
