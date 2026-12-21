package dev.lanrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.LanRenderMod;
import dev.lanrender.client.MeshSnapshot;
import dev.lanrender.client.RemoteRenderer;
import dev.lanrender.client.RemoteVertexBuffer;
import dev.lanrender.protocol.Protocol;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps a CPU copy of uploaded static meshes (chunk section buffers) and
 * reroutes their draws through the LAN receiver.
 */
@Mixin(VertexBuffer.class)
public abstract class VertexBufferMixin implements RemoteVertexBuffer {
    @Unique
    private MeshSnapshot lanrender$snapshot;
    @Unique
    private volatile RemoteRenderer.StaticCacheKey lanrender$cachedKey;
    @Unique
    private volatile Protocol.DrawResult lanrender$cachedResult;

    @Inject(method = "upload", at = @At("HEAD"))
    private void lanrender$captureUpload(MeshData meshData, CallbackInfo ci) {
        // Chunk section meshes are uploaded outside any RenderType.draw()
        // call. Uploads made while a RenderType is active belong to immediate
        // BufferUploader draws and must not be cached as static meshes.
        if (RemoteRenderer.isBypassed() || RemoteRenderer.currentRenderType() != null) {
            return;
        }
        try {
            this.lanrender$setSnapshot(meshData == null ? null : MeshSnapshot.from(meshData));
        } catch (Throwable t) {
            this.lanrender$setSnapshot(null);
            LanRenderMod.LOGGER.warn("Could not snapshot VertexBuffer upload: {}", t.toString());
        }
    }

    @Inject(method = "draw", at = @At("HEAD"), cancellable = true)
    private void lanrender$offloadDraw(CallbackInfo ci) {
        if (RemoteRenderer.handleStaticDraw((VertexBuffer) (Object) this, RenderSystem.getShader())) {
            ci.cancel();
        }
    }

    @Inject(method = "drawWithShader", at = @At("HEAD"), cancellable = true)
    private void lanrender$offloadDrawWithShader(Matrix4f modelView, Matrix4f projection, ShaderInstance shader, CallbackInfo ci) {
        if (RemoteRenderer.currentRenderType() != null
                && RemoteRenderer.handleStaticDrawWithShader((VertexBuffer) (Object) this, modelView, projection, shader)) {
            ci.cancel();
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void lanrender$clear(CallbackInfo ci) {
        this.lanrender$setSnapshot(null);
    }

    @Override
    public MeshSnapshot lanrender$snapshot() {
        return this.lanrender$snapshot;
    }

    @Override
    public void lanrender$setSnapshot(MeshSnapshot snapshot) {
        this.lanrender$snapshot = snapshot;
        this.lanrender$cachedKey = null;
        this.lanrender$cachedResult = null;
    }

    @Override
    public RemoteRenderer.StaticCacheKey lanrender$cachedKey() {
        return this.lanrender$cachedKey;
    }

    @Override
    public Protocol.DrawResult lanrender$cachedResult() {
        return this.lanrender$cachedResult;
    }

    @Override
    public void lanrender$cache(RemoteRenderer.StaticCacheKey key, Protocol.DrawResult result) {
        this.lanrender$cachedKey = key;
        this.lanrender$cachedResult = result;
    }
}
