package dev.lanrender.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.LanRenderMod;
import dev.lanrender.net.RemoteEngine;
import dev.lanrender.protocol.Protocol;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Client-side bridge between Minecraft's render calls and the LAN receiver.
 *
 * <p>Chunk terrain layers are collected per {@code renderSectionLayer} call and
 * sent as one batch request. The receiver caches parsed chunk meshes, so the
 * client only uploads a mesh when it is new or changed. Returned NDC vertices
 * for the whole layer go to the GPU in one upload and one draw call.</p>
 *
 * <p>Large immediate-mode batches are also offloaded; small ones stay local to
 * avoid network round-trip stalls on a slow CPU.</p>
 */
public final class RemoteRenderer {
    private static final ThreadLocal<RenderTypeStack> RENDER_TYPES = ThreadLocal.withInitial(RenderTypeStack::new);
    private static final ThreadLocal<Boolean> BYPASS = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<ChunkBatch> CHUNK_BATCH = ThreadLocal.withInitial(ChunkBatch::new);
    /** Buffer whose next draw() call must be cancelled; set by the bind redirect. */
    private static final ThreadLocal<VertexBuffer> HANDLED_DRAW = new ThreadLocal<>();
    private static final AtomicReference<ResourceLocation> TRACKED_TEXTURE = new AtomicReference<>();
    private static final AtomicLong NEXT_MESH_ID = new AtomicLong(1);
    private static long lastErrorLogMs;

    private RemoteRenderer() {
    }

    // ---- global state and mixin helpers -----------------------------------------

    public static long nextMeshId() {
        return NEXT_MESH_ID.getAndIncrement();
    }

    public static void pushRenderType(@Nullable RenderType type) {
        if (!RemoteEngine.get().isEnabled()) {
            return;
        }
        RENDER_TYPES.get().push(type);
    }

    public static void popRenderType() {
        if (!RemoteEngine.get().isEnabled()) {
            return;
        }
        RENDER_TYPES.get().pop();
    }

    @Nullable
    public static RenderType currentRenderType() {
        return RemoteEngine.get().isEnabled() ? RENDER_TYPES.get().peek() : null;
    }

    public static void trackTexture(@Nullable ResourceLocation location) {
        TRACKED_TEXTURE.set(location);
    }

    public static void clearTrackedTexture() {
        TRACKED_TEXTURE.set(null);
    }

    @Nullable
    public static ResourceLocation trackedTexture() {
        return TRACKED_TEXTURE.get();
    }

    public static boolean isBypassed() {
        return Boolean.TRUE.equals(BYPASS.get());
    }

    static void setBypassed(boolean value) {
        BYPASS.set(value);
    }

    // ---- chunk layer batching ---------------------------------------------------

    public static void beginChunkBatch(@Nullable RenderType renderType) {
        ChunkBatch batch = CHUNK_BATCH.get();
        batch.clear();
        batch.active = true;
        batch.renderType = renderType;
        // Cache once per layer instead of calling toString().toLowerCase()
        // for every chunk draw call.
        batch.translucent = isTranslucentChunkLayer(renderType);
        HANDLED_DRAW.remove();
    }

    public static void endChunkBatch() {
        ChunkBatch batch = CHUNK_BATCH.get();
        batch.clear();
        batch.renderType = null;
        batch.translucent = false;
        batch.active = false;
        HANDLED_DRAW.remove();
    }

