package dev.lanrender;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanRenderConfigTest {
    @Test
    void readDoesNotWriteAndUsesDefaults(@TempDir Path dir) {
        Path file = dir.resolve("lanrender.json");
        LanRenderConfig config = LanRenderConfig.read(dir);

        assertEquals(25570, config.receiverPort);
        assertEquals(LanRenderConfig.ENGINE_ARENA, config.terrainEngine);
        assertFalse(Files.exists(file));
    }

    @Test
    void saveAndReadKeepEditedValues(@TempDir Path dir) {
        LanRenderConfig config = new LanRenderConfig();
        config.enabled = false;
        config.receiverHost = "192.168.1.50";
        config.receiverPort = 25580;
        config.token = "secret_1";
        config.failOpen = false;
        config.connectTimeoutMs = 450;
        config.requestTimeoutMs = 2500;
        config.autoReconnectMs = 1500;
        config.compression = false;
        config.responseCompression = false;
        config.immediateMinVertices = 2048;
        config.localOptimizations = false;
        config.localTerrainBatching = false;
        config.terrainEngine = LanRenderConfig.ENGINE_CLASSIC;
        config.backgroundThrottle = false;
        config.adaptiveUploadBudget = false;
        config.uploadBudgetKiB = 1024;
        config.abTiming = true;
        config.chunkyAutoPregen = false;
        config.chunkyAutoRadius = 750;

        assertTrue(LanRenderConfig.save(dir, config));
        LanRenderConfig loaded = LanRenderConfig.read(dir);

        assertFalse(loaded.enabled);
        assertEquals("192.168.1.50", loaded.receiverHost);
        assertEquals(25580, loaded.receiverPort);
        assertEquals("secret_1", loaded.token);
        assertFalse(loaded.failOpen);
        assertEquals(450, loaded.connectTimeoutMs);
        assertEquals(2500, loaded.requestTimeoutMs);
        assertEquals(1500, loaded.autoReconnectMs);
        assertFalse(loaded.compression);
        assertFalse(loaded.responseCompression);
        assertEquals(2048, loaded.immediateMinVertices);
        assertFalse(loaded.localOptimizations);
        assertFalse(loaded.localTerrainBatching);
        assertEquals(LanRenderConfig.ENGINE_CLASSIC, loaded.terrainEngine);
        assertFalse(loaded.backgroundThrottle);
        assertFalse(loaded.adaptiveUploadBudget);
        assertEquals(1024, loaded.uploadBudgetKiB);
        assertTrue(loaded.abTiming);
        assertFalse(loaded.chunkyAutoPregen);
        assertEquals(750, loaded.chunkyAutoRadius);
    }

    @Test
    void saveClampsInvalidValues(@TempDir Path dir) {
        LanRenderConfig config = new LanRenderConfig();
        config.receiverHost = " ";
        config.receiverPort = 0;
        config.connectTimeoutMs = 1;
        config.requestTimeoutMs = 1;
        config.autoReconnectMs = 1;
        config.uploadBudgetKiB = 1;
        config.immediateMinVertices = -5;
        config.terrainEngine = "missing";
        config.chunkyAutoRadius = 1;

        assertTrue(LanRenderConfig.save(dir, config));
        LanRenderConfig loaded = LanRenderConfig.read(dir);

        assertEquals("127.0.0.1", loaded.receiverHost);
        assertEquals(25570, loaded.receiverPort);
        assertEquals(50, loaded.connectTimeoutMs);
        assertEquals(100, loaded.requestTimeoutMs);
        assertEquals(100, loaded.autoReconnectMs);
        assertEquals(64, loaded.uploadBudgetKiB);
        assertEquals(0, loaded.immediateMinVertices);
        assertEquals(LanRenderConfig.ENGINE_ARENA, loaded.terrainEngine);
        assertEquals(16, loaded.chunkyAutoRadius);
    }
}
