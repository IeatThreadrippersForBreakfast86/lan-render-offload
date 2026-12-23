package dev.lanrender.mixin;

import dev.lanrender.chunky.ChunkyAutoPregen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Function;

/**
 * Records the folder name when Minecraft creates a fresh world. The integrated
 * server start checks this name so only new worlds run automatic Chunky
 * pre-generation. Existing worlds open normally.
 */
@Mixin(WorldOpenFlows.class)
public abstract class WorldOpenFlowsMixin {
    @Inject(method = "createFreshLevel", at = @At("HEAD"))
    private void lanrender$markNewWorld(String levelName, LevelSettings levelSettings, WorldOptions worldOptions,
                                        Function<RegistryAccess, WorldDimensions> dimensionGetter, Screen lastScreen,
                                        CallbackInfo ci) {
        ChunkyAutoPregen.markNewWorld(levelName);
    }
}
