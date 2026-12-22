package dev.lanrender;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * JSON configuration at config/lanrender.json. System properties
 * lanrender.host, lanrender.port, lanrender.token and lanrender.enabled
 * override the file values.
 */
public final class LanRenderConfig {
    public static final String ENGINE_ARENA = "arena";
    public static final String ENGINE_CLASSIC = "classic";

    public boolean enabled = true;
    public String receiverHost = "127.0.0.1";
    public int receiverPort = 25570;
    public String token = "";
    public boolean failOpen = true;
    public int connectTimeoutMs = 300;
    public int requestTimeoutMs = 3000;
    public int autoReconnectMs = 2000;
    public boolean compression = true;
    /** Let the receiver zlib-compress draw responses. Turn off on fast LANs if the sender CPU is the bottleneck. */
    public boolean responseCompression = true;
    /** Immediate-mode draws below this vertex count stay on the local GPU. */
    public int immediateMinVertices = 4096;
    /** Master switch for local rendering optimisations (used when enabled=false). */
    public boolean localOptimizations = true;
    /** Compact region-batched terrain renderer for solid, cutout and cutout_mipped layers. */
    public boolean localTerrainBatching = true;
    /** Local terrain engine: "arena" (16-byte arenas) or "classic" (20-byte pages). */
    public String terrainEngine = ENGINE_ARENA;
    /** Pause world drawing while the game window has no focus. */
    public boolean backgroundThrottle = true;
    /** Shrink the terrain page upload budget when frame time rises. */
    public boolean adaptiveUploadBudget = true;
    /** Base compact terrain bytes uploaded to GPU pages per frame (KiB). */
    public int uploadBudgetKiB = 2048;
    /** Alternate 10 s of custom terrain and 10 s of stock terrain, then log frame times (local mode only). */
    public boolean abTiming = false;

    public static LanRenderConfig load(Path configDir) {
        Path file = configDir.resolve("lanrender.json");
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        LanRenderConfig config = new LanRenderConfig();
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                LanRenderConfig parsed = gson.fromJson(reader, LanRenderConfig.class);
                if (parsed != null) {
                    config = parsed;
                }
            } catch (Exception e) {
                LanRenderMod.LOGGER.warn("Could not read {}. Using defaults: {}", file, e.toString());
            }
        }
        config.clamp();
        try {
            Files.createDirectories(configDir);
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                gson.toJson(config, writer);
            }
        } catch (IOException e) {
            LanRenderMod.LOGGER.warn("Could not write {}: {}", file, e.toString());
        }
        // Apply JVM property overrides after writing so launch flags do not
        // overwrite the values stored in the config file.
        config.applyOverrides();
        config.clamp();
        return config;
    }

    private void clamp() {
        if (receiverHost == null || receiverHost.isBlank()) {
            receiverHost = "127.0.0.1";
        }
        receiverHost = receiverHost.trim();
        if (receiverPort < 1 || receiverPort > 65535) {
            receiverPort = 25570;
        }
        if (token == null) {
            token = "";
        }
        connectTimeoutMs = Math.max(50, connectTimeoutMs);
        requestTimeoutMs = Math.max(100, requestTimeoutMs);
        autoReconnectMs = Math.max(100, autoReconnectMs);
        immediateMinVertices = Math.max(0, Math.min(1_000_000, immediateMinVertices));
        uploadBudgetKiB = Math.max(64, Math.min(65536, uploadBudgetKiB));
        if (terrainEngine == null) {
            terrainEngine = ENGINE_ARENA;
        }
        terrainEngine = terrainEngine.trim().toLowerCase(Locale.ROOT);
        if (!ENGINE_ARENA.equals(terrainEngine) && !ENGINE_CLASSIC.equals(terrainEngine)) {
            terrainEngine = ENGINE_ARENA;
        }
    }

    public boolean localTerrain() {
        return localOptimizations && localTerrainBatching;
    }

    private void applyOverrides() {
        String host = System.getProperty("lanrender.host");
        if (host != null && !host.isBlank()) {
            receiverHost = host.trim();
        }
        String port = System.getProperty("lanrender.port");
        if (port != null && !port.isBlank()) {
            try {
                int parsed = Integer.parseInt(port.trim());
                if (parsed >= 1 && parsed <= 65535) {
                    receiverPort = parsed;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        String tokenOverride = System.getProperty("lanrender.token");
        if (tokenOverride != null && !tokenOverride.isBlank()) {
            token = tokenOverride;
        }
        String enabledOverride = System.getProperty("lanrender.enabled");
        if (enabledOverride != null && !enabledOverride.isBlank()) {
            enabled = Boolean.parseBoolean(enabledOverride.trim());
        }
    }
}
