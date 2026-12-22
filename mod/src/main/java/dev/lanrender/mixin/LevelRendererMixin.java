package dev.lanrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.client.LocalTerrainRenderer;
import dev.lanrender.client.RemoteRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks one chunk terrain layer, collects its chunk VertexBuffer draws, and
 * flushes them as a single receiver batch right before the stock shader loop
 * is torn down.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "renderSectionLayer", at = @At("HEAD"))
    private void lanrender$beforeSectionLayer(RenderType renderType, double x, double y, double z,
                                              Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        RemoteRenderer.pushRenderType(renderType);
        RemoteRenderer.beginChunkBatch(renderType);
        LocalTerrainRenderer.beginLayer(renderType, x, y, z);
    }

    /**
     * Skips the stock VAO bind for chunks that the receiver will draw, so the
     * weak sender GPU driver does not do one bind per chunk per layer.
     */
    @Redirect(method = "renderSectionLayer",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;bind()V"))
    private void lanrender$bindChunkBuffer(VertexBuffer buffer) {
        if (!RemoteRenderer.enqueueChunkDraw(buffer, RenderSystem.getShader())) {
            buffer.bind();
        }
    }

    @Inject(method = "renderSectionLayer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ShaderInstance;clear()V",
                    shift = At.Shift.BEFORE))
    private void lanrender$flushSectionLayer(RenderType renderType, double x, double y, double z,
                                             Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        RemoteRenderer.flushChunkBatch(modelView, projection);
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"))
    private void lanrender$afterSectionLayer(RenderType renderType, double x, double y, double z,
                                             Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        LocalTerrainRenderer.endLayer();
        RemoteRenderer.endChunkBatch();
        RemoteRenderer.popRenderType();
    }
}
