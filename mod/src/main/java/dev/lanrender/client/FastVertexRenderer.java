package dev.lanrender.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.lanrender.LanRenderMod;
import dev.lanrender.protocol.Protocol;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Draws receiver-computed NDC vertices on the client GPU.
 *
 * <p>The fast path keeps one VAO/VBO per output vertex format, uploads the
 * whole layer buffer once with glBufferData and draws each visible chunk range
 * with glDrawArrays. It uses the same vanilla simple shaders and RenderType
 * GL state as the stock path, so textures, tinting and cutout stay identical.
 * A BufferBuilder fallback keeps drawings working when GL resource setup
 * fails.</p>
 */
final class FastVertexRenderer {
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static long lastErrorLogMs;

    private static int texturedVao;
    private static int texturedVbo;
    private static int colorVao;
    private static int colorVbo;
    private static ByteBuffer scratch;

    private FastVertexRenderer() {
    }

    static void drawSingle(Protocol.DrawResult result, @Nullable ResourceLocation texture) {
        if (result.vertexCount <= 0 || result.vertexData.length == 0) {
            return;
        }
        boolean textured = texture != null;
        int targetRecord = textured ? Protocol.OUTPUT_VERTEX_BYTES_TEXTURED : Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED;
        if (result.vertexData.length != result.vertexCount * result.recordBytes) {
            throw new IllegalStateException("single draw vertex data length mismatch");
        }
        if (result.recordBytes == Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED && targetRecord == Protocol.OUTPUT_VERTEX_BYTES_TEXTURED) {
            throw new IllegalStateException("textured draw received compact vertices");
        }
        try {
            drawFast(result.vertexData, result.recordBytes, targetRecord, textured, texture, null, result.vertexCount);
        } catch (Throwable t) {
            logFailure("fast single draw", t);
            drawSlow(result.vertexData, result.recordBytes, targetRecord, textured, texture);
        }
    }

    static void drawBatch(Protocol.BatchResult result, @Nullable ResourceLocation texture) {
        if (result.vertexData.length == 0) {
            return;
        }
        boolean textured = texture != null;
        int targetRecord = textured ? Protocol.OUTPUT_VERTEX_BYTES_TEXTURED : Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED;
        if (result.recordBytes != targetRecord) {
            throw new IllegalStateException("batch record size " + result.recordBytes + " does not match expected " + targetRecord);
        }
        if (result.vertexData.length % result.recordBytes != 0) {
            throw new IllegalStateException("batch vertex data length mismatch");
        }
        try {
            drawFast(result.vertexData, result.recordBytes, targetRecord, textured, texture, result, 0);
        } catch (Throwable t) {
            logFailure("fast batch draw", t);
            drawSlow(result.vertexData, result.recordBytes, targetRecord, textured, texture);
        }
    }

    private static void drawFast(byte[] data, int sourceRecordBytes, int targetRecordBytes, boolean textured,
                                 @Nullable ResourceLocation texture, @Nullable Protocol.BatchResult batch,
                                 int singleVertexCount) {
        ShaderInstance simple = textured
                ? GameRenderer.getPositionTexColorShader()
                : GameRenderer.getPositionColorShader();
        if (simple == null) {
            throw new IllegalStateException("simple shader is not initialized");
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getWindow() == null) {
            throw new IllegalStateException("window is not ready");
        }

        ensureGlResources();
        int vao = textured ? texturedVao : colorVao;
        int vbo = textured ? texturedVbo : colorVbo;
        if (vao == 0 || vbo == 0) {
            throw new IllegalStateException("vertex array is not ready");
        }

        int targetBytes = (data.length / sourceRecordBytes) * targetRecordBytes;
        if (scratch == null || scratch.capacity() < targetBytes) {
            int capacity = Math.max(targetBytes, 1 << 20);
            scratch = ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN);
        }
        scratch.clear();
        if (sourceRecordBytes == targetRecordBytes) {
            scratch.put(data);
        } else if (sourceRecordBytes == Protocol.OUTPUT_VERTEX_BYTES_TEXTURED
                && targetRecordBytes == Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED) {
            // Compact 24-byte (xyz, uv, rgba) to 16-byte (xyz, rgba).
            for (int src = 0; src + 24 <= data.length; src += 24) {
                scratch.put(data, src, 12);
                scratch.put(data, src + 20, 4);
            }
        } else {
            throw new IllegalStateException("unsupported vertex conversion " + sourceRecordBytes + " -> " + targetRecordBytes);
        }
        scratch.flip();

        ShaderInstance savedShader = RenderSystem.getShader();
        float[] savedColor = RenderSystem.getShaderColor().clone();
        int savedTextureId = RenderSystem.getShaderTexture(0);
        ResourceLocation savedTrackedTexture = RemoteRenderer.trackedTexture();

