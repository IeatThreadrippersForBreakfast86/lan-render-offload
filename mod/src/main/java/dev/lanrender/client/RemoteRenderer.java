package dev.lanrender.client;

import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.lanrender.LanRenderMod;
import dev.lanrender.net.RemoteEngine;
import dev.lanrender.protocol.Protocol;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Client-side bridge between Minecraft's render calls and the LAN receiver.
 *
 * <p>Vanilla and mod geometry that goes through RenderType/BufferUploader or
 * through chunk VertexBuffers is captured before the stock draw call. The
 * receiver performs model-view/projection math, frustum clipping and lighting,
 * then this class rasterizes the returned NDC vertices with vanilla shaders.</p>
 */
public final class RemoteRenderer {
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final ThreadLocal<Deque<Optional<RenderType>>> RENDER_TYPES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<Boolean> BYPASS = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final AtomicReference<ResourceLocation> TRACKED_TEXTURE = new AtomicReference<>();
    private static long lastErrorLogMs;

    private RemoteRenderer() {
    }

    // ---- hooks called by mixins -------------------------------------------------

    public static void pushRenderType(@Nullable RenderType type) {
        RENDER_TYPES.get().push(Optional.ofNullable(type));
    }

    public static void popRenderType() {
        Deque<Optional<RenderType>> stack = RENDER_TYPES.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
    }

