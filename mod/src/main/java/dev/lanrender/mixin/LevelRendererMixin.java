package dev.lanrender.mixin;

import dev.lanrender.client.RemoteRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks the chunk terrain layer currently being drawn. Static VertexBuffers
 * seen inside this window are chunk sections and are offloaded by
 * VertexBufferMixin.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "renderSectionLayer", at = @At("HEAD"))
    private void lanrender$beforeSectionLayer(RenderType renderType, double x, double y, double z,
                                              Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        RemoteRenderer.pushRenderType(renderType);
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"))
    private void lanrender$afterSectionLayer(RenderType renderType, double x, double y, double z,
                                             Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        RemoteRenderer.popRenderType();
    }
}
