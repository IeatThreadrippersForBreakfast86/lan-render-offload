package dev.lanrender.mixin;

import dev.lanrender.client.RemoteCompositeState;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Accessor for the package-private textureState field of CompositeState. */
@Mixin(RenderType.CompositeState.class)
public abstract class CompositeStateMixin implements RemoteCompositeState {
    @Shadow
    @Final
    RenderStateShard.EmptyTextureStateShard textureState;

    @Override
    public RenderStateShard.EmptyTextureStateShard lanrender$textureState() {
        return this.textureState;
    }
}
