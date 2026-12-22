package dev.lanrender.net;

import dev.lanrender.LanRenderConfig;
import dev.lanrender.LanRenderMod;
import dev.lanrender.protocol.Protocol;
import net.neoforged.fml.ModList;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns the receiver connection. One draw is in flight at a time so the render
 * thread can submit geometry and consume the result in strict order.
 */
public final class RemoteEngine {
    public static final String CLIENT_NAME = "lanrender-neoforge-0.2.0";
    private static final RemoteEngine INSTANCE = new RemoteEngine();
    private static final long ERROR_LOG_INTERVAL_MS = 10_000L;

    private final Object lock = new Object();
    private LanRenderConfig config = new LanRenderConfig();
    private ReceiverClient client;
    private long connectionEpoch;
    private long nextConnectAttempt;
    private long lastErrorLog;

    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong batches = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong bytesOut = new AtomicLong();
    private final AtomicLong bytesIn = new AtomicLong();
    private final AtomicLong verticesIn = new AtomicLong();
    private final AtomicLong verticesOut = new AtomicLong();
    private volatile boolean everConnected;
    private volatile String lastError = "";
    // Lock-free copies for render-thread hot paths (immediate draws, chunk binds).
    private volatile boolean offloadEnabled;
    private volatile boolean failOpenCache = true;
    private volatile boolean responseCompressionCache = true;
    private volatile int immediateMinVerticesCache = 4096;
    private volatile boolean localTerrainEnabledCache;
    private volatile boolean arenaTerrainEnabledCache;
    private volatile boolean externalTerrainRendererCache;

    private RemoteEngine() {
    }

    public static RemoteEngine get() {
        return INSTANCE;
    }

    public void configure(LanRenderConfig newConfig) {
        synchronized (lock) {
            closeLocked();
            this.config = newConfig;
            this.nextConnectAttempt = 0L;
            this.lastErrorLog = 0L;
            this.externalTerrainRendererCache = hasExternalTerrainRenderer();
            this.offloadEnabled = newConfig.enabled && newConfig.receiverHost != null
                    && !newConfig.receiverHost.isBlank() && !this.externalTerrainRendererCache;
            this.failOpenCache = newConfig.failOpen;
            this.responseCompressionCache = newConfig.responseCompression;
            this.immediateMinVerticesCache = Math.max(0, newConfig.immediateMinVertices);
            this.localTerrainEnabledCache = !this.offloadEnabled
                    && newConfig.localOptimizations && newConfig.localTerrainBatching
                    && !this.externalTerrainRendererCache;
            this.arenaTerrainEnabledCache = this.localTerrainEnabledCache
                    && LanRenderConfig.ENGINE_ARENA.equals(newConfig.terrainEngine);
        }
    }

    public LanRenderConfig config() {
        synchronized (lock) {
            return config;
        }
    }

    public boolean isEnabled() {
        return offloadEnabled;
    }

    public boolean failOpen() {
        return failOpenCache;
    }

    public int immediateMinVertices() {
        return immediateMinVerticesCache;
    }

    public boolean responseCompression() {
        return responseCompressionCache;
    }

    /** Local compact terrain path: offload is off and both local toggles are on. */
    public boolean localTerrainEnabled() {
        return localTerrainEnabledCache;
    }

    /** Local terrain uses the new arena engine instead of the classic page engine. */
    public boolean arenaTerrainEnabled() {
        return arenaTerrainEnabledCache;
    }

    /** True when Sodium or Embeddium is installed and owns terrain rendering. */
    public boolean externalTerrainRenderer() {
        return externalTerrainRendererCache;
    }

    /** Incremented on every successful connect; receiver mesh cache is per connection. */
    public long connectionEpoch() {
        synchronized (lock) {
            return connectionEpoch;
        }
    }

    public boolean isConnected() {
        synchronized (lock) {
            return client != null && !client.isClosed();
        }
    }

    public void reconnectNow() {
        synchronized (lock) {
            closeLocked();
            nextConnectAttempt = 0L;
        }
    }

    public void disconnect() {
        synchronized (lock) {
            closeLocked();
            nextConnectAttempt = 0L;
        }
    }

    /**
     * Tries to connect if allowed by the reconnect back-off. Never throws.
     */
    public boolean ensureConnected() {
        synchronized (lock) {
            return connectLocked() != null;
        }
    }

