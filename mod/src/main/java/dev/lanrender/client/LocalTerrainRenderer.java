package dev.lanrender.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.LanRenderMod;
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
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;

/**
 * Local terrain renderer used when LAN offload is off and local optimisations
 * are enabled. It replaces per-section VBO binds and per-section shader
 * uniform updates for solid, cutout and cutout_mipped terrain with region
 * arenas and one multi-draw call per region page.
 *
 * <p>Chunk meshes are packed from vanilla 32-byte BLOCK vertices into 20-byte
 * vertices (37.5% smaller). Vertices are stored in shared GPU pages (160 KiB
 * standard pages, right-sized pages for large chunks) per 8 x 4 x 8 section
 * region. A shared quad index buffer is used for all
 * pages, so chunks share one draw call per page through
 * {@code glMultiDrawElementsBaseVertex}. Vanilla still receives the normal
 * VertexBuffer upload, so any unsupported mesh or failure can replay the
 * original draw.</p>
 */
public final class LocalTerrainRenderer {
    /** Small pages keep VRAM waste low for regions with few visible chunks. */
    private static final int STANDARD_PAGE_VERTICES = 8192;
    private static final int MAX_PAGE_BYTES = TerrainVertexCodec.MAX_VERTICES * TerrainVertexCodec.VERTEX_BYTES;
    private static final int MAX_PAGE_DRAWS = 512;
    private static final int VERTEX_BYTES = TerrainVertexCodec.VERTEX_BYTES;

    private static final IdentityHashMap<VertexBuffer, ChunkEntry> ENTRIES = new IdentityHashMap<>();
    private static final HashMap<RegionKey, Region> REGIONS = new HashMap<>();
    private static final ArrayList<ChunkEntry> QUEUE = new ArrayList<>();
    private static final LinkedHashSet<Page> TOUCHED_PAGES = new LinkedHashSet<>();

    private static boolean layerActive;
    private static int layerId = -1;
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

    static boolean supports(@Nullable RenderType renderType) {
        return layerId(renderType) >= 0;
    }

    public static void beginLayer(@Nullable RenderType renderType, double x, double y, double z) {
        QUEUE.clear();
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
        camX = x;
        camY = y;
        camZ = z;
    }