        try {
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setShader(() -> simple);
            if (textured) {
                RenderSystem.setShaderTexture(0, texture);
            }
            simple.setDefaultUniforms(VertexFormat.Mode.TRIANGLES, IDENTITY, IDENTITY, minecraft.getWindow());
            simple.apply();

            GlStateManager._glBindVertexArray(vao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            RenderSystem.glBufferData(GL15.GL_ARRAY_BUFFER, scratch, GL15.GL_STREAM_DRAW);

            // The receiver only appends vertices of successful entries, in
            // request order. One draw call over the whole combined buffer has
            // the same triangle order as per-chunk draws and removes nearly
            // all draw-call overhead on the weak sender CPU.
            int drawVertices = batch != null ? batch.vertexData.length / batch.recordBytes : singleVertexCount;
            if (drawVertices > 0) {
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, drawVertices);
            }
        } finally {
            GlStateManager._glBindVertexArray(0);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            RenderSystem.setShaderColor(savedColor[0], savedColor[1], savedColor[2], savedColor[3]);
            if (savedShader != null) {
                RenderSystem.setShader(() -> savedShader);
            }
            RenderSystem._setShaderTexture(0, savedTextureId);
            RemoteRenderer.trackTexture(savedTrackedTexture);
        }
    }

    private static void ensureGlResources() {
        if (texturedVao == 0) {
            int[] ids = createGlResources(DefaultVertexFormat.POSITION_TEX_COLOR);
            texturedVao = ids[0];
            texturedVbo = ids[1];
        }
        if (colorVao == 0) {
            int[] ids = createGlResources(DefaultVertexFormat.POSITION_COLOR);
            colorVao = ids[0];
            colorVbo = ids[1];
        }
    }

    private static int[] createGlResources(VertexFormat format) {
        int vao = GlStateManager._glGenVertexArrays();
        int vbo = GlStateManager._glGenBuffers();
        GlStateManager._glBindVertexArray(vao);
        GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        format.setupBufferState();
        GlStateManager._glBindVertexArray(0);
        GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        if (vao == 0 || vbo == 0) {
            throw new IllegalStateException("glGenVertexArrays/glGenBuffers returned 0");
        }
        return new int[]{vao, vbo};
    }

    /**
     * Compatibility fallback: builds one vanilla BufferBuilder and draws it
     * with the simple shader under bypass, with identity projection/modelview.
     */
    private static void drawSlow(byte[] data, int sourceRecordBytes, int targetRecordBytes, boolean textured,
                                 @Nullable ResourceLocation texture) {
        boolean compactTarget = targetRecordBytes == Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED;
        VertexFormat format = textured ? DefaultVertexFormat.POSITION_TEX_COLOR : DefaultVertexFormat.POSITION_COLOR;

        Matrix4f savedProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting savedSorting = RenderSystem.getVertexSorting();
        ShaderInstance savedShader = RenderSystem.getShader();
        float[] savedColor = RenderSystem.getShaderColor().clone();
        int savedTextureId = RenderSystem.getShaderTexture(0);
        ResourceLocation savedTrackedTexture = RemoteRenderer.trackedTexture();
        Matrix4fStack stack = RenderSystem.getModelViewStack();
        boolean previousBypass = RemoteRenderer.isBypassed();

        RemoteRenderer.setBypassed(true);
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

            BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, format);
            ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int vertexCount = data.length / sourceRecordBytes;
            for (int i = 0; i < vertexCount; i++) {
                int base = i * sourceRecordBytes;
                float x = buffer.getFloat(base);
                float y = buffer.getFloat(base + 4);
                float z = buffer.getFloat(base + 8);
                VertexConsumer consumer = builder.addVertex(x, y, z);
                if (compactTarget) {
                    int colorOffset = sourceRecordBytes == 16 ? base + 12 : base + 20;
                    consumer.setColor(buffer.get(colorOffset) & 0xFF, buffer.get(colorOffset + 1) & 0xFF,
                            buffer.get(colorOffset + 2) & 0xFF, buffer.get(colorOffset + 3) & 0xFF);
                } else if (sourceRecordBytes == 24) {
                    consumer.setUv(buffer.getFloat(base + 12), buffer.getFloat(base + 16));
                    consumer.setColor(buffer.get(base + 20) & 0xFF, buffer.get(base + 21) & 0xFF,
                            buffer.get(base + 22) & 0xFF, buffer.get(base + 23) & 0xFF);
                } else {
                    throw new IllegalStateException("cannot build textured vertices from compact data");
                }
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
            RemoteRenderer.trackTexture(savedTrackedTexture);
            RemoteRenderer.setBypassed(previousBypass);
        }
    }

    private static void logFailure(String what, Throwable t) {
        long now = System.nanoTime() / 1_000_000L;
        if (now - lastErrorLogMs >= 10_000L) {
            lastErrorLogMs = now;
            LanRenderMod.LOGGER.warn("Fast vertex draw failed during {}: {} (using fallback)", what, t.toString());
        }
    }
}
