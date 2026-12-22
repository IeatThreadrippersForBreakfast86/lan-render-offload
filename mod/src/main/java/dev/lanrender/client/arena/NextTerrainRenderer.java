package dev.lanrender.client.arena;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.LanRenderMod;
import dev.lanrender.client.PerformanceEngine;
import dev.lanrender.client.RemoteRenderer;
import dev.lanrender.client.RemoteVertexBuffer;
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
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;

/**
 * Original arena terrain engine built for the local A8 path.
 *
 * <p>Each 8 x 4 x 8 section region owns one growable vertex buffer and one
 * vertex array object per terrain layer. Chunk meshes use a 16-byte vertex
 * (four words) and are packed straight from the vanilla upload buffer. One
 * shared quad index buffer serves every region, so a visible region draws all
 * of its chunks with one {@code glMultiDrawElementsBaseVertex} call.</p>
 *
 * <p>Unlike a fixed-page design, an arena grows by doubling its GPU buffer and
 * copying the old contents on the GPU. This keeps one draw per region even
 * when a dense region fills more than one small page. Visible chunks are
 * grouped per region through an intrusive linked list; no per-page set or
 * entry list is allocated in the frame path.</p>
 */
public final class NextTerrainRenderer {
    private static final int INITIAL_REGION_VERTICES = 16384;
    // 1,048,576 vertices = 16 MiB at 16 bytes each, a safety cap on the A8.
    private static final int MAX_REGION_VERTICES = 1_048_576;
    private static final int MAX_DRAWS_PER_REGION = 512;
    private static final int VERTEX_BYTES = ArenaVertexCodec.VERTEX_BYTES;
    private static final int MIN_UPLOAD_SCRATCH = 256 * 1024;

    private static final IdentityHashMap<VertexBuffer, Entry> ENTRIES = new IdentityHashMap<>();
    private static final HashMap<RegionKey, Region> REGIONS = new HashMap<>();
    private static Entry[] queue = new Entry[1024];
    private static int queueSize;
    private static Region[] touched = new Region[128];
    private static int touchedCount;

    private static boolean layerActive;
    private static int layerId = -1;
    private static int layerToken;
    private static double camX;
    private static double camY;
    private static double camZ;

    private static boolean disabled;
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

    private NextTerrainRenderer() {
    }

