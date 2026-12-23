package dev.lanrender.chunky;

import dev.lanrender.LanRenderConfig;
import dev.lanrender.LanRenderMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Path;

/**
 * Starts a Chunky pre-generation task for each newly created singleplayer
 * world and keeps the cover screen up until the task finishes.
 *
 * <p>New worlds are recognized from the world creation hook in
 * WorldOpenFlowsMixin. Existing worlds are not changed. If the player leaves
 * while a task is active, the pending marker in the world folder makes the next
 * entry resume it. Completed worlds keep a done marker and open normally.</p>
 */
public final class ChunkyAutoPregen {
    public enum Phase {
        IDLE,
        PREPARING,
        DONE
    }

    public record Snapshot(Phase phase, float progress, long chunks, long etaSeconds, double rate,
                           boolean hasProgress, int radius) {
        public static final Snapshot IDLE = new Snapshot(Phase.IDLE, 0f, 0L, -1L, 0d, false, 0);
    }

    private static final Object LOCK = new Object();
    private static final long HEALTH_CHECK_INTERVAL_MS = 500L;
    private static final long TASK_GONE_GRACE_MS = 3000L;
    private static final int MIN_RADIUS = 16;
    private static final int MAX_RADIUS = 30000;

    private static volatile Snapshot snapshot = Snapshot.IDLE;
    private static volatile String newWorldFolder;
    private static volatile String activeWorld = "";
    private static volatile Path activeMarker;
    private static volatile ChunkyBridge bridge;
    private static long startedAtMs;
    private static long notRunningSinceMs;
    private static long lastHealthCheckMs;
    private static boolean missingChunkyLogged;

    private ChunkyAutoPregen() {
    }

    /** Called by the client world creation mixin before a new world opens. */
    public static void markNewWorld(String folderName) {
        if (folderName != null && !folderName.isBlank()) {
            newWorldFolder = folderName;
        }
    }

    public static Snapshot snapshot() {
        return snapshot;
    }

    public static boolean isPreparing() {
        return snapshot.phase() == Phase.PREPARING;
    }

    public static boolean isDone() {
        return snapshot.phase() == Phase.DONE;
    }

