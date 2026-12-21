package dev.lanrender.client;

import net.minecraft.client.renderer.RenderStateShard;

/** Implemented by RenderType.CompositeState through a mixin. */
public interface RemoteCompositeState {
    RenderStateShard.EmptyTextureStateShard lanrender$textureState();
}