    /**
     * Sends one draw request and waits for the transformed vertices. Returns
     * null when the receiver is unavailable or the request failed. The caller
     * decides whether to fall back to local drawing.
     */
    public Protocol.DrawResult draw(Protocol.DrawRequest request) {
        synchronized (lock) {
            ReceiverClient active = connectLocked();
            if (active == null) {
                return null;
            }
            requests.incrementAndGet();
            verticesIn.addAndGet(request.vertexCount);
            bytesOut.addAndGet(request.vertexData.length + request.indexData.length);
            try {
                Protocol.DrawResult result = active.draw(request);
                if (result.error) {
                    errors.incrementAndGet();
                    lastError = "receiver: " + result.message;
                    logError("Receiver rejected a draw: " + result.message);
                    return null;
                }
                bytesIn.addAndGet(result.vertexData.length);
                verticesOut.addAndGet(result.vertexCount);
                return result;
            } catch (IOException e) {
                errors.incrementAndGet();
                lastError = e.toString();
                closeLocked();
                nextConnectAttempt = now() + config.autoReconnectMs;
                logError("Renderer connection failed: " + e);
                return null;
            } catch (RuntimeException e) {
                errors.incrementAndGet();
                lastError = e.toString();
                closeLocked();
                nextConnectAttempt = now() + config.autoReconnectMs;
                logError("Unexpected renderer error: " + e);
                return null;
            }
        }
    }

    /**
     * Sends one batched chunk-layer request. Returns null on transport or
     * global receiver error; per-entry status is returned in the result.
     */
    public Protocol.BatchResult drawBatch(Protocol.BatchRequest request) {
        synchronized (lock) {
            ReceiverClient active = connectLocked();
            if (active == null) {
                return null;
            }
            requests.incrementAndGet();
            batches.incrementAndGet();
            long inlineVertices = 0;
            long inlineBytes = 0;
            for (Protocol.BatchEntry entry : request.entries) {
                if (entry.hasInlineMesh()) {
                    inlineVertices += entry.vertexCount;
                    inlineBytes += entry.vertexData.length + entry.indexData.length;
                }
            }
            verticesIn.addAndGet(inlineVertices);
            bytesOut.addAndGet(inlineBytes);
            try {
                Protocol.BatchResult result = active.drawBatch(request);
                if (result.error || result.entries.length != request.entries.size()) {
                    errors.incrementAndGet();
                    lastError = "receiver: " + (result.message.isEmpty() ? "batch rejected" : result.message);
                    logError("Receiver rejected a batch draw: " + result.message);
                    return null;
                }
                bytesIn.addAndGet(result.vertexData.length);
                verticesOut.addAndGet(result.vertexData.length / Math.max(1, result.recordBytes));
                return result;
            } catch (IOException e) {
                errors.incrementAndGet();
                lastError = e.toString();
                closeLocked();
                nextConnectAttempt = now() + config.autoReconnectMs;
                logError("Renderer connection failed: " + e);
                return null;
            } catch (RuntimeException e) {
                errors.incrementAndGet();
                lastError = e.toString();
                closeLocked();
                nextConnectAttempt = now() + config.autoReconnectMs;
                logError("Unexpected renderer error: " + e);
                return null;
            }
        }
    }

    private ReceiverClient connectLocked() {
        if (client != null) {
            if (!client.isClosed()) {
                return client;
            }
            closeLocked();
        }
        LanRenderConfig c = config;
        if (!c.enabled || c.receiverHost == null || c.receiverHost.isBlank()) {
            return null;
        }
        long now = now();
        if (now < nextConnectAttempt) {
            return null;
        }
        try {
            ReceiverClient connected = ReceiverClient.connect(
                    c.receiverHost, c.receiverPort, c.token, CLIENT_NAME,
                    c.connectTimeoutMs, c.requestTimeoutMs, c.compression);
            client = connected;
            connectionEpoch++;
            everConnected = true;
            lastError = "";
            LanRenderMod.LOGGER.info("Connected to LAN render receiver at {}:{}", c.receiverHost, c.receiverPort);
            return connected;
        } catch (IOException | RuntimeException e) {
            lastError = e.toString();
            nextConnectAttempt = now + c.autoReconnectMs;
            logError("Cannot connect to LAN render receiver at " + c.receiverHost + ":" + c.receiverPort + ": " + e);
            return null;
        }
    }

    private void closeLocked() {
        if (client != null) {
            client.close();
            client = null;
            if (everConnected) {
                LanRenderMod.LOGGER.info("Disconnected from LAN render receiver");
            }
        }
    }

    private void logError(String message) {
        long now = now();
        if (now - lastErrorLog >= ERROR_LOG_INTERVAL_MS) {
            lastErrorLog = now;
            LanRenderMod.LOGGER.warn("{} (further errors are quiet for {} s)", message, ERROR_LOG_INTERVAL_MS / 1000);
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    private static boolean hasExternalTerrainRenderer() {
        try {
            ModList modList = ModList.get();
            return modList != null
                    && (modList.isLoaded("sodium") || modList.isLoaded("embeddium"));
        } catch (Throwable t) {
            return false;
        }
    }

    public String statusLine() {
        synchronized (lock) {
            return "connected=" + (client != null && !client.isClosed())
                    + " epoch=" + connectionEpoch
                    + " requests=" + requests.get()
                    + " batches=" + batches.get()
                    + " errors=" + errors.get()
                    + " verticesOut=" + verticesOut.get()
                    + " bytesOut=" + bytesOut.get()
                    + " bytesIn=" + bytesIn.get()
                    + (lastError.isEmpty() ? "" : " lastError=" + lastError);
        }
    }
}