    public static void endLayer() {
        QUEUE.clear();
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
                    page.frameEntries.clear();
                    if (page.vao != 0) {
                        GlStateManager._glDeleteVertexArrays(page.vao);
                    }
                    if (page.vbo != 0) {
                        GlStateManager._glDeleteBuffers(page.vbo);
                    }
                }
            }
        } catch (Throwable t) {
            logFailure("local terrain reset", t);
        } finally {
            ENTRIES.clear();
            REGIONS.clear();
            QUEUE.clear();
            TOUCHED_PAGES.clear();
            layerActive = false;
            layerId = -1;
        }
    }

    static boolean isCurrentLayerActive() {
        return layerActive;
    }

    /**
     * Tries to queue one static chunk mesh for the local compact batch. Returns
     * false to keep the stock VertexBuffer bind and draw for this chunk.
     */
    static boolean enqueue(VertexBuffer buffer, MeshSnapshot snapshot, float ox, float oy, float oz) {
        if (!layerActive || !RemoteEngine.get().localTerrainEnabled()) {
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

            int rx = TerrainRegionMath.regionCoord(sectionX, TerrainRegionMath.REGION_SECTIONS_X);
            int ry = TerrainRegionMath.regionCoord(sectionY, TerrainRegionMath.REGION_SECTIONS_Y);
            int rz = TerrainRegionMath.regionCoord(sectionZ, TerrainRegionMath.REGION_SECTIONS_Z);
            RegionKey key = new RegionKey(layerId, rx, ry, rz);
            int sectionIndex = TerrainRegionMath.sectionIndex(sectionX, sectionY, sectionZ);

            ChunkEntry existing = ENTRIES.get(buffer);
            if (existing != null && existing.revision == revision && existing.layerId == layerId
                    && existing.sectionIndex == sectionIndex && existing.regionKey.equals(key)) {
                QUEUE.add(existing);
                return true;
            }
            if (existing != null) {
                removeEntry(buffer, existing);
            }

            ProtocolElements elements = ProtocolElements.of(snapshot);
            if (!TerrainVertexCodec.supports(elements.array, snapshot.vertexStride, snapshot.vertexCount,
                    snapshot.vertexData, snapshot.primitiveMode, snapshot.explicitIndexCount)) {
                return false;
            }
            byte[] compact = TerrainVertexCodec.compress(elements.array, snapshot.vertexStride,
                    snapshot.vertexCount, snapshot.vertexData, sectionIndex);
            if (compact == null) {
                return false;
            }

            int vertexCount = snapshot.vertexCount;
            Region region = REGIONS.get(key);
            if (region == null) {
                region = new Region(key);
                REGIONS.put(key, region);
            }
            Allocation allocation = allocate(region, vertexCount);
            if (allocation == null) {
                cleanupEmptyRegion(region);
                return false;
            }
            try {
                uploadPageData(allocation.page, compact, allocation.startVertex);
            } catch (Throwable t) {
                allocation.page.release(allocation.startVertex, vertexCount);
                cleanupEmptyPage(allocation.page);
                throw t;
            }

            ChunkEntry entry = new ChunkEntry(buffer, revision, layerId, sectionIndex,
                    sectionX, sectionY, sectionZ, key, allocation.page, allocation.startVertex,
                    vertexCount / 4);
            ENTRIES.put(buffer, entry);
            QUEUE.add(entry);
            return true;
        } catch (Throwable t) {
            logFailure("local terrain enqueue", t);
            return false;
        }
    }

    /** Called when a VertexBuffer is closed. Safe from any thread. */
    public static void requestInvalidate(VertexBuffer buffer) {
        if (!RemoteEngine.get().localTerrainEnabled()) {
            return;
        }
        if (RenderSystem.isOnRenderThread()) {
            invalidate(buffer);
        } else {
            RenderSystem.recordRenderCall(() -> invalidate(buffer));
        }
    }

    private static void invalidate(VertexBuffer buffer) {
        try {
            ChunkEntry entry = ENTRIES.remove(buffer);
            if (entry != null) {
                Page page = entry.page;
                page.release(entry.startVertex, entry.quads * 4);
                cleanupEmptyPage(page);
            }
        } catch (Throwable t) {
            logFailure("local terrain release", t);
        }
    }

    static void flush(Matrix4f modelView, Matrix4f projection) {
        if (!layerActive || QUEUE.isEmpty()) {
            QUEUE.clear();
            return;
        }
        try {
            TOUCHED_PAGES.clear();
            for (int i = 0; i < QUEUE.size(); i++) {
                ChunkEntry entry = QUEUE.get(i);
                Page page = entry.page;
                if (page.frameEntries.isEmpty()) {
                    TOUCHED_PAGES.add(page);
                }
                page.frameEntries.add(entry);
            }

            if (!ensureProgram()) {
                replayStockAll();
                return;
            }

            int savedProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            int savedVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int savedActiveTexture = GlStateManager._getActiveTexture();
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

                for (Page page : TOUCHED_PAGES) {
                    int count = page.frameEntries.size();
                    if (count == 0) {
                        continue;
                    }
                    if (count > MAX_PAGE_DRAWS) {
                        throw new IllegalStateException("too many terrain draws per page: " + count);
                    }
                    countsScratch.clear();
                    basesScratch.clear();
                    pointersScratch.clear();
                    for (int i = 0; i < count; i++) {
                        ChunkEntry entry = page.frameEntries.get(i);
                        countsScratch.put(entry.quads * 6);
                        basesScratch.put(entry.startVertex);
                        pointersScratch.put(0L);
                    }
                    countsScratch.flip();
                    basesScratch.flip();
                    pointersScratch.flip();

                    GL20.glUniform3f(locRegionOrigin,
                            (float) (page.region.originX - camX),
                            (float) (page.region.originY - camY),
                            (float) (page.region.originZ - camZ));
                    GlStateManager._glBindVertexArray(page.vao);
                    GL32.glMultiDrawElementsBaseVertex(GL11.GL_TRIANGLES, countsScratch,
                            GL11.GL_UNSIGNED_SHORT, pointersScratch, basesScratch);
                }
            } finally {
                GlStateManager._glBindVertexArray(savedVao);
                GlStateManager._activeTexture(savedActiveTexture);
                GL20.glUseProgram(savedProgram);
            }
        } catch (Throwable t) {
            logFailure("local terrain draw", t);
            replayStockAll();
        } finally {
            for (Page page : TOUCHED_PAGES) {
                page.frameEntries.clear();
            }
            TOUCHED_PAGES.clear();
            QUEUE.clear();
        }
    }

    private static void replayStockAll() {
        boolean previousBypass = RemoteRenderer.isBypassed();
        RemoteRenderer.setBypassed(true);
        try {
            ShaderInstance shader = RenderSystem.getShader();
            if (shader != null) {
                shader.apply();
            }
            for (int i = 0; i < QUEUE.size(); i++) {
                ChunkEntry entry = QUEUE.get(i);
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

    private static Allocation allocate(Region region, int vertexCount) {
        for (int i = 0; i < region.pages.size(); i++) {
            Page page = region.pages.get(i);
            int start = page.allocate(vertexCount);
            if (start >= 0) {
                return new Allocation(page, start);
            }
        }
        // Large chunks get their own right-sized page; normal chunks use a
        // standard small page so sparsely populated regions waste little VRAM.
        int capacity = Math.max(vertexCount, STANDARD_PAGE_VERTICES);
        Page page = createPage(region, capacity);
        int start = page.allocate(vertexCount);
        if (start < 0) {
            cleanupEmptyPage(page);
            return null;
        }
        return new Allocation(page, start);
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
                quadEbo = GlStateManager._glGenBuffers();
                if (quadEbo == 0) {
                    throw new IllegalStateException("could not create shared quad index buffer");
                }
                GlStateManager._glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, quadEbo);
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buildQuadIndices(), GL15.GL_STATIC_DRAW);
            } else {
                GlStateManager._glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, quadEbo);
            }

            GL30.glVertexAttribIPointer(0, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 0L);
            GL30.glVertexAttribIPointer(1, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 4L);
            GL30.glVertexAttribIPointer(2, 4, GL11.GL_UNSIGNED_BYTE, VERTEX_BYTES, 8L);
            GL30.glVertexAttribIPointer(3, 2, GL11.GL_UNSIGNED_SHORT, VERTEX_BYTES, 12L);
            GL30.glVertexAttribIPointer(4, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 16L);
            for (int i = 0; i < 5; i++) {
                GL20.glEnableVertexAttribArray(i);
            }
            ok = true;
        } finally {
            GlStateManager._glBindVertexArray(savedVao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, savedArrayBuffer);
            if (!ok) {
                if (page.vao != 0) {
                    GlStateManager._glDeleteVertexArrays(page.vao);
                }
                if (page.vbo != 0) {
                    GlStateManager._glDeleteBuffers(page.vbo);
                }
            }
        }
        region.pages.add(page);
        return page;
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

    private static void uploadPageData(Page page, byte[] compact, int startVertex) {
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
        Page page = entry.page;
        page.release(entry.startVertex, entry.quads * 4);
        cleanupEmptyPage(page);
    }

    private static void cleanupEmptyPage(Page page) {
        if (page.usedVertices != 0) {
            return;
        }
        if (!page.frameEntries.isEmpty()) {
            return;
        }
        Region region = page.region;
        if (!region.pages.remove(page)) {
            return;
        }
        if (page.vao != 0) {
            GlStateManager._glDeleteVertexArrays(page.vao);
        }
        if (page.vbo != 0) {
            GlStateManager._glDeleteBuffers(page.vbo);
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
        matrixScratch.flip();
        GL20.glUniformMatrix4fv(location, false, matrixScratch);
    }

    private static void logFailure(String what, Throwable t) {
        long now = System.nanoTime() / 1_000_000L;
        if (now - lastErrorLogMs >= 10_000L) {
            lastErrorLogMs = now;
            LanRenderMod.LOGGER.warn("Local terrain optimiser failed during {}: {} (using stock draws)", what, t.toString());
        }
    }

    /** Avoids a List.toArray allocation per newly seen chunk. */
    private static final class ProtocolElements {
        private static final dev.lanrender.protocol.Protocol.Element[] EMPTY =
                new dev.lanrender.protocol.Protocol.Element[0];
        final dev.lanrender.protocol.Protocol.Element[] array;

        private ProtocolElements(dev.lanrender.protocol.Protocol.Element[] array) {
            this.array = array;
        }

        static ProtocolElements of(MeshSnapshot snapshot) {
            if (snapshot == null || snapshot.elements == null || snapshot.elements.isEmpty()) {
                return new ProtocolElements(EMPTY);
            }
            return new ProtocolElements(snapshot.elements.toArray(EMPTY));
        }
    }

    private record RegionKey(int layerId, int rx, int ry, int rz) {
    }

    private record Allocation(Page page, int startVertex) {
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
        final int sectionIndex;
        final int sectionX;
        final int sectionY;
        final int sectionZ;
        final RegionKey regionKey;
        final Page page;
        final int startVertex;
        final int quads;

        ChunkEntry(VertexBuffer buffer, int revision, int layerId, int sectionIndex,
                   int sectionX, int sectionY, int sectionZ, RegionKey regionKey,
                   Page page, int startVertex, int quads) {
            this.buffer = buffer;
            this.revision = revision;
            this.layerId = layerId;
            this.sectionIndex = sectionIndex;
            this.sectionX = sectionX;
            this.sectionY = sectionY;
            this.sectionZ = sectionZ;
            this.regionKey = regionKey;
            this.page = page;
            this.startVertex = startVertex;
            this.quads = quads;
        }
    }

    private static final class Page {
        final Region region;
        /** Sorted free ranges as {start, length}. */
        final ArrayList<int[]> freeRanges = new ArrayList<>();
        final ArrayList<ChunkEntry> frameEntries = new ArrayList<>();
        int vao;
        int vbo;
        int usedVertices;

        Page(Region region, int capacity) {
            this.region = region;
            this.freeRanges.add(new int[]{0, capacity});
        }

        int allocate(int count) {
            for (int i = 0; i < freeRanges.size(); i++) {
                int[] range = freeRanges.get(i);
                if (range[1] < count) {
                    continue;
                }
                int start = range[0];
                if (range[1] == count) {
                    freeRanges.remove(i);
                } else {
                    range[0] += count;
                    range[1] -= count;
                }
                usedVertices += count;
                return start;
            }
            return -1;
        }

        void release(int start, int count) {
            if (count <= 0) {
                return;
            }
            usedVertices -= count;
            int index = 0;
            while (index < freeRanges.size() && freeRanges.get(index)[0] < start) {
                index++;
            }
            if (index > 0) {
                int[] previous = freeRanges.get(index - 1);
                if (previous[0] + previous[1] == start) {
                    previous[1] += count;
                    if (index < freeRanges.size()) {
                        int[] next = freeRanges.get(index);
                        if (start + count == next[0]) {
                            previous[1] += next[1];
                            freeRanges.remove(index);
                        }
                    }
                    return;
                }
            }
            if (index < freeRanges.size()) {
                int[] next = freeRanges.get(index);
                if (start + count == next[0]) {
                    next[0] = start;
                    next[1] += count;
                    return;
                }
            }
            freeRanges.add(index, new int[]{start, count});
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
