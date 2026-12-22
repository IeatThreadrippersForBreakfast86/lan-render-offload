package dev.lanrender.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.LanRenderMod;
import dev.lanrender.client.arena.ArenaAllocator;
import dev.lanrender.net.RemoteEngine;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;

/**
 * Classic local terrain renderer: 20-byte vertices in 8 x 4 x 8 section
 * region pages. This is the fallback when {@code terrainEngine} is
 * {@code "classic"}. The new {@code arena} engine is the default.
 *
 * <p>Each page holds up to 8192 vertices (160 KiB) of a region and uses the
 * shared quad index buffer. Visible chunks are grouped per page with an
 * intrusive linked list and a reusable array queue, so a frame does not build
 * a set of pages or a list per page. One multi-draw call draws each touched
 * page. The page allocator is the same primitive first-fit allocator used by
 * the arena engine.</p>
 */
public final class LocalTerrainRenderer {
    private static final int STANDARD_PAGE_VERTICES = 8192;
    private static final int MAX_PAGE_BYTES = TerrainVertexCodec.MAX_VERTICES * TerrainVertexCodec.VERTEX_BYTES;
    private static final int MAX_PAGE_DRAWS = 512;
    private static final int VERTEX_BYTES = TerrainVertexCodec.VERTEX_BYTES;

    private static final IdentityHashMap<VertexBuffer, ChunkEntry> ENTRIES = new IdentityHashMap<>();
    private static final HashMap<RegionKey, Region> REGIONS = new HashMap<>();
    private static ChunkEntry[] queue = new ChunkEntry[1024];
    private static int queueSize;
    private static Page[] touched = new Page[128];
    private static int touchedCount;

    private static boolean layerActive;
    private static int layerId = -1;
    private static int layerToken;
    private static double camX;
    private static double camY;
    private static double camZ;

    private static int program;
    private static boolean programFailed;
    private static int locModelView;
    private static int locProjection;
    private static int locRegionOrigin;
    private static int locFogShape;
    private static int locSampler0;
    private static int locSampler2;
    private static int locColorModulator;
    private static int locFogStart;
    private static int locFogEnd;
    private static int locFogColor;
    private static int locAlphaCutoff;

    private static int quadEbo;
    private static ByteBuffer uploadScratch;
    private static FloatBuffer matrixScratch;
    private static IntBuffer countsScratch;
    private static IntBuffer basesScratch;
    private static PointerBuffer pointersScratch;

    private static long lastErrorLogMs;

    private LocalTerrainRenderer() {
    }

    static int layerId(@Nullable RenderType renderType) {
        if (renderType == null) {
            return -1;
        }
        if (renderType == RenderType.solid()) {
            return 0;
        }
        if (renderType == RenderType.cutout()) {
            return 1;
        }
        if (renderType == RenderType.cutoutMipped()) {
            return 2;
        }
        return -1;
    }

    public static void beginLayer(@Nullable RenderType renderType, double x, double y, double z) {
        queueSize = 0;
        touchedCount = 0;
        if (!RemoteEngine.get().localTerrainEnabled()) {
            layerActive = false;
            layerId = -1;
            return;
        }
        int id = layerId(renderType);
        if (id < 0) {
            layerActive = false;
            layerId = -1;
            return;
        }
        layerActive = true;
        layerId = id;
        layerToken++;
        if (layerToken == 0) {
            layerToken = 1;
        }
        camX = x;
        camY = y;
        camZ = z;
    }

    public static void endLayer() {
        clearLayerLists();
        clearQueue();
        layerActive = false;
        layerId = -1;
    }

