package dev.lanrender.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.LanRenderMod;
import dev.lanrender.client.LocalTerrainMesh;
import dev.lanrender.client.MeshSnapshot;
import dev.lanrender.client.RemoteRenderer;
import dev.lanrender.client.TerrainEngine;
import dev.lanrender.client.arena.NextTerrainMesh;
import dev.lanrender.client.arena.NextTerrainRenderer;
import dev.lanrender.net.RemoteEngine;
import dev.lanrender.client.RemoteVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps a CPU copy of uploaded static meshes (chunk section buffers) with a
 * stable mesh id and upload revision. Draws made inside renderSectionLayer are
 * recorded by RemoteRenderer and batched per layer.
 */
@Mixin(VertexBuffer.class)
public abstract class VertexBufferMixin implements RemoteVertexBuffer {
    @Unique
    private MeshSnapshot lanrender$snapshot;
    @Unique
    private LocalTerrainMesh lanrender$localTerrainMesh;
    @Unique
    private NextTerrainMesh lanrender$nextTerrainMesh;
    @Unique
    private long lanrender$meshId;
    @Unique
    private volatile int lanrender$revision;
    @Unique
    private volatile long lanrender$uploadedEpoch = -1L;
    @Unique
    private volatile int lanrender$uploadedRevision = -1;

    @Inject(method = "upload", at = @At("HEAD"))
    private void lanrender$captureUpload(MeshData meshData, CallbackInfo ci) {
        RemoteEngine engine = RemoteEngine.get();
        boolean offload = engine.isEnabled();
        boolean local = !offload && engine.localTerrainEnabled();
        if (!offload && !local) {
            return;
        }
        // Chunk section meshes are uploaded outside any RenderType.draw()
        // call. Uploads made while a RenderType is active belong to immediate
        // BufferUploader draws and must not be cached as static meshes.
        if (RemoteRenderer.isBypassed() || (offload && RemoteRenderer.currentRenderType() != null)) {
            return;
        }
        // Drop the old local terrain slot before the mesh revision changes.
        TerrainEngine.requestInvalidate((VertexBuffer) (Object) this);
        try {
            if (local) {
                // Local mode keeps one compact mesh only: 16 bytes for the
                // arena engine or 20 bytes for the classic page engine.
                boolean arena = TerrainEngine.arenaSelected();
                LocalTerrainMesh compact = arena ? null : LocalTerrainMesh.capture(meshData);
                NextTerrainMesh next = arena ? NextTerrainMesh.capture(meshData) : null;
                this.lanrender$meshId = this.lanrender$meshId == 0L ? RemoteRenderer.nextMeshId() : this.lanrender$meshId;
                this.lanrender$revision++;
                this.lanrender$setSnapshot(null);
                this.lanrender$setLocalTerrainMesh(compact);
                this.lanrender$setNextTerrainMesh(next);
                this.lanrender$clearUploaded();
            } else {
                MeshSnapshot snapshot = meshData == null ? null : MeshSnapshot.from(meshData);
                if (snapshot != null && (snapshot.vertexCount <= 0 || snapshot.vertexStride <= 0
                        || snapshot.vertexData.length == 0 || snapshot.elements.isEmpty())) {
                    snapshot = null;
                }
                this.lanrender$meshId = this.lanrender$meshId == 0L ? RemoteRenderer.nextMeshId() : this.lanrender$meshId;
                this.lanrender$revision++;
                this.lanrender$setSnapshot(snapshot);
                this.lanrender$setLocalTerrainMesh(null);
                this.lanrender$setNextTerrainMesh(null);
                this.lanrender$clearUploaded();
            }
        } catch (Throwable t) {
            this.lanrender$revision++;
            this.lanrender$setSnapshot(null);
            this.lanrender$setLocalTerrainMesh(null);
            this.lanrender$setNextTerrainMesh(null);
            this.lanrender$clearUploaded();
            LanRenderMod.LOGGER.warn("Could not snapshot VertexBuffer upload: {}", t.toString());
        }
    }

    @Inject(method = "draw", at = @At("HEAD"), cancellable = true)
    private void lanrender$offloadDraw(CallbackInfo ci) {
        if (RemoteRenderer.consumeStaticDrawHandled((VertexBuffer) (Object) this)) {
            ci.cancel();
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void lanrender$clear(CallbackInfo ci) {
        TerrainEngine.requestInvalidate((VertexBuffer) (Object) this);
        this.lanrender$setSnapshot(null);
        this.lanrender$setLocalTerrainMesh(null);
        this.lanrender$setNextTerrainMesh(null);
        this.lanrender$clearUploaded();
    }

    @Override
    public MeshSnapshot lanrender$snapshot() {
        return this.lanrender$snapshot;
    }

    @Override
    public void lanrender$setSnapshot(MeshSnapshot snapshot) {
        this.lanrender$snapshot = snapshot;
    }

    @Override
    public LocalTerrainMesh lanrender$localTerrainMesh() {
        return this.lanrender$localTerrainMesh;
    }

    @Override
    public void lanrender$setLocalTerrainMesh(LocalTerrainMesh mesh) {
        this.lanrender$localTerrainMesh = mesh;
    }

    @Override
    public NextTerrainMesh lanrender$nextTerrainMesh() {
        return this.lanrender$nextTerrainMesh;
    }

    @Override
    public void lanrender$setNextTerrainMesh(NextTerrainMesh mesh) {
        this.lanrender$nextTerrainMesh = mesh;
    }

    @Override
    public long lanrender$meshId() {
        return this.lanrender$meshId;
    }

    @Override
    public int lanrender$revision() {
        return this.lanrender$revision;
    }

    @Override
    public long lanrender$uploadedEpoch() {
        return this.lanrender$uploadedEpoch;
    }

    @Override
    public int lanrender$uploadedRevision() {
        return this.lanrender$uploadedRevision;
    }

    @Override
    public void lanrender$markUploaded(long epoch, int revision) {
        this.lanrender$uploadedEpoch = epoch;
        this.lanrender$uploadedRevision = revision;
    }

    @Override
    public void lanrender$clearUploaded() {
        this.lanrender$uploadedEpoch = -1L;
        this.lanrender$uploadedRevision = -1;
    }
}
