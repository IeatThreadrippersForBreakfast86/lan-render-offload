package dev.lanrender.mixin;

import dev.lanrender.client.RemoteTextureState;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Optional;

/** Accessor for the private texture field of TextureStateShard. */
@Mixin(RenderStateShard.TextureStateShard.class)
public abstract class TextureStateShardMixin implements RemoteTextureState {
    @Shadow
    @Final
    private Optional<ResourceLocation> texture;

    @Override
    public Optional<ResourceLocation> lanrender$texture() {
        return this.texture == null ? Optional.empty() : this.texture;
    }
}