    /** Releases all pages when leaving or joining a world. */
    public static void requestReset() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(LocalTerrainRenderer::reset);
        } else {
            reset();
        }
    }

    private static void reset() {
        try {
            for (Region region : REGIONS.values()) {
                for (Page page : region.pages) {
                    if (page.vao != 0) {
                        GlStateManager._glDeleteVertexArrays(page.vao);
                        page.vao = 0;
                    }
                    if (page.vbo != 0) {
                        GlStateManager._glDeleteBuffers(page.vbo);
                        page.vbo = 0;
                    }
                }
            }
            if (program != 0) {
                GL20.glDeleteProgram(program);
                program = 0;
            }
            if (quadEbo != 0) {
                GlStateManager._glDeleteBuffers(quadEbo);
                quadEbo = 0;
            }
        } catch (Throwable t) {
            logFailure("local terrain reset", t);
        } finally {
            ENTRIES.clear();
            REGIONS.clear();
            for (int i = 0; i < touchedCount; i++) {
                touched[i] = null;
            }
            touchedCount = 0;
            clearQueue();
            layerActive = false;
            layerId = -1;
        }
    }

    static boolean isCurrentLayerActive() {
        return layerActive;
    }

    /**
     * Tries to queue one static chunk mesh for the classic compact batch.
     * Returns false to keep the stock VertexBuffer bind and draw.
     */
    static boolean enqueue(VertexBuffer buffer, float ox, float oy, float oz) {
        if (!layerActive) {
            return false;
        }
        try {
            RemoteVertexBuffer remote = (RemoteVertexBuffer) (Object) buffer;
            int revision = remote.lanrender$revision();

            double originX = (double) ox + camX;
            double originY = (double) oy + camY;
            double originZ = (double) oz + camZ;
            int sectionX = (int) Math.round(originX / 16.0D);
            int sectionY = (int) Math.round(originY / 16.0D);
            int sectionZ = (int) Math.round(originZ / 16.0D);

            ChunkEntry existing = ENTRIES.get(buffer);
            if (existing != null && existing.revision == revision && existing.layerId == layerId
                    && existing.sectionX == sectionX && existing.sectionY == sectionY
                    && existing.sectionZ == sectionZ) {
                queueEntry(existing);
                return true;
            }
            if (existing != null) {
                removeEntry(buffer, existing);
            }

            LocalTerrainMesh mesh = remote.lanrender$localTerrainMesh();
            if (mesh == null) {
                return false;
            }
            if (!PerformanceEngine.tryReserveUpload(mesh.data.length)) {
                return false;
            }
            int vertexCount = mesh.vertexCount;
            int rx = TerrainRegionMath.regionCoord(sectionX, TerrainRegionMath.REGION_SECTIONS_X);
            int ry = TerrainRegionMath.regionCoord(sectionY, TerrainRegionMath.REGION_SECTIONS_Y);
            int rz = TerrainRegionMath.regionCoord(sectionZ, TerrainRegionMath.REGION_SECTIONS_Z);
            RegionKey key = new RegionKey(layerId, rx, ry, rz);
            int sectionIndex = TerrainRegionMath.sectionIndex(sectionX, sectionY, sectionZ);

            Region region = REGIONS.get(key);
            if (region == null) {
                region = new Region(key);
                REGIONS.put(key, region);
            }
            Page page = null;
            int startVertex = -1;
            for (int i = 0; i < region.pages.size(); i++) {
                Page candidate = region.pages.get(i);
                startVertex = candidate.allocate(vertexCount);
                if (startVertex >= 0) {
                    page = candidate;
                    break;
                }
            }
            if (page == null) {
                int capacity = Math.max(vertexCount, STANDARD_PAGE_VERTICES);
                page = createPage(region, capacity);
                startVertex = page.allocate(vertexCount);
                if (startVertex < 0) {
                    cleanupEmptyPage(page);
                    return false;
                }
            }
            try {
                uploadPageData(page, mesh.data, startVertex, sectionIndex);
            } catch (Throwable t) {
                page.release(startVertex, vertexCount);
                cleanupEmptyPage(page);
                throw t;
            }

            ChunkEntry entry = new ChunkEntry(buffer, revision, layerId,
                    sectionX, sectionY, sectionZ, page, startVertex, vertexCount / 4);
            ENTRIES.put(buffer, entry);
            remote.lanrender$setLocalTerrainMesh(null);
            queueEntry(entry);
            return true;
        } catch (Throwable t) {
            logFailure("local terrain enqueue", t);
            return false;
        }
    }

    private static void queueEntry(ChunkEntry entry) {
        if (entry.queuedToken == layerToken) {
            return;
        }
        entry.queuedToken = layerToken;
        entry.drawn = false;
        if (queueSize == queue.length) {
            queue = Arrays.copyOf(queue, queue.length * 2);
        }
        queue[queueSize++] = entry;

        Page page = entry.page;
        if (page.frameToken != layerToken) {
            page.frameToken = layerToken;
            page.frameHead = null;
            page.frameTail = null;
            if (touchedCount == touched.length) {
                touched = Arrays.copyOf(touched, touched.length * 2);
            }
            touched[touchedCount++] = page;
        }
        entry.nextInPage = null;
        if (page.frameTail == null) {
            page.frameHead = entry;
        } else {
            page.frameTail.nextInPage = entry;
        }
        page.frameTail = entry;
    }

    /** Called when a VertexBuffer is closed or re-uploaded. Safe from any thread. */
    public static void requestInvalidate(VertexBuffer buffer) {
        if (!RemoteEngine.get().localTerrainEnabled()) {
            return;
        }
        int expectedRevision = ((RemoteVertexBuffer) (Object) buffer).lanrender$revision();
        if (RenderSystem.isOnRenderThread()) {
            invalidate(buffer, expectedRevision);
        } else {
            RenderSystem.recordRenderCall(() -> invalidate(buffer, expectedRevision));
        }
    }

    private static void invalidate(VertexBuffer buffer, int expectedRevision) {
        try {
            ChunkEntry entry = ENTRIES.get(buffer);
            if (entry != null && entry.revision == expectedRevision) {
                ENTRIES.remove(buffer);
                entry.removed = true;
                Page page = entry.page;
                page.release(entry.startVertex, entry.quads * 4);
                cleanupEmptyPage(page);
            }
        } catch (Throwable t) {
            logFailure("local terrain release", t);
        }
    }

    static void flush(Matrix4f modelView, Matrix4f projection) {
        if (!layerActive || queueSize == 0) {
            clearLayerLists();
            clearQueue();
            return;
        }
        try {
            if (!ensureProgram()) {
                replayStockAll();
                return;
            }
            ensureDrawScratch();
            int savedProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            int savedVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int savedActiveTexture = GlStateManager._getActiveTexture();
            GlStateManager._activeTexture(GL13.GL_TEXTURE0);
            int savedTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GlStateManager._activeTexture(GL13.GL_TEXTURE2);
            int savedTex2 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GlStateManager._activeTexture(savedActiveTexture);
            try {
                GL20.glUseProgram(program);

                int tex0 = RenderSystem.getShaderTexture(0);
                int tex2 = RenderSystem.getShaderTexture(2);
                if (tex0 <= 0 || tex2 <= 0) {
                    throw new IllegalStateException("terrain textures are not bound");
                }
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                GlStateManager._bindTexture(tex0);
                GlStateManager._activeTexture(GL13.GL_TEXTURE2);
                GlStateManager._bindTexture(tex2);
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);

                setMatrix(locModelView, modelView);
                setMatrix(locProjection, projection);

                float[] color = RenderSystem.getShaderColor();
                GL20.glUniform4f(locColorModulator, color[0], color[1], color[2], color[3]);
                GL20.glUniform1f(locFogStart, RenderSystem.getShaderFogStart());
                GL20.glUniform1f(locFogEnd, RenderSystem.getShaderFogEnd());
                float[] fogColor = RenderSystem.getShaderFogColor();
                GL20.glUniform4f(locFogColor, fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
                FogShape fogShape = RenderSystem.getShaderFogShape();
                GL20.glUniform1i(locFogShape, fogShape == null ? 0 : fogShape.getIndex());
                GL20.glUniform1f(locAlphaCutoff, layerId == 1 ? 0.1F : (layerId == 2 ? 0.5F : 0.0F));

                for (int i = 0; i < touchedCount; i++) {
                    Page page = touched[i];
                    if (page == null || page.frameToken != layerToken || page.frameHead == null) {
                        continue;
                    }
                    countsScratch.clear();
                    basesScratch.clear();
                    int drawCount = 0;
                    for (ChunkEntry entry = page.frameHead; entry != null; entry = entry.nextInPage) {
                        if (entry.removed) {
                            continue;
                        }
                        if (drawCount >= MAX_PAGE_DRAWS) {
                            throw new IllegalStateException("too many terrain draws per page: " + drawCount);
                        }
                        countsScratch.put(entry.quads * 6);
                        basesScratch.put(entry.startVertex);
                        drawCount++;
                    }
                    if (drawCount == 0) {
                        continue;
                    }
                    countsScratch.flip();
                    basesScratch.flip();
                    pointersScratch.position(0).limit(drawCount);

                    GL20.glUniform3f(locRegionOrigin,
                            (float) (page.region.originX - camX),
                            (float) (page.region.originY - camY),
                            (float) (page.region.originZ - camZ));
                    GlStateManager._glBindVertexArray(page.vao);
                    GL32.glMultiDrawElementsBaseVertex(GL11.GL_TRIANGLES, countsScratch,
                            GL11.GL_UNSIGNED_SHORT, pointersScratch, basesScratch);
                    for (ChunkEntry drawn = page.frameHead; drawn != null; drawn = drawn.nextInPage) {
                        if (!drawn.removed) {
                            drawn.drawn = true;
                        }
                    }
                }
            } finally {
                GlStateManager._glBindVertexArray(savedVao);
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                GlStateManager._bindTexture(savedTex0);
                GlStateManager._activeTexture(GL13.GL_TEXTURE2);
                GlStateManager._bindTexture(savedTex2);
                GlStateManager._activeTexture(savedActiveTexture);
                GL20.glUseProgram(savedProgram);
            }
        } catch (Throwable t) {
            logFailure("local terrain draw", t);
            replayStockAll();
        } finally {
            clearLayerLists();
            clearQueue();
        }
    }

    private static void clearLayerLists() {
        for (int i = 0; i < touchedCount; i++) {
            Page page = touched[i];
            if (page == null) {
                continue;
            }
            if (page.frameToken == layerToken) {
                page.frameToken = 0;
                page.frameHead = null;
                page.frameTail = null;
                if (page.allocator.used() == 0) {
                    cleanupEmptyPage(page);
                }
            }
            touched[i] = null;
        }
        touchedCount = 0;
    }

    private static void clearQueue() {
        for (int i = 0; i < queueSize; i++) {
            queue[i] = null;
        }
        queueSize = 0;
    }

    private static void replayStockAll() {
        boolean previousBypass = RemoteRenderer.isBypassed();
        RemoteRenderer.setBypassed(true);
        try {
            ShaderInstance shader = RenderSystem.getShader();
            if (shader != null) {
                shader.apply();
            }
            for (int i = 0; i < queueSize; i++) {
                ChunkEntry entry = queue[i];
                if (entry == null || entry.removed || entry.drawn) {
                    continue;
                }
                if (shader != null && shader.CHUNK_OFFSET != null) {
                    shader.CHUNK_OFFSET.set(
                            (float) (entry.sectionX * 16.0D - camX),
                            (float) (entry.sectionY * 16.0D - camY),
                            (float) (entry.sectionZ * 16.0D - camZ));
                    shader.CHUNK_OFFSET.upload();
                }
                entry.buffer.bind();
                entry.buffer.draw();
            }
        } catch (Throwable t) {
            logFailure("local terrain stock replay", t);
        } finally {
            RemoteRenderer.setBypassed(previousBypass);
        }
    }

    private static Page createPage(Region region, int capacity) {
        Page page = new Page(region, capacity);
        int savedVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int savedArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        boolean ok = false;
        try {
            page.vao = GlStateManager._glGenVertexArrays();
            page.vbo = GlStateManager._glGenBuffers();
            if (page.vao == 0 || page.vbo == 0) {
                throw new IllegalStateException("could not create terrain page buffers");
            }
            GlStateManager._glBindVertexArray(page.vao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, page.vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) capacity * VERTEX_BYTES, GL15.GL_DYNAMIC_DRAW);

            if (quadEbo == 0) {
                int ebo = GlStateManager._glGenBuffers();
                if (ebo == 0) {
                    throw new IllegalStateException("could not create shared quad index buffer");
                }
                GlStateManager._glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buildQuadIndices(), GL15.GL_STATIC_DRAW);
                quadEbo = ebo;
            } else {
                GlStateManager._glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, quadEbo);
            }

            setupVertexAttributes();
            ok = true;
        } finally {
            GlStateManager._glBindVertexArray(savedVao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, savedArrayBuffer);
            if (!ok) {
                if (page.vao != 0) {
                    GlStateManager._glDeleteVertexArrays(page.vao);
                    page.vao = 0;
                }
                if (page.vbo != 0) {
                    GlStateManager._glDeleteBuffers(page.vbo);
                    page.vbo = 0;
                }
            }
        }
        region.pages.add(page);
        return page;
    }

    private static void setupVertexAttributes() {
        GL30.glVertexAttribIPointer(0, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 0L);
        GL30.glVertexAttribIPointer(1, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 4L);
        GL30.glVertexAttribIPointer(2, 4, GL11.GL_UNSIGNED_BYTE, VERTEX_BYTES, 8L);
        GL30.glVertexAttribIPointer(3, 2, GL11.GL_UNSIGNED_SHORT, VERTEX_BYTES, 12L);
        GL30.glVertexAttribIPointer(4, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 16L);
        for (int i = 0; i < 5; i++) {
            GL20.glEnableVertexAttribArray(i);
        }
    }

    private static ShortBuffer buildQuadIndices() {
        ShortBuffer indices = BufferUtils.createShortBuffer(TerrainVertexCodec.MAX_QUADS * 6);
        for (int quad = 0; quad < TerrainVertexCodec.MAX_QUADS; quad++) {
            int base = quad * 4;
            // Same triangle order and winding as RenderSystem's shared quad
            // index buffer in vanilla 1.21.1.
            indices.put((short) base);
            indices.put((short) (base + 1));
            indices.put((short) (base + 2));
            indices.put((short) (base + 2));
            indices.put((short) (base + 3));
            indices.put((short) base);
        }
        indices.flip();
        return indices;
    }

    private static void uploadPageData(Page page, byte[] compact, int startVertex, int sectionIndex) {
        byte sectionByte = (byte) sectionIndex;
        for (int offset = 18; offset < compact.length; offset += VERTEX_BYTES) {
            compact[offset] = sectionByte;
        }
        if (uploadScratch == null || uploadScratch.capacity() < compact.length) {
            uploadScratch = BufferUtils.createByteBuffer(Math.max(MAX_PAGE_BYTES, compact.length));
        }
        uploadScratch.clear();
        uploadScratch.put(compact);
        uploadScratch.flip();

        int savedArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        try {
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, page.vbo);
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) startVertex * VERTEX_BYTES, uploadScratch);
        } finally {
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, savedArrayBuffer);
        }
    }

    private static void removeEntry(VertexBuffer buffer, ChunkEntry entry) {
        ENTRIES.remove(buffer);
        entry.removed = true;
        Page page = entry.page;
        page.release(entry.startVertex, entry.quads * 4);
        cleanupEmptyPage(page);
    }

    private static void cleanupEmptyPage(Page page) {
        if (page.allocator.used() != 0) {
            return;
        }
        if (page.frameToken == layerToken && page.frameHead != null) {
            return;
        }
        Region region = page.region;
        if (!region.pages.remove(page)) {
            return;
        }
        if (page.vao != 0) {
            GlStateManager._glDeleteVertexArrays(page.vao);
            page.vao = 0;
        }
        if (page.vbo != 0) {
            GlStateManager._glDeleteBuffers(page.vbo);
            page.vbo = 0;
        }
        cleanupEmptyRegion(region);
    }

    private static void cleanupEmptyRegion(Region region) {
        if (region.pages.isEmpty()) {
            REGIONS.remove(region.key);
        }
    }

    private static boolean ensureProgram() {
        if (program != 0) {
            return true;
        }
        if (programFailed) {
            return false;
        }
        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        try {
            int vertex = compileShader(GL20.GL_VERTEX_SHADER, VERTEX_SHADER);
            int fragment = compileShader(GL20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
            int linked = GL20.glCreateProgram();
            GL20.glAttachShader(linked, vertex);
            GL20.glAttachShader(linked, fragment);
            GL20.glBindAttribLocation(linked, 0, "aPosHi");
            GL20.glBindAttribLocation(linked, 1, "aPosLo");
            GL20.glBindAttribLocation(linked, 2, "aColor");
            GL20.glBindAttribLocation(linked, 3, "aUV");
            GL20.glBindAttribLocation(linked, 4, "aLightData");
            GL20.glLinkProgram(linked);
            GL20.glDeleteShader(vertex);
            GL20.glDeleteShader(fragment);
            if (GL20.glGetProgrami(linked, GL20.GL_LINK_STATUS) == 0) {
                String log = GL20.glGetProgramInfoLog(linked, 8192);
                GL20.glDeleteProgram(linked);
                throw new IllegalStateException("local terrain shader link failed: " + log);
            }
            program = linked;
            locModelView = GL20.glGetUniformLocation(program, "ModelViewMat");
            locProjection = GL20.glGetUniformLocation(program, "ProjMat");
            locRegionOrigin = GL20.glGetUniformLocation(program, "RegionOrigin");
            locFogShape = GL20.glGetUniformLocation(program, "FogShape");
            locSampler0 = GL20.glGetUniformLocation(program, "Sampler0");
            locSampler2 = GL20.glGetUniformLocation(program, "Sampler2");
            locColorModulator = GL20.glGetUniformLocation(program, "ColorModulator");
            locFogStart = GL20.glGetUniformLocation(program, "FogStart");
            locFogEnd = GL20.glGetUniformLocation(program, "FogEnd");
            locFogColor = GL20.glGetUniformLocation(program, "FogColor");
            locAlphaCutoff = GL20.glGetUniformLocation(program, "AlphaCutoff");

            GL20.glUseProgram(program);
            GL20.glUniform1i(locSampler0, 0);
            GL20.glUniform1i(locSampler2, 2);
            LanRenderMod.LOGGER.info("Local terrain renderer active: 20-byte vertices, region multi-draw");
            return true;
        } catch (Throwable t) {
            programFailed = true;
            logFailure("local terrain shader setup", t);
            return false;
        } finally {
            GL20.glUseProgram(previousProgram);
        }
    }

    private static int compileShader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            String log = GL20.glGetShaderInfoLog(shader, 8192);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("local terrain shader compile failed: " + log);
        }
        return shader;
    }

    private static void setMatrix(int location, Matrix4f matrix) {
        if (matrixScratch == null) {
            matrixScratch = BufferUtils.createFloatBuffer(16);
        }
        matrixScratch.clear();
        matrix.get(matrixScratch);
        // JOML's get(FloatBuffer) does not advance the position, so a flip()
        // here would set the limit to 0 and upload no matrix data.
        matrixScratch.position(0).limit(16);
        GL20.glUniformMatrix4fv(location, false, matrixScratch);
    }

    private static void ensureDrawScratch() {
        if (countsScratch != null) {
            return;
        }
        countsScratch = BufferUtils.createIntBuffer(MAX_PAGE_DRAWS);
        basesScratch = BufferUtils.createIntBuffer(MAX_PAGE_DRAWS);
        pointersScratch = BufferUtils.createPointerBuffer(MAX_PAGE_DRAWS);
        for (int i = 0; i < MAX_PAGE_DRAWS; i++) {
            pointersScratch.put(0L);
        }
        pointersScratch.flip();
    }

    private static void logFailure(String what, Throwable t) {
        long now = System.nanoTime() / 1_000_000L;
        if (now - lastErrorLogMs >= 10_000L) {
            lastErrorLogMs = now;
            LanRenderMod.LOGGER.warn("Local terrain optimiser failed during {}: {} (using stock draws)", what, t.toString());
        }
    }

    private record RegionKey(int layerId, int rx, int ry, int rz) {
    }

    private static final class Region {
        final RegionKey key;
        final int originX;
        final int originY;
        final int originZ;
        final ArrayList<Page> pages = new ArrayList<>();

        Region(RegionKey key) {
            this.key = key;
            this.originX = TerrainRegionMath.regionOriginX(key.rx());
            this.originY = TerrainRegionMath.regionOriginY(key.ry());
            this.originZ = TerrainRegionMath.regionOriginZ(key.rz());
        }
    }

    private static final class ChunkEntry {
        final VertexBuffer buffer;
        final int revision;
        final int layerId;
        final int sectionX;
        final int sectionY;
        final int sectionZ;
        final Page page;
        final int startVertex;
        final int quads;
        ChunkEntry nextInPage;
        int queuedToken;
        boolean removed;
        boolean drawn;

        ChunkEntry(VertexBuffer buffer, int revision, int layerId,
                   int sectionX, int sectionY, int sectionZ, Page page, int startVertex, int quads) {
            this.buffer = buffer;
            this.revision = revision;
            this.layerId = layerId;
            this.sectionX = sectionX;
            this.sectionY = sectionY;
            this.sectionZ = sectionZ;
            this.page = page;
            this.startVertex = startVertex;
            this.quads = quads;
        }
    }

    private static final class Page {
        final Region region;
        final ArenaAllocator allocator;
        int vao;
        int vbo;
        int frameToken;
        ChunkEntry frameHead;
        ChunkEntry frameTail;

        Page(Region region, int capacity) {
            this.region = region;
            this.allocator = new ArenaAllocator(capacity);
        }

        int allocate(int count) {
            return allocator.allocate(count);
        }

        void release(int start, int count) {
            allocator.release(start, count);
        }
    }

    private static final String VERTEX_SHADER = """
            #version 150
            in uint aPosHi;
            in uint aPosLo;
            in uvec4 aColor;
            in uvec2 aUV;
            in uint aLightData;
            uniform mat4 ModelViewMat;
            uniform mat4 ProjMat;
            uniform vec3 RegionOrigin;
            uniform int FogShape;
            uniform sampler2D Sampler2;
            out float vertexDistance;
            out vec4 vertexColor;
            out vec2 texCoord0;

            float fog_distance(vec3 pos, int shape) {
                if (shape == 0) {
                    return length(pos);
                }
                float distXZ = length(pos.xz);
                float distY = abs(pos.y);
                return max(distXZ, distY);
            }

            vec4 sample_lightmap(vec2 uv) {
                return texture(Sampler2, clamp(uv / 256.0, vec2(0.03125), vec2(0.96875)));
            }

            void main() {
                uint qx = ((aPosHi & 1023u) << 10) | (aPosLo & 1023u);
                uint qy = (((aPosHi >> 10) & 1023u) << 10) | ((aPosLo >> 10) & 1023u);
                uint qz = (((aPosHi >> 20) & 1023u) << 10) | ((aPosLo >> 20) & 1023u);
                vec3 localPos = (vec3(float(qx), float(qy), float(qz)) / 1048575.0) * 32.0 - 8.0;
                uint section = (aLightData >> 16) & 255u;
                float sx = float(section & 7u);
                float sz = float((section >> 3) & 7u);
                float sy = float((section >> 6) & 3u);
                vec3 pos = RegionOrigin + vec3(sx, sy, sz) * 16.0 + localPos;
                gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
                vertexDistance = fog_distance(pos, FogShape);
                vec2 lightUv = vec2(float(aLightData & 255u), float((aLightData >> 8) & 255u));
                vec4 vertexColorBytes = vec4(float(aColor.x), float(aColor.y), float(aColor.z), float(aColor.w));
                vertexColor = (vertexColorBytes / 255.0) * sample_lightmap(lightUv);
                texCoord0 = vec2(float(aUV.x), float(aUV.y)) / 65535.0;
            }
            """;

    private static final String FRAGMENT_SHADER = """
            #version 150
            uniform sampler2D Sampler0;
            uniform vec4 ColorModulator;
            uniform float FogStart;
            uniform float FogEnd;
            uniform vec4 FogColor;
            uniform float AlphaCutoff;
            in float vertexDistance;
            in vec4 vertexColor;
            in vec2 texCoord0;
            out vec4 fragColor;

            void main() {
                vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
                if (AlphaCutoff > 0.0 && color.a < AlphaCutoff) {
                    discard;
                }
                if (vertexDistance <= FogStart) {
                    fragColor = color;
                    return;
                }
                float fogValue = vertexDistance < FogEnd ? smoothstep(FogStart, FogEnd, vertexDistance) : 1.0;
                fragColor = vec4(mix(color.rgb, FogColor.rgb, fogValue * FogColor.a), color.a);
            }
            """;
}