    /**
     * Called instead of {@code VertexBuffer.bind()} inside renderSectionLayer.
     * When the receiver can take this chunk, the chunk is queued and the stock
     * bind is skipped. The following {@code VertexBuffer.draw()} is cancelled
     * by consumeStaticDrawHandled(). Returns false to keep the stock bind and
     * draw (for example for translucent or unsupported chunk layers).
     */
    public static boolean enqueueChunkDraw(VertexBuffer buffer, @Nullable ShaderInstance shader) {
        HANDLED_DRAW.remove();
        ChunkBatch batch = CHUNK_BATCH.get();
        if (!batch.active || batch.renderType == null || batch.translucent) {
            return false;
        }
        if (isBypassed() || !RenderSystem.isOnRenderThread()) {
            return false;
        }
        try {
            float ox = 0.0F;
            float oy = 0.0F;
            float oz = 0.0F;
            boolean hasChunkOffset = shader != null && shader.CHUNK_OFFSET != null;
            if (hasChunkOffset) {
                FloatBuffer values = shader.CHUNK_OFFSET.getFloatBuffer();
                if (values != null && values.capacity() >= 3) {
                    ox = values.get(0);
                    oy = values.get(1);
                    oz = values.get(2);
                }
            }
            if (!RemoteEngine.get().isEnabled()) {
                // Local fast path: compact region renderer when offload is off.
                // The compact mesh was captured at upload time, so no full
                // snapshot is needed here.
                if (!hasChunkOffset || !LocalTerrainRenderer.enqueue(buffer, ox, oy, oz)) {
                    return false;
                }
                HANDLED_DRAW.set(buffer);
                return true;
            }
            RemoteVertexBuffer remoteBuffer = (RemoteVertexBuffer) (Object) buffer;
            MeshSnapshot snapshot = remoteBuffer.lanrender$snapshot();
            if (snapshot == null || snapshot.vertexCount <= 0 || snapshot.vertexData.length == 0
                    || snapshot.vertexStride <= 0 || snapshot.elements.isEmpty()
                    || remoteBuffer.lanrender$meshId() == 0) {
                return false;
            }
            if ("LINES".equals(snapshot.primitiveMode) || "LINE_STRIP".equals(snapshot.primitiveMode)) {
                return false;
            }
            if (!RemoteEngine.get().isConnected() && !RemoteEngine.get().ensureConnected()) {
                if (!RemoteEngine.get().failOpen()) {
                    HANDLED_DRAW.set(buffer);
                    return true;
                }
                return false;
            }
            PendingChunk chunk = batch.obtain();
            chunk.buffer = buffer;
            chunk.remote = remoteBuffer;
            chunk.snapshot = snapshot;
            chunk.ox = ox;
            chunk.oy = oy;
            chunk.oz = oz;
            HANDLED_DRAW.set(buffer);
            return true;
        } catch (Throwable t) {
            logFailure("static buffer enqueue", t);
            if (!RemoteEngine.get().isEnabled()) {
                return false;
            }
            if (!RemoteEngine.get().failOpen()) {
                HANDLED_DRAW.set(buffer);
                return true;
            }
            return false;
        }
    }

    /** Returns true when the draw() call for this buffer must be cancelled. */
    public static boolean consumeStaticDrawHandled(VertexBuffer buffer) {
        if (HANDLED_DRAW.get() == buffer) {
            HANDLED_DRAW.remove();
            return true;
        }
        return false;
    }

