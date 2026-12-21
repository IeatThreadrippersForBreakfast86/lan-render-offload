package dev.lanrender.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import dev.lanrender.client.RemoteRenderer;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks which RenderType is currently drawing so the offload hook can find
 * the texture and layer name for vanilla and modded render types.
 */
@Mixin(RenderType.class)
public abstract class RenderTypeMixin {
    @Inject(method = "draw", at = @At("HEAD"))
    private void lanrender$beforeDraw(MeshData meshData, CallbackInfo ci) {
        RemoteRenderer.pushRenderType((RenderType) (Object) this);
    }

    @Inject(method = "draw", at = @At("RETURN"))
    private void lanrender$afterDraw(MeshData meshData, CallbackInfo ci) {
        RemoteRenderer.popRenderType();
    }
}