    public static void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        String createdFolder = newWorldFolder;
        newWorldFolder = null;
        resetState();
        if (server.isDedicatedServer()) {
            return;
        }
        if (!ModList.get().isLoaded("chunky")) {
            if (createdFolder != null && !missingChunkyLogged) {
                missingChunkyLogged = true;
                LanRenderMod.LOGGER.warn("Chunky auto pre-generation needs the Chunky mod, but it is not installed. New worlds open without pre-generation.");
            }
            return;
        }
        LanRenderConfig config = LanRenderConfig.read(FMLPaths.CONFIGDIR.get());
        if (!config.chunkyAutoPregen) {
            return;
        }
        Path worldDir = server.getWorldPath(LevelResource.ROOT);
        String folder = worldDir.getFileName() == null ? "" : worldDir.getFileName().toString();
        boolean newWorld = createdFolder != null && createdFolder.equals(folder);
        Path markerFile = worldDir.resolve(ChunkyAutoState.MARKER_FILE);
        ChunkyAutoState.Marker marker = ChunkyAutoState.read(markerFile);
        int radius;
        if (newWorld) {
            radius = config.chunkyAutoRadius;
        } else if (marker.status() == ChunkyAutoState.Status.PENDING) {
            radius = marker.radius() > 0 ? marker.radius() : config.chunkyAutoRadius;
        } else {
            return;
        }
        radius = Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, radius));

        String worldKey = server.overworld().dimension().location().toString();
        ChunkyBridge api;
        try {
            api = ChunkyBridge.create();
        } catch (Exception e) {
            LanRenderMod.LOGGER.warn("Chunky auto pre-generation could not reach Chunky: {}", e.toString());
            return;
        }

        if (!ChunkyAutoState.write(markerFile, ChunkyAutoState.Status.PENDING, radius)) {
            LanRenderMod.LOGGER.warn("Chunky auto pre-generation could not write its marker file: {}", markerFile);
        }
        synchronized (LOCK) {
            activeWorld = worldKey;
            activeMarker = markerFile;
            startedAtMs = System.currentTimeMillis();
            notRunningSinceMs = 0L;
            lastHealthCheckMs = 0L;
            snapshot = new Snapshot(Phase.PREPARING, 0f, 0L, -1L, 0d, false, radius);
        }

        ChunkyBridge.Listener listener = new ChunkyBridge.Listener() {
            @Override
            public void progress(ChunkyBridge.Progress progress) {
                onProgress(progress);
            }

            @Override
            public void complete(String world) {
                finish(world);
            }
        };
        boolean running;
        try {
            api.subscribe(listener);
            running = api.isRunning(worldKey);
            if (!running) {
                BlockPos spawn = server.overworld().getSharedSpawnPos();
                double centerX = spawn.getX() + 0.5d;
                double centerZ = spawn.getZ() + 0.5d;
                running = api.startTask(worldKey, "circle", centerX, centerZ, radius, radius, "concentric");
            }
        } catch (Exception e) {
            LanRenderMod.LOGGER.warn("Chunky auto pre-generation could not start: {}", e.toString());
            resetState();
            return;
        }
        if (!running) {
            LanRenderMod.LOGGER.warn("Chunky auto pre-generation did not start for {}. The world opens normally; the pending marker will try again on the next entry.", worldKey);
            resetState();
            return;
        }
        synchronized (LOCK) {
            if (snapshot.phase() == Phase.PREPARING) {
                bridge = api;
            }
        }
        LanRenderMod.LOGGER.info("Chunky auto pre-generation started: world={} source={} radius={} blocks worldFolder={}",
                worldKey, newWorld ? "new world" : "pending marker", radius, folder);
    }

    private static void onProgress(ChunkyBridge.Progress progress) {
        String world = activeWorld;
        if (world.isEmpty() || !world.equals(progress.world())) {
            return;
        }
        if (progress.complete()) {
            finish(world);
            return;
        }
        synchronized (LOCK) {
            Snapshot current = snapshot;
            if (current.phase() != Phase.PREPARING) {
                return;
            }
            float percent = Math.max(0f, Math.min(1f, progress.fractionPercent()));
            long chunks = Math.max(0L, progress.chunks());
            long eta = progress.etaSeconds() < 0L ? -1L : progress.etaSeconds();
            snapshot = new Snapshot(Phase.PREPARING, percent, chunks, eta, progress.rate(), true, current.radius());
        }
    }

    private static void finish(String world) {
        Path marker;
        int radius;
        long started;
        long chunks;
        double rate;
        synchronized (LOCK) {
            if (activeWorld.isEmpty() || !activeWorld.equals(world)) {
                return;
            }
            Snapshot current = snapshot;
            if (current.phase() != Phase.PREPARING) {
                return;
            }
            marker = activeMarker;
            radius = current.radius();
            started = startedAtMs;
            chunks = current.chunks();
            rate = current.rate();
            snapshot = new Snapshot(Phase.DONE, 1f, chunks, 0L, rate, true, radius);
            bridge = null;
        }
        if (marker != null && !ChunkyAutoState.write(marker, ChunkyAutoState.Status.DONE, radius)) {
            LanRenderMod.LOGGER.warn("Chunky auto pre-generation finished but could not write {}. The next entry will run it again.", marker);
        }
        long seconds = started > 0L ? Math.max(0L, (System.currentTimeMillis() - started) / 1000L) : 0L;
        LanRenderMod.LOGGER.info("Chunky auto pre-generation finished: world={} radius={} chunks={} time={}s",
                world, radius, chunks, seconds);
    }

    /**
     * Server thread health check. If the Chunky task disappears before it
     * reports completion, release the cover screen so the game is not locked.
     * The pending marker stays for the next entry.
     */
    public static void onServerTick(ServerTickEvent.Post event) {
        if (snapshot.phase() != Phase.PREPARING) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (now - lastHealthCheckMs < HEALTH_CHECK_INTERVAL_MS) {
                return;
            }
            lastHealthCheckMs = now;
        }
        ChunkyBridge api = bridge;
        String world = activeWorld;
        if (api == null || world.isEmpty()) {
            return;
        }
        if (api.isRunning(world)) {
            notRunningSinceMs = 0L;
            return;
        }
        if (notRunningSinceMs == 0L) {
            notRunningSinceMs = now;
            return;
        }
        if (now - notRunningSinceMs < TASK_GONE_GRACE_MS) {
            return;
        }
        boolean reset = false;
        synchronized (LOCK) {
            if (snapshot.phase() == Phase.PREPARING && world.equals(activeWorld)) {
                snapshot = Snapshot.IDLE;
                activeWorld = "";
                activeMarker = null;
                bridge = null;
                reset = true;
            }
        }
        if (reset) {
            LanRenderMod.LOGGER.warn("Chunky stopped before it finished {}. The world opens now; the next entry will try again.", world);
        }
    }

    /** Called by the cover screen after the short "World ready" hold. */
    public static void acknowledgeDone() {
        synchronized (LOCK) {
            if (snapshot.phase() == Phase.DONE) {
                snapshot = Snapshot.IDLE;
                activeWorld = "";
                activeMarker = null;
                bridge = null;
            }
        }
    }

    /** Clears client-side state when the player leaves the world. */
    public static void onClientLeave() {
        boolean wasPreparing;
        synchronized (LOCK) {
            wasPreparing = snapshot.phase() == Phase.PREPARING;
            snapshot = Snapshot.IDLE;
            activeWorld = "";
            activeMarker = null;
            bridge = null;
        }
        if (wasPreparing) {
            LanRenderMod.LOGGER.info("Chunky auto pre-generation was interrupted by leaving the world; it will continue on the next entry.");
        }
    }

    public static void onServerStopped() {
        resetState();
    }

    private static void resetState() {
        synchronized (LOCK) {
            snapshot = Snapshot.IDLE;
            activeWorld = "";
            activeMarker = null;
            bridge = null;
            startedAtMs = 0L;
            notRunningSinceMs = 0L;
            lastHealthCheckMs = 0L;
        }
    }
}
