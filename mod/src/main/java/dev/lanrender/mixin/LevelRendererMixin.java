package dev.lanrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.client.LocalTerrainRenderer;
import dev.lanrender.client.PerformanceEngine;
import dev.lanrender.client.RemoteRenderer;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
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
 *
 * <p>Sodium and Embeddium overwrite {@code renderSectionLayer}. The injectors
 * use require = 0 so the game still starts when that method is replaced; the
 * engine guard in RemoteEngine turns these hooks off when an external terrain
 * renderer is present.</p>
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"), cancellable = true, require = 0)
    private void lanrender$beginFrame(DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera,
                                      GameRenderer gameRenderer, LightTexture lightTexture,
                                      Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        if (PerformanceEngine.shouldSkipRender()) {
            ci.cancel();
            return;
        }
        PerformanceEngine.beginFrame();
    }

    @Inject(method = "renderLevel", at = @At("RETURN"), require = 0)
    private void lanrender$endFrame(DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera,
                                    GameRenderer gameRenderer, LightTexture lightTexture,
                                    Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        PerformanceEngine.endFrame();
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"), require = 0)
    private void lanrender$beforeSectionLayer(RenderType renderType, double x, double y, double z,
                                              Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        RemoteRenderer.pushRenderType(renderType);
        RemoteRenderer.beginChunkBatch(renderType);
        if (PerformanceEngine.customTerrainActive()) {
            LocalTerrainRenderer.beginLayer(renderType, x, y, z);
        } else {
            LocalTerrainRenderer.endLayer();
        }
    }

    /**
     * Skips the stock VAO bind for chunks that the receiver will draw, so the
     * weak sender GPU driver does not do one bind per chunk per layer.
     */
    @Redirect(method = "renderSectionLayer",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;bind()V"), require = 0)
    private void lanrender$bindChunkBuffer(VertexBuffer buffer) {
        if (!RemoteRenderer.enqueueChunkDraw(buffer, RenderSystem.getShader())) {
            buffer.bind();
        }
    }

    @Inject(method = "renderSectionLayer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ShaderInstance;clear()V",
                    shift = At.Shift.BEFORE), require = 0)
    private void lanrender$flushSectionLayer(RenderType renderType, double x, double y, double z,
                                             Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        RemoteRenderer.flushChunkBatch(modelView, projection);
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"), require = 0)
    private void lanrender$afterSectionLayer(RenderType renderType, double x, double y, double z,
                                             Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        LocalTerrainRenderer.endLayer();
        RemoteRenderer.endChunkBatch();
        RemoteRenderer.popRenderType();
    }
}