    private static int layerId(@Nullable RenderType renderType) {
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

    /** True when a shader setup failure turned the arena engine off for this session. */
    public static boolean isDisabled() {
        return disabled;
    }

    public static void beginLayer(@Nullable RenderType renderType, double x, double y, double z) {
        queueSize = 0;
        touchedCount = 0;
        if (disabled || !RemoteEngine.get().localTerrainEnabled()) {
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

    public static boolean isCurrentLayerActive() {
        return layerActive;
    }

    /** Releases all arena buffers when leaving or joining a world. */
    public static void requestReset() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(NextTerrainRenderer::reset);
        } else {
            reset();
        }
    }

    private static void reset() {
        try {
            for (Region region : REGIONS.values()) {
                if (region.vao != 0) {
                    GlStateManager._glDeleteVertexArrays(region.vao);
                    region.vao = 0;
                }
                if (region.vbo != 0) {
                    GlStateManager._glDeleteBuffers(region.vbo);
                    region.vbo = 0;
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
            logFailure("arena terrain reset", t);
        } finally {
            ENTRIES.clear();
            REGIONS.clear();
            clearLayerLists();
            clearQueue();
            layerActive = false;
            layerId = -1;
        }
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
            Entry entry = ENTRIES.get(buffer);
            if (entry != null && entry.revision == expectedRevision) {
                ENTRIES.remove(buffer);
                entry.removed = true;
                Region region = entry.region;
                region.allocator.release(entry.startVertex, entry.quads * 4);
                cleanupEmptyRegion(region);
            }
        } catch (Throwable t) {
            logFailure("arena terrain release", t);
        }
    }

    /**
     * Tries to queue one static chunk mesh for the arena engine. Returns false
     * to keep the stock VertexBuffer bind and draw for this chunk.
     */
    public static boolean enqueue(VertexBuffer buffer, float ox, float oy, float oz) {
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

            Entry existing = ENTRIES.get(buffer);
            if (existing != null && existing.revision == revision && existing.layerId == layerId
                    && existing.sectionX == sectionX && existing.sectionY == sectionY
                    && existing.sectionZ == sectionZ) {
                queueEntry(existing);
                return true;
            }
            if (existing != null) {
                removeEntry(buffer, existing);
            }

            NextTerrainMesh mesh = remote.lanrender$nextTerrainMesh();
            if (mesh == null) {
                return false;
            }
            if (!PerformanceEngine.tryReserveUpload(mesh.data.length)) {
                return false;
            }
            int vertexCount = mesh.vertexCount;
            int rx = ArenaRegionMath.regionCoord(sectionX, ArenaRegionMath.SECTIONS_X);
            int ry = ArenaRegionMath.regionCoord(sectionY, ArenaRegionMath.SECTIONS_Y);
            int rz = ArenaRegionMath.regionCoord(sectionZ, ArenaRegionMath.SECTIONS_Z);
            RegionKey key = new RegionKey(layerId, rx, ry, rz);
            int sectionIndex = ArenaRegionMath.sectionIndex(sectionX, sectionY, sectionZ);

            Region region = REGIONS.get(key);
            if (region == null) {
                if (vertexCount > MAX_REGION_VERTICES) {
                    return false;
                }
                int capacity = Math.max(INITIAL_REGION_VERTICES, vertexCount);
                Region created = new Region(key, capacity);
                createStorage(created, capacity);
                REGIONS.put(key, created);
                region = created;
            }
            int startVertex = allocate(region, vertexCount);
            if (startVertex < 0) {
                cleanupEmptyRegion(region);
                return false;
            }
            try {
                uploadRegionData(region, mesh.data, startVertex, sectionIndex);
            } catch (Throwable t) {
                region.allocator.release(startVertex, vertexCount);
                cleanupEmptyRegion(region);
                throw t;
            }

            Entry entry = new Entry(buffer, revision, layerId, sectionX, sectionY, sectionZ,
                    region, startVertex, vertexCount / 4);
            ENTRIES.put(buffer, entry);
            remote.lanrender$setNextTerrainMesh(null);
            queueEntry(entry);
            return true;
        } catch (Throwable t) {
            logFailure("arena terrain enqueue", t);
            return false;
        }
    }

    private static void queueEntry(Entry entry) {
        if (entry.queuedToken == layerToken) {
            return;
        }
        entry.queuedToken = layerToken;
        entry.drawn = false;
        if (queueSize == queue.length) {
            queue = Arrays.copyOf(queue, queue.length * 2);
        }
        queue[queueSize++] = entry;

        Region region = entry.region;
        if (region.frameToken != layerToken) {
            region.frameToken = layerToken;
            region.frameHead = null;
            region.frameTail = null;
            if (touchedCount == touched.length) {
                touched = Arrays.copyOf(touched, touched.length * 2);
            }
            touched[touchedCount++] = region;
        }
        entry.nextInFrame = null;
        if (region.frameTail == null) {
            region.frameHead = entry;
        } else {
            region.frameTail.nextInFrame = entry;
        }
        region.frameTail = entry;
    }

    private static int allocate(Region region, int vertexCount) {
        ArenaAllocator allocator = region.allocator;
        int start = allocator.allocate(vertexCount);
        if (start >= 0) {
            return start;
        }
        int oldCapacity = allocator.capacity();
        long needed = (long) oldCapacity + vertexCount;
        if (needed > MAX_REGION_VERTICES) {
            return -1;
        }
        long doubled = (long) oldCapacity * 2L;
        int newCapacity = (int) Math.min(MAX_REGION_VERTICES, Math.max(needed, doubled));
        try {
            growStorage(region, oldCapacity, newCapacity);
        } catch (Throwable t) {
            logFailure("arena territory buffer grow", t);
            return -1;
        }
        allocator.growTo(newCapacity);
        return allocator.allocate(vertexCount);
    }

    private static void createStorage(Region region, int capacity) {
        int savedVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int savedArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        boolean ok = false;
        try {
            region.vao = GlStateManager._glGenVertexArrays();
            region.vbo = GlStateManager._glGenBuffers();
            if (region.vao == 0 || region.vbo == 0) {
                throw new IllegalStateException("could not create arena buffers");
            }
            GlStateManager._glBindVertexArray(region.vao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, region.vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) capacity * VERTEX_BYTES, GL15.GL_DYNAMIC_DRAW);
            bindSharedQuadEbo();
            setupVertexAttributes();
            ok = true;
        } finally {
            GlStateManager._glBindVertexArray(savedVao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, savedArrayBuffer);
            if (!ok) {
                if (region.vao != 0) {
                    GlStateManager._glDeleteVertexArrays(region.vao);
                    region.vao = 0;
                }
                if (region.vbo != 0) {
                    GlStateManager._glDeleteBuffers(region.vbo);
                    region.vbo = 0;
                }
            }
        }
    }

