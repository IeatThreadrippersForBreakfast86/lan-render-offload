package dev.lanrender.mixin;

import dev.lanrender.client.RemoteCompositeState;
import dev.lanrender.client.RemoteRenderTexture;
import dev.lanrender.client.RemoteTextureState;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import javax.annotation.Nullable;

/** Exposes the primary texture of a composite RenderType. */
@Mixin(targets = "net.minecraft.client.renderer.RenderType$CompositeRenderType")
public abstract class CompositeRenderTypeMixin implements RemoteRenderTexture {
    @Shadow
    @Final
    private RenderType.CompositeState state;

    @Override
    @Nullable
    public ResourceLocation lanrender$texture() {
        if (this.state == null) {
            return null;
        }
        RenderStateShard.EmptyTextureStateShard textureState =
                ((RemoteCompositeState) (Object) this.state).lanrender$textureState();
        if (textureState instanceof RenderStateShard.TextureStateShard textured) {
            return ((RemoteTextureState) (Object) textured).lanrender$texture().orElse(null);
        }
        return null;
    }
}
