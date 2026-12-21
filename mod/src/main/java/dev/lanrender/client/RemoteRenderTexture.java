package dev.lanrender.client;

import net.minecraft.resources.ResourceLocation;

/** Implemented by RenderType.CompositeRenderType through a mixin. */
public interface RemoteRenderTexture {
    ResourceLocation lanrender$texture();
}
