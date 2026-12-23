package dev.lanrender.chunky;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkyAutoStateTest {
    @Test
    void markerRoundTripAndMissingOrBrokenFiles(@TempDir Path dir) {
        Path file = dir.resolve(ChunkyAutoState.MARKER_FILE);
        assertEquals(ChunkyAutoState.Status.NONE, ChunkyAutoState.read(file).status());

        assertTrue(ChunkyAutoState.write(file, ChunkyAutoState.Status.PENDING, 500));
        ChunkyAutoState.Marker pending = ChunkyAutoState.read(file);
        assertEquals(ChunkyAutoState.Status.PENDING, pending.status());
        assertEquals(500, pending.radius());

        assertTrue(ChunkyAutoState.write(file, ChunkyAutoState.Status.DONE, 250));
        ChunkyAutoState.Marker done = ChunkyAutoState.read(file);
        assertEquals(ChunkyAutoState.Status.DONE, done.status());
        assertEquals(250, done.radius());

        ChunkyAutoState.delete(file);
        assertFalse(Files.exists(file));
        assertEquals(ChunkyAutoState.Status.NONE, ChunkyAutoState.read(file).status());
    }

    @Test
    void brokenMarkerIsIgnored(@TempDir Path dir) throws Exception {
        Path file = dir.resolve(ChunkyAutoState.MARKER_FILE);
        Files.writeString(file, "{not json");
        assertEquals(ChunkyAutoState.Status.NONE, ChunkyAutoState.read(file).status());
    }

    @Test
    void etaFormatting() {
        assertEquals("Estimating...", ChunkyAutoState.formatEta(-1L));
        assertEquals("A few seconds", ChunkyAutoState.formatEta(4L));
        assertEquals("45 s", ChunkyAutoState.formatEta(45L));
        assertEquals("1 min 05 s", ChunkyAutoState.formatEta(65L));
        assertEquals("1 h 02 min", ChunkyAutoState.formatEta(3720L));
    }

    @Test
    void percentClampsAndKeeps99UntilComplete() {
        assertEquals("0%", ChunkyAutoState.formatPercent(0f, false));
        assertEquals("28%", ChunkyAutoState.formatPercent(0.288f, false));
        assertEquals("99%", ChunkyAutoState.formatPercent(0.999f, false));
        assertEquals("99%", ChunkyAutoState.formatPercent(1.2f, false));
        assertEquals("100%", ChunkyAutoState.formatPercent(0.4f, true));
    }

    @Test
    void chunkEstimateAndNumbers() {
        assertEquals(1000L, ChunkyAutoState.estimateTotalChunks(288L, 0.288f));
        assertEquals(-1L, ChunkyAutoState.estimateTotalChunks(0L, 0.5f));
        assertEquals(-1L, ChunkyAutoState.estimateTotalChunks(10L, 0.005f));
        assertEquals("4,226", ChunkyAutoState.formatNumber(4226L));
        assertEquals("4.2", ChunkyAutoState.formatRate(4.23d));
        assertEquals("0.0", ChunkyAutoState.formatRate(0d));
    }
}
