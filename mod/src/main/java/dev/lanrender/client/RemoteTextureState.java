package dev.lanrender.client;

import net.minecraft.resources.ResourceLocation;

import java.util.Optional;

/** Implemented by RenderStateShard.TextureStateShard through a mixin. */
public interface RemoteTextureState {
    Optional<ResourceLocation> lanrender$texture();
}
