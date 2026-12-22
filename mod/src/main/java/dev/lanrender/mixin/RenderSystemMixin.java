package dev.lanrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.lanrender.client.RemoteRenderer;
import dev.lanrender.net.RemoteEngine;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks the ResourceLocation last bound to texture unit 0. Direct draws such
 * as GuiGraphics.innerBlit set a texture without using a RenderType, and this
 * lets the offload hook preserve their texture.
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
    @Inject(method = "_setShaderTexture(ILnet/minecraft/resources/ResourceLocation;)V", at = @At("HEAD"))
    private static void lanrender$trackTextureLocation(int unit, ResourceLocation location, CallbackInfo ci) {
        if (unit == 0 && RemoteEngine.get().isEnabled()) {
            RemoteRenderer.trackTexture(location);
        }
    }

    @Inject(method = "_setShaderTexture(II)V", at = @At("HEAD"))
    private static void lanrender$clearTextureLocation(int unit, int textureId, CallbackInfo ci) {
        if (unit == 0 && RemoteEngine.get().isEnabled()) {
            RemoteRenderer.clearTrackedTexture();
        }
    }
}