    /**
     * Sends all chunks collected for one render layer, writes status flags
     * back to the vertex buffers, replays failed chunks locally when failOpen is
     * on, and draws all successful entries in one GPU draw call.
     */
    public static void flushChunkBatch(Matrix4f modelView, Matrix4f projection) {
        HANDLED_DRAW.remove();
        ChunkBatch batch = CHUNK_BATCH.get();
        if (!batch.active) {
            return;
        }
        if (!RemoteEngine.get().isEnabled()) {
            if (LocalTerrainRenderer.isCurrentLayerActive()) {
                try {
                    LocalTerrainRenderer.flush(modelView, projection);
                } finally {
                    batch.clear();
                }
            }
            return;
        }
        if (batch.size == 0) {
            return;
        }
        RenderType renderType = batch.renderType;
        if (!RemoteEngine.get().isEnabled() || isBypassed() || !RenderSystem.isOnRenderThread()) {
            replayStock(batch, null, 0);
            batch.clear();
            return;
        }
        boolean failOpen = RemoteEngine.get().failOpen();
        try {
            ResourceLocation texture = renderType == null ? null : textureOf(renderType);
            boolean textured = texture != null;

            Protocol.BatchRequest request = new Protocol.BatchRequest();
            request.entries = new ArrayList<>(batch.size);
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.getWindow() != null) {
                request.viewportWidth = minecraft.getWindow().getWidth();
                request.viewportHeight = minecraft.getWindow().getHeight();
            }
            request.flags = (textured ? 0 : Protocol.FLAG_OUTPUT_UNTEXTURED)
                    | (RemoteEngine.get().responseCompression() ? 0 : Protocol.FLAG_RESPONSE_UNCOMPRESSED);
            request.skyDarken = currentSkyDarken();
            request.gamma = currentGamma();
            request.colorModulator = RenderSystem.getShaderColor().clone();
            request.modelView = matrixArray(modelView);
            request.projection = matrixArray(projection);
            request.texture = textured ? texture.toString() : "";
            request.renderType = renderTypeName(renderType);

            long epoch = RemoteEngine.get().connectionEpoch();
            for (int i = 0; i < batch.size; i++) {
                PendingChunk chunk = batch.pool[i];
                Protocol.BatchEntry entry = chunk.entry;
                entry.reset();
                entry.meshId = chunk.remote.lanrender$meshId();
                entry.meshRevision = chunk.remote.lanrender$revision();
                entry.chunkOffsetX = chunk.ox;
                entry.chunkOffsetY = chunk.oy;
                entry.chunkOffsetZ = chunk.oz;
                if (chunk.remote.lanrender$uploadedEpoch() != epoch
                        || chunk.remote.lanrender$uploadedRevision() != entry.meshRevision) {
                    fillInlineMesh(entry, chunk.snapshot);
                    entry.flags |= Protocol.FLAG_BATCH_ENTRY_INLINE;
                }
                request.entries.add(entry);
            }

            Protocol.BatchResult result = RemoteEngine.get().drawBatch(request);
            if (result == null || result.error) {
                if (failOpen) {
                    replayStock(batch, null, 0);
                }
                return;
            }
            if (result.entries.length != batch.size) {
                logFailure("chunk batch", new IllegalStateException("entry count mismatch"));
                if (failOpen) {
                    replayStock(batch, null, 0);
                }
                return;
            }
            int expectedRecord = textured
                    ? Protocol.OUTPUT_VERTEX_BYTES_TEXTURED
                    : Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED;
            if (result.recordBytes != expectedRecord) {
                logFailure("chunk batch", new IllegalStateException("record size mismatch: " + result.recordBytes));
                if (failOpen) {
                    replayStock(batch, null, 0);
                }
                return;
            }

            int failedCount = 0;
            for (int i = 0; i < batch.size; i++) {
                PendingChunk chunk = batch.pool[i];
                Protocol.BatchEntryResult entryResult = result.entries[i];
                if (entryResult.status == Protocol.BatchEntryResult.STATUS_OK) {
                    chunk.remote.lanrender$markUploaded(epoch, chunk.remote.lanrender$revision());
                } else {
                    // A missing/old mesh is uploaded again in the next batch.
                    chunk.remote.lanrender$clearUploaded();
                    batch.failedIndices[failedCount++] = i;
                    if (entryResult.status == Protocol.BatchEntryResult.STATUS_ERROR) {
                        logFailure("chunk mesh " + chunk.remote.lanrender$meshId(),
                                new IllegalStateException(entryResult.message));
                    }
                }
            }
            if (failedCount > 0 && failOpen) {
                replayStock(batch, batch.failedIndices, failedCount);
            }
            FastVertexRenderer.drawBatch(result, texture);
        } catch (Throwable t) {
            logFailure("chunk batch", t);
            if (failOpen) {
                replayStock(batch, null, 0);
            }
        } finally {
            batch.clear();
        }
    }

    /**
     * Replays cancelled stock chunk draws on the local GPU. When entries is
     * null all queued chunks are replayed; otherwise indices[0..count) selects
     * a subset.
     */
    private static void replayStock(ChunkBatch batch, @Nullable int[] indices, int count) {
        if (batch.size == 0 || (indices != null && count == 0)) {
            return;
        }
        HANDLED_DRAW.remove();
        boolean previousBypass = isBypassed();
        setBypassed(true);
        try {
            ShaderInstance shader = RenderSystem.getShader();
            if (shader != null) {
                shader.apply();
            }
            int n = indices == null ? batch.size : count;
            for (int k = 0; k < n; k++) {
                PendingChunk chunk = batch.pool[indices == null ? k : indices[k]];
                if (shader != null && shader.CHUNK_OFFSET != null) {
                    shader.CHUNK_OFFSET.set(chunk.ox, chunk.oy, chunk.oz);
                    shader.CHUNK_OFFSET.upload();
                }
                chunk.buffer.bind();
                chunk.buffer.draw();
            }
        } catch (Throwable t) {
            logFailure("stock replay", t);
        } finally {
            HANDLED_DRAW.remove();
            setBypassed(previousBypass);
        }
    }

    private static void fillInlineMesh(Protocol.BatchEntry entry, MeshSnapshot snapshot) {
        entry.primitiveMode = snapshot.primitiveMode;
        entry.indexMode = snapshot.indexMode;
        entry.vertexCount = snapshot.vertexCount;
        entry.vertexStride = snapshot.vertexStride;
        entry.explicitIndexCount = snapshot.explicitIndexCount;
        entry.elements = snapshot.elements.toArray(new Protocol.Element[0]);
        entry.vertexData = snapshot.vertexData;
        entry.indexData = snapshot.indexData;
    }

    // ---- immediate draws --------------------------------------------------------

    /**
     * Handles an immediate-mode BufferUploader call. Returns true when the
     * caller must close the mesh and cancel the original draw call.
     */
    public static boolean handleImmediateDraw(@Nullable MeshData mesh, boolean hasShader) {
        if (mesh == null || isBypassed() || !RemoteEngine.get().isEnabled() || !RenderSystem.isOnRenderThread()) {
            return false;
        }
        try {
            MeshData.DrawState state = mesh.drawState();
            if (state.vertexCount() <= 0) {
                return false;
            }
            if (state.vertexCount() < RemoteEngine.get().immediateMinVertices()) {
                return false;
            }
            RenderType renderType = currentRenderType();
            // Direct BufferUploader calls outside RenderType use custom shaders
            // and uniforms that the generic remote shader cannot reproduce.
            if (renderType == null && (!hasShader || !isSimpleImmediateShader(RenderSystem.getShader()))) {
                return false;
            }
            MeshSnapshot snapshot = MeshSnapshot.from(mesh);
            if (snapshot.vertexCount <= 0 || snapshot.vertexStride <= 0 || snapshot.vertexData.length == 0) {
                return false;
            }
            // Mode.LINES/LINE_STRIP are expanded by rendertype_lines; keep them local.
            if ("LINES".equals(snapshot.primitiveMode) || "LINE_STRIP".equals(snapshot.primitiveMode)) {
                return false;
            }

            ResourceLocation texture = null;
            boolean textured = false;
            if (renderType != null) {
                texture = textureOf(renderType);
                textured = texture != null;
            } else {
                ResourceLocation tracked = trackedTexture();
                if (tracked != null && snapshot.hasUV0) {
                    texture = tracked;
                    textured = true;
                }
            }

            float[] modelView = matrixArray(RenderSystem.getModelViewMatrix());
            float[] projection = matrixArray(RenderSystem.getProjectionMatrix());
            float[] colorModulator = RenderSystem.getShaderColor().clone();
            float skyDarken = currentSkyDarken();
            float gamma = currentGamma();

            Protocol.DrawRequest request = buildRequest(
                    snapshot, modelView, projection, 0.0F, 0.0F, 0.0F,
                    textured ? texture : null, renderTypeName(renderType),
                    colorModulator, skyDarken, gamma);
            if (!RemoteEngine.get().responseCompression()) {
                request.flags |= Protocol.FLAG_RESPONSE_UNCOMPRESSED;
            }

            Protocol.DrawResult result = RemoteEngine.get().draw(request);
            if (result == null || result.error) {
                return !RemoteEngine.get().failOpen();
            }
            FastVertexRenderer.drawSingle(result, textured ? texture : null);
            return true;
        } catch (Throwable t) {
            logFailure("immediate draw", t);
            return !RemoteEngine.get().failOpen();
        }
    }

    // ---- request helpers --------------------------------------------------------

    private static Protocol.DrawRequest buildRequest(MeshSnapshot snapshot, float[] modelView, float[] projection,
                                                     float ox, float oy, float oz, @Nullable ResourceLocation texture,
                                                     String renderTypeName, float[] colorModulator,
                                                     float skyDarken, float gamma) {
        Protocol.DrawRequest request = new Protocol.DrawRequest();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getWindow() != null) {
            request.viewportWidth = minecraft.getWindow().getWidth();
            request.viewportHeight = minecraft.getWindow().getHeight();
        }
        request.skyDarken = skyDarken;
        request.gamma = gamma;
        request.colorModulator = colorModulator;
        request.modelView = modelView;
        request.projection = projection;
        request.chunkOffsetX = ox;
        request.chunkOffsetY = oy;
        request.chunkOffsetZ = oz;
        request.texture = texture == null ? "" : texture.toString();
        request.renderType = renderTypeName;
        request.primitiveMode = snapshot.primitiveMode;
        request.indexMode = snapshot.indexMode;
        request.vertexCount = snapshot.vertexCount;
        request.vertexStride = snapshot.vertexStride;
        request.explicitIndexCount = snapshot.explicitIndexCount;
        request.elements = snapshot.elements.toArray(new Protocol.Element[0]);
        request.vertexData = snapshot.vertexData;
        request.indexData = snapshot.indexData;
        return request;
    }

    private static boolean isTranslucentChunkLayer(@Nullable RenderType renderType) {
        if (renderType == null) {
            return false;
        }
        if (renderType == RenderType.translucent()) {
            return true;
        }
        return renderType.toString().toLowerCase(Locale.ROOT).contains("translucent");
    }

    private static boolean isSimpleImmediateShader(@Nullable ShaderInstance shader) {
        if (shader == null) {
            return false;
        }
        return shader == GameRenderer.getPositionColorShader()
                || shader == GameRenderer.getPositionTexColorShader()
                || shader == GameRenderer.getPositionTexShader();
    }

    private static float[] matrixArray(Matrix4f matrix) {
        float[] values = new float[16];
        matrix.get(values);
        return values;
    }

    @Nullable
    private static ResourceLocation textureOf(RenderType renderType) {
        if (renderType instanceof RemoteRenderTexture remote) {
            return remote.lanrender$texture();
        }
        return null;
    }

    private static String renderTypeName(@Nullable RenderType renderType) {
        return renderType == null ? "" : renderType.toString();
    }

    private static float currentSkyDarken() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            return Math.max(0.0F, Math.min(1.0F, minecraft.level.getSkyDarken(1.0F)));
        }
        return 1.0F;
    }

    private static float currentGamma() {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.options != null && minecraft.options.gamma() != null) {
                return (float) (double) minecraft.options.gamma().get();
            }
        } catch (Throwable ignored) {
        }
        return 0.0F;
    }

    static void logFailure(String what, Throwable t) {
        long now = System.nanoTime() / 1_000_000L;
        if (now - lastErrorLogMs >= 10_000L) {
            lastErrorLogMs = now;
            LanRenderMod.LOGGER.error("LAN render offload failed during {}: {}", what, t.toString());
        }
    }

    /** Small array stack without Optional allocation per layer. */
    private static final class RenderTypeStack {
        private RenderType[] values = new RenderType[16];
        private int size;

        void push(@Nullable RenderType type) {
            if (size == values.length) {
                values = Arrays.copyOf(values, size * 2);
            }
            values[size++] = type;
        }

        void pop() {
            if (size > 0) {
                values[--size] = null;
            }
        }

        @Nullable
        RenderType peek() {
            return size == 0 ? null : values[size - 1];
        }
    }

    private static final class PendingChunk {
        VertexBuffer buffer;
        RemoteVertexBuffer remote;
        MeshSnapshot snapshot;
        float ox;
        float oy;
        float oz;
        final Protocol.BatchEntry entry = new Protocol.BatchEntry();
    }

    private static final class ChunkBatch {
        boolean active;
        boolean translucent;
        RenderType renderType;
        PendingChunk[] pool = new PendingChunk[256];
        int[] failedIndices = new int[256];
        int size;

        PendingChunk obtain() {
            if (size == pool.length) {
                pool = Arrays.copyOf(pool, pool.length * 2);
                failedIndices = new int[pool.length];
            }
            PendingChunk chunk = pool[size];
            if (chunk == null) {
                chunk = new PendingChunk();
                pool[size] = chunk;
            }
            size++;
            return chunk;
        }

        void clear() {
            for (int i = 0; i < size; i++) {
                PendingChunk chunk = pool[i];
                chunk.buffer = null;
                chunk.remote = null;
                chunk.snapshot = null;
                chunk.entry.reset();
            }
            size = 0;
        }
    }
}
