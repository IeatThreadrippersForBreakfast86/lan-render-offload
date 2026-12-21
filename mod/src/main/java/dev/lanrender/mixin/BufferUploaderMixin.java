package dev.lanrender.mixin;

import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import dev.lanrender.client.RemoteRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces the stock draw submission for every BufferUploader batch. When the
 * receiver handles the batch, the receiver-computed vertices are drawn instead
 * and the original GPU upload/draw call is cancelled.
 */
@Mixin(BufferUploader.class)
public abstract class BufferUploaderMixin {
    @Inject(method = "drawWithShader", at = @At("HEAD"), cancellable = true)
    private static void lanrender$drawWithShader(MeshData meshData, CallbackInfo ci) {
        if (RemoteRenderer.handleImmediateDraw(meshData, true)) {
            if (meshData != null) {
                meshData.close();
            }
            ci.cancel();
        }
    }

    @Inject(method = "draw", at = @At("HEAD"), cancellable = true)
    private static void lanrender$draw(MeshData meshData, CallbackInfo ci) {
        if (RemoteRenderer.handleImmediateDraw(meshData, false)) {
            if (meshData != null) {
                meshData.close();
            }
            ci.cancel();
        }
    }
}