    private static void growStorage(Region region, int oldCapacity, int newCapacity) {
        int savedVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int savedArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        // The copy-buffer binding query tokens share their values with the
        // bind targets in OpenGL 3.1.
        int savedCopyRead = GL11.glGetInteger(GL31.GL_COPY_READ_BUFFER);
        int savedCopyWrite = GL11.glGetInteger(GL31.GL_COPY_WRITE_BUFFER);
        int newVbo = 0;
        boolean committed = false;
        try {
            newVbo = GlStateManager._glGenBuffers();
            if (newVbo == 0) {
                throw new IllegalStateException("could not create larger arena buffer");
            }
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, newVbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) newCapacity * VERTEX_BYTES, GL15.GL_DYNAMIC_DRAW);
            // Drain old errors so the check below belongs to the copy call.
            while (GL11.glGetError() != GL11.GL_NO_ERROR) {
                // clear stale error flag
            }
            GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, region.vbo);
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, newVbo);
            GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER,
                    0L, 0L, (long) oldCapacity * VERTEX_BYTES);
            int copyError = GL11.glGetError();
            if (copyError != GL11.GL_NO_ERROR) {
                throw new IllegalStateException("arena buffer copy failed: 0x" + Integer.toHexString(copyError));
            }
            GlStateManager._glBindVertexArray(region.vao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, newVbo);
            setupVertexAttributes();
            committed = true;
        } finally {
            GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, savedCopyRead);
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, savedCopyWrite);
            GlStateManager._glBindVertexArray(savedVao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, savedArrayBuffer);
            if (!committed && newVbo != 0) {
                GlStateManager._glDeleteBuffers(newVbo);
            }
        }
        if (committed) {
            int oldVbo = region.vbo;
            region.vbo = newVbo;
            GlStateManager._glDeleteBuffers(oldVbo);
        }
    }

    private static void bindSharedQuadEbo() {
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
    }

    private static void setupVertexAttributes() {
        GL30.glVertexAttribIPointer(0, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 0L);
        GL30.glVertexAttribIPointer(1, 1, GL11.GL_UNSIGNED_INT, VERTEX_BYTES, 4L);
        GL30.glVertexAttribIPointer(2, 4, GL11.GL_UNSIGNED_BYTE, VERTEX_BYTES, 8L);
        GL30.glVertexAttribIPointer(3, 2, GL11.GL_UNSIGNED_SHORT, VERTEX_BYTES, 12L);
        for (int i = 0; i < 4; i++) {
            GL20.glEnableVertexAttribArray(i);
        }
    }

    private static ShortBuffer buildQuadIndices() {
        ShortBuffer indices = BufferUtils.createShortBuffer(ArenaVertexCodec.MAX_QUADS * 6);
        for (int quad = 0; quad < ArenaVertexCodec.MAX_QUADS; quad++) {
            int base = quad * 4;
            // Same triangle order and winding as the vanilla shared quad index
            // buffer in Minecraft 1.21.1.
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

    private static void uploadRegionData(Region region, byte[] compact, int startVertex, int sectionIndex) {
        byte sectionByte = (byte) sectionIndex;
        for (int offset = ArenaVertexCodec.SECTION_BYTE_OFFSET; offset < compact.length; offset += VERTEX_BYTES) {
            compact[offset] = sectionByte;
        }
        if (uploadScratch == null || uploadScratch.capacity() < compact.length) {
            uploadScratch = BufferUtils.createByteBuffer(Math.max(MIN_UPLOAD_SCRATCH, compact.length));
        }
        uploadScratch.clear();
        uploadScratch.put(compact);
        uploadScratch.flip();

        int savedArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        try {
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, region.vbo);
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) startVertex * VERTEX_BYTES, uploadScratch);
        } finally {
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, savedArrayBuffer);
        }
    }

    private static void removeEntry(VertexBuffer buffer, Entry entry) {
        ENTRIES.remove(buffer);
        entry.removed = true;
        Region region = entry.region;
        region.allocator.release(entry.startVertex, entry.quads * 4);
        cleanupEmptyRegion(region);
    }

    private static void cleanupEmptyRegion(Region region) {
        if (region.allocator.used() != 0) {
            return;
        }
        // A queued entry can still be linked in the current layer. The flush
        // path skips removed entries and deletes the arena in its finally block.
        if (region.frameToken == layerToken && region.frameHead != null) {
            return;
        }
        removeRegion(region);
    }

    private static void removeRegion(Region region) {
        if (!REGIONS.remove(region.key, region)) {
            return;
        }
        if (region.vao != 0) {
            GlStateManager._glDeleteVertexArrays(region.vao);
            region.vao = 0;
        }
        if (region.vbo != 0) {
            GlStateManager._glDeleteBuffers(region.vbo);
            region.vbo = 0;
        }
        region.frameHead = null;
        region.frameTail = null;
    }

    public static void flush(Matrix4f modelView, Matrix4f projection) {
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
                    Region region = touched[i];
                    if (region == null || region.frameToken != layerToken || region.frameHead == null) {
                        continue;
                    }
                    countsScratch.clear();
                    basesScratch.clear();
                    int drawCount = 0;
                    for (Entry entry = region.frameHead; entry != null; entry = entry.nextInFrame) {
                        if (entry.removed) {
                            continue;
                        }
                        if (drawCount >= MAX_DRAWS_PER_REGION) {
                            throw new IllegalStateException("too many terrain draws per region: " + drawCount);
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
                            (float) (region.originX - camX),
                            (float) (region.originY - camY),
                            (float) (region.originZ - camZ));
                    GlStateManager._glBindVertexArray(region.vao);
                    GL32.glMultiDrawElementsBaseVertex(GL11.GL_TRIANGLES, countsScratch,
                            GL11.GL_UNSIGNED_SHORT, pointersScratch, basesScratch);
                    for (Entry drawn = region.frameHead; drawn != null; drawn = drawn.nextInFrame) {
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
            logFailure("arena terrain draw", t);
            replayStockAll();
        } finally {
            clearLayerLists();
            clearQueue();
        }
    }

    private static void clearLayerLists() {
        for (int i = 0; i < touchedCount; i++) {
            Region region = touched[i];
            if (region == null) {
                continue;
            }
            if (region.frameToken == layerToken) {
                region.frameToken = 0;
                region.frameHead = null;
                region.frameTail = null;
                if (region.allocator.used() == 0) {
                    removeRegion(region);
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
                Entry entry = queue[i];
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
            logFailure("arena terrain stock replay", t);
        } finally {
            RemoteRenderer.setBypassed(previousBypass);
        }
    }

    private static boolean ensureProgram() {
        if (program != 0) {
            return true;
        }
        if (programFailed) {
            disabled = true;
            return false;
        }
        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        try {
            int vertex = compileShader(GL20.GL_VERTEX_SHADER, VERTEX_SHADER);
            int fragment = compileShader(GL20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
            int linked = GL20.glCreateProgram();
            GL20.glAttachShader(linked, vertex);
            GL20.glAttachShader(linked, fragment);
            GL20.glBindAttribLocation(linked, 0, "aPosPacked");
            GL20.glBindAttribLocation(linked, 1, "aMeta");
            GL20.glBindAttribLocation(linked, 2, "aColor");
            GL20.glBindAttribLocation(linked, 3, "aUV");
            GL20.glLinkProgram(linked);
            GL20.glDeleteShader(vertex);
            GL20.glDeleteShader(fragment);
            if (GL20.glGetProgrami(linked, GL20.GL_LINK_STATUS) == 0) {
                String log = GL20.glGetProgramInfoLog(linked, 8192);
                GL20.glDeleteProgram(linked);
                throw new IllegalStateException("arena terrain shader link failed: " + log);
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
            LanRenderMod.LOGGER.info("Arena terrain engine active: 16-byte vertices, growable region arenas, one multi-draw per region");
            return true;
        } catch (Throwable t) {
            programFailed = true;
            disabled = true;
            logFailure("arena terrain shader setup", t);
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
            throw new IllegalStateException("arena terrain shader compile failed: " + log);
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
        countsScratch = BufferUtils.createIntBuffer(MAX_DRAWS_PER_REGION);
        basesScratch = BufferUtils.createIntBuffer(MAX_DRAWS_PER_REGION);
        pointersScratch = BufferUtils.createPointerBuffer(MAX_DRAWS_PER_REGION);
        for (int i = 0; i < MAX_DRAWS_PER_REGION; i++) {
            pointersScratch.put(0L);
        }
        pointersScratch.flip();
    }

    private static void logFailure(String what, Throwable t) {
        long now = System.nanoTime() / 1_000_000L;
        if (now - lastErrorLogMs >= 10_000L) {
            lastErrorLogMs = now;
            LanRenderMod.LOGGER.warn("Arena terrain engine failed during {}: {} (using stock draws)", what, t.toString());
        }
    }

    private record RegionKey(int layerId, int rx, int ry, int rz) {
    }

    private static final class Region {
        final RegionKey key;
        final int originX;
        final int originY;
        final int originZ;
        final ArenaAllocator allocator;
        int vao;
        int vbo;
        int frameToken;
        Entry frameHead;
        Entry frameTail;

        Region(RegionKey key, int capacity) {
            this.key = key;
            this.originX = ArenaRegionMath.regionOriginX(key.rx());
            this.originY = ArenaRegionMath.regionOriginY(key.ry());
            this.originZ = ArenaRegionMath.regionOriginZ(key.rz());
            this.allocator = new ArenaAllocator(capacity);
        }
    }

    private static final class Entry {
        final VertexBuffer buffer;
        final int revision;
        final int layerId;
        final int sectionX;
        final int sectionY;
        final int sectionZ;
        final Region region;
        final int startVertex;
        final int quads;
        Entry nextInFrame;
        int queuedToken;
        boolean removed;
        boolean drawn;

        Entry(VertexBuffer buffer, int revision, int layerId,
              int sectionX, int sectionY, int sectionZ, Region region,
              int startVertex, int quads) {
            this.buffer = buffer;
            this.revision = revision;
            this.layerId = layerId;
            this.sectionX = sectionX;
            this.sectionY = sectionY;
            this.sectionZ = sectionZ;
            this.region = region;
            this.startVertex = startVertex;
            this.quads = quads;
        }
    }

    private static final String VERTEX_SHADER = """
            #version 150
            in uint aPosPacked;
            in uint aMeta;
            in uvec4 aColor;
            in uvec2 aUV;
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
                uint x = aPosPacked & 4095u;
                uint y = (aPosPacked >> 12) & 4095u;
                uint z = ((aPosPacked >> 24) & 255u) | ((aMeta & 15u) << 8);
                vec3 localPos = vec3(float(x), float(y), float(z)) / 128.0 - 8.0;
                uint section = (aMeta >> 24) & 255u;
                float sx = float(section & 7u);
                float sz = float((section >> 3) & 7u);
                float sy = float((section >> 6) & 3u);
                vec3 pos = RegionOrigin + vec3(sx, sy, sz) * 16.0 + localPos;
                gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
                vertexDistance = fog_distance(pos, FogShape);
                vec2 lightUv = vec2(float((aMeta >> 4) & 255u), float((aMeta >> 12) & 255u));
                vec4 colorBytes = vec4(float(aColor.x), float(aColor.y), float(aColor.z), float(aColor.w));
                vertexColor = (colorBytes / 255.0) * sample_lightmap(lightUv);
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