    @Nullable
    public static RenderType currentRenderType() {
        Optional<RenderType> top = RENDER_TYPES.get().peek();
        return top == null ? null : top.orElse(null);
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
            RenderType renderType = currentRenderType();
            // Direct BufferUploader calls outside RenderType use custom shaders
            // and uniforms that the generic remote shader cannot reproduce.
            // Keep simple vanilla-shader direct draws (for example GUI blits)
            // and let everything else use the stock path.
            if (renderType == null && (!hasShader || !isSimpleImmediateShader(RenderSystem.getShader()))) {
                return false;
            }
            MeshSnapshot snapshot = MeshSnapshot.from(mesh);
            if (snapshot.vertexCount <= 0 || snapshot.vertexStride <= 0 || snapshot.vertexData.length == 0) {
                return false;
            }
            // 1.21.1 renders Mode.LINES and Mode.LINE_STRIP as triangle pairs
            // expanded by the rendertype_lines shader. Those raw triangles
            // collapse without that shader, so keep wide lines on the stock
            // path. DEBUG_LINES and DEBUG_LINE_STRIP are true GL lines and are
            // still offloaded.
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

            Protocol.DrawResult result = RemoteEngine.get().draw(request);
            if (result == null || result.error) {
                return !RemoteEngine.get().failOpen();
            }
            drawRemote(result, textured ? texture : null);
            return true;
        } catch (Throwable t) {
            logFailure("immediate draw", t);
            return !RemoteEngine.get().failOpen();
        }
    }

    /** Handles a static VertexBuffer drawn inside renderSectionLayer (chunk terrain). */
    public static boolean handleStaticDraw(VertexBuffer buffer, @Nullable ShaderInstance shader) {
        RenderType renderType = currentRenderType();
        if (renderType == null || isTranslucentChunkLayer(renderType)) {
            // Sky, stars, clouds and other static buffers outside chunk layers
            // keep the stock path because their extra shader state is custom.
            // Translucent chunk layers are sorted by a later index-buffer
            // upload that the snapshot does not track, so they also stay local.
            return false;
        }
        float ox = 0.0F;
        float oy = 0.0F;
        float oz = 0.0F;
        if (shader != null && shader.CHUNK_OFFSET != null) {
            Uniform chunkOffset = shader.CHUNK_OFFSET;
            FloatBuffer values = chunkOffset.getFloatBuffer();
            if (values != null && values.capacity() >= 3) {
                ox = values.get(0);
                oy = values.get(1);
                oz = values.get(2);
            }
        }
        return handleStaticInternal(
                buffer, matrixArray(RenderSystem.getModelViewMatrix()),
                matrixArray(RenderSystem.getProjectionMatrix()), ox, oy, oz, renderType);
    }

    /** Handles a static VertexBuffer drawn with explicit matrices inside a chunk layer. */
    public static boolean handleStaticDrawWithShader(VertexBuffer buffer, Matrix4f modelView, Matrix4f projection,
                                                     @Nullable ShaderInstance shader) {
        RenderType renderType = currentRenderType();
        if (renderType == null || isTranslucentChunkLayer(renderType)) {
            return false;
        }
        return handleStaticInternal(buffer, matrixArray(modelView), matrixArray(projection), 0.0F, 0.0F, 0.0F, renderType);
    }

    private static boolean handleStaticInternal(VertexBuffer buffer, float[] modelView, float[] projection,
                                                float ox, float oy, float oz, RenderType renderType) {
        if (isBypassed() || !RemoteEngine.get().isEnabled() || !RenderSystem.isOnRenderThread()) {
            return false;
        }
        try {
            RemoteVertexBuffer remoteBuffer = (RemoteVertexBuffer) (Object) buffer;
            MeshSnapshot snapshot = remoteBuffer.lanrender$snapshot();
            if (snapshot == null || snapshot.vertexCount <= 0 || snapshot.vertexData.length == 0) {
                return false;
            }
            if ("LINES".equals(snapshot.primitiveMode) || "LINE_STRIP".equals(snapshot.primitiveMode)) {
                return false;
            }

            ResourceLocation texture = textureOf(renderType);
            boolean textured = texture != null;
            float[] colorModulator = RenderSystem.getShaderColor().clone();
            float skyDarken = currentSkyDarken();
            float gamma = currentGamma();
            String textureName = textured ? texture.toString() : "";
            String renderTypeName = renderTypeName(renderType);

            StaticCacheKey key = new StaticCacheKey(
                    modelView, projection, colorModulator, ox, oy, oz, skyDarken, gamma, textureName, renderTypeName);
            Protocol.DrawResult result = null;
            if (key.equals(remoteBuffer.lanrender$cachedKey())) {
                result = remoteBuffer.lanrender$cachedResult();
            }
            if (result == null) {
                Protocol.DrawRequest request = buildRequest(
                        snapshot, modelView, projection, ox, oy, oz,
                        textured ? texture : null, renderTypeName, colorModulator, skyDarken, gamma);
                result = RemoteEngine.get().draw(request);
                if (result == null || result.error) {
                    return !RemoteEngine.get().failOpen();
                }
                remoteBuffer.lanrender$cache(key, result);
            }
            drawRemote(result, textured ? texture : null);
            return true;
        } catch (Throwable t) {
            logFailure("static buffer draw", t);
            return !RemoteEngine.get().failOpen();
        }
    }

    // ---- request building -------------------------------------------------------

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

    private static boolean isTranslucentChunkLayer(RenderType renderType) {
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

    // ---- drawing the receiver's result ------------------------------------------

    /**
     * Uploads returned NDC vertices through the vanilla buffer path while
     * bypassing the offload hook, using identity matrices and a simple
     * position/color/(texture) shader. Existing GL blend/depth/cull state set
     * by the RenderType stays active for this draw.
     */
    private static void drawRemote(Protocol.DrawResult result, @Nullable ResourceLocation texture) {
        if (result.vertexCount <= 0 || result.vertexData.length == 0) {
            return;
        }
        boolean textured = texture != null;
        VertexFormat.Mode mode = result.outputMode == Protocol.OUT_LINES
                ? VertexFormat.Mode.DEBUG_LINES : VertexFormat.Mode.TRIANGLES;
        VertexFormat format = textured ? DefaultVertexFormat.POSITION_TEX_COLOR : DefaultVertexFormat.POSITION_COLOR;

        Matrix4f savedProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting savedSorting = RenderSystem.getVertexSorting();
        ShaderInstance savedShader = RenderSystem.getShader();
        float[] savedColor = RenderSystem.getShaderColor().clone();
        int savedTextureId = RenderSystem.getShaderTexture(0);
        ResourceLocation savedTrackedTexture = trackedTexture();
        Matrix4fStack stack = RenderSystem.getModelViewStack();
        boolean previousBypass = isBypassed();

        BYPASS.set(Boolean.TRUE);
        stack.pushMatrix();
        try {
            stack.identity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(IDENTITY, savedSorting);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setShader(textured
                    ? GameRenderer::getPositionTexColorShader
                    : GameRenderer::getPositionColorShader);
            if (textured) {
                RenderSystem.setShaderTexture(0, texture);
            }

            BufferBuilder builder = Tesselator.getInstance().begin(mode, format);
            ByteBuffer data = ByteBuffer.wrap(result.vertexData).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < result.vertexCount; i++) {
                int base = i * Protocol.OUTPUT_VERTEX_BYTES;
                float x = data.getFloat(base);
                float y = data.getFloat(base + 4);
                float z = data.getFloat(base + 8);
                float u = data.getFloat(base + 12);
                float v = data.getFloat(base + 16);
                int r = data.get(base + 20) & 0xFF;
                int g = data.get(base + 21) & 0xFF;
                int b = data.get(base + 22) & 0xFF;
                int a = data.get(base + 23) & 0xFF;
                VertexConsumer consumer = builder.addVertex(x, y, z);
                if (textured) {
                    consumer.setUv(u, v);
                }
                consumer.setColor(r, g, b, a);
            }
            BufferUploader.drawWithShader(builder.buildOrThrow());
        } finally {
            stack.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(savedProjection, savedSorting);
            RenderSystem.setShaderColor(savedColor[0], savedColor[1], savedColor[2], savedColor[3]);
            if (savedShader != null) {
                RenderSystem.setShader(() -> savedShader);
            }
            RenderSystem._setShaderTexture(0, savedTextureId);
            // _setShaderTexture(int, int) clears the tracked location in the
            // RenderSystem mixin; put the previous location back for direct
            // draws that reuse the previous texture binding.
            TRACKED_TEXTURE.set(savedTrackedTexture);
            BYPASS.set(previousBypass);
        }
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

    private static void logFailure(String what, Throwable t) {
        long now = System.nanoTime() / 1_000_000L;
        if (now - lastErrorLogMs >= 10_000L) {
            lastErrorLogMs = now;
            LanRenderMod.LOGGER.error("LAN render offload failed during {}: {}", what, t.toString());
        }
    }

    // ---- cache key for static buffers -------------------------------------------

    public static final class StaticCacheKey {
        private final float[] modelView;
        private final float[] projection;
        private final float[] colorModulator;
        private final float ox;
        private final float oy;
        private final float oz;
        private final float skyDarken;
        private final float gamma;
        private final String texture;
        private final String renderType;

        StaticCacheKey(float[] modelView, float[] projection, float[] colorModulator,
                       float ox, float oy, float oz, float skyDarken, float gamma,
                       String texture, String renderType) {
            this.modelView = modelView;
            this.projection = projection;
            this.colorModulator = colorModulator;
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.skyDarken = skyDarken;
            this.gamma = gamma;
            this.texture = texture;
            this.renderType = renderType;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof StaticCacheKey key)) {
                return false;
            }
            return Float.compare(ox, key.ox) == 0
                    && Float.compare(oy, key.oy) == 0
                    && Float.compare(oz, key.oz) == 0
                    && Float.compare(skyDarken, key.skyDarken) == 0
                    && Float.compare(gamma, key.gamma) == 0
                    && Arrays.equals(modelView, key.modelView)
                    && Arrays.equals(projection, key.projection)
                    && Arrays.equals(colorModulator, key.colorModulator)
                    && texture.equals(key.texture)
                    && renderType.equals(key.renderType);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(ox, oy, oz, skyDarken, gamma, texture, renderType);
            result = 31 * result + Arrays.hashCode(modelView);
            result = 31 * result + Arrays.hashCode(projection);
            result = 31 * result + Arrays.hashCode(colorModulator);
            return result;
        }
    }
}
