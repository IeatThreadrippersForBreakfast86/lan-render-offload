package dev.lanrender.client;

import dev.lanrender.LanRenderConfig;
import dev.lanrender.LanRenderMod;
import dev.lanrender.chunky.ChunkyAutoPregen;
import dev.lanrender.net.RemoteEngine;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

import java.util.function.Supplier;

/**
 * Client entry point. Loads the receiver settings, registers the config screen
 * for the Mods menu, and wires connection resets to world join and leave events.
 */
@Mod(value = LanRenderMod.MODID, dist = Dist.CLIENT)
public final class LanRenderClient {
    public LanRenderClient(IEventBus modBus, ModContainer container) {
        Supplier<IConfigScreenFactory> configScreen = () -> (modContainer, modListScreen) ->
                new LanRenderConfigScreen(modListScreen, Minecraft.getInstance().options);
        container.registerExtensionPoint(IConfigScreenFactory.class, configScreen);
        reloadConfig(false);
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn.class, event -> {
            RemoteEngine.get().reconnectNow();
            TerrainEngine.requestReset();
            PerformanceEngine.requestResetAbTiming();
            if (ChunkyAutoPregen.isPreparing()) {
                Minecraft.getInstance().setScreen(new ChunkyCoverScreen());
            }
        });
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, event -> {
            RemoteEngine.get().disconnect();
            TerrainEngine.requestReset();
            ChunkyAutoPregen.onClientLeave();
        });
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> {
            if (ChunkyAutoPregen.isPreparing()) {
                Minecraft minecraft = Minecraft.getInstance();
                if (minecraft.player != null && !(minecraft.screen instanceof ChunkyCoverScreen)) {
                    minecraft.setScreen(new ChunkyCoverScreen());
                }
            }
        });
    }

    /**
     * Loads config/lanrender.json, applies it to the running engines, and logs
     * the active values. Called at startup and after the config screen saves.
     */
    public static LanRenderConfig reloadConfig() {
        return reloadConfig(true);
    }

    private static LanRenderConfig reloadConfig(boolean resetTerrain) {
        LanRenderConfig config = LanRenderConfig.load(FMLPaths.CONFIGDIR.get());
        RemoteEngine.get().configure(config);
        PerformanceEngine.configure(config);
        if (resetTerrain) {
            TerrainEngine.requestReset();
        }
        boolean externalTerrainRenderer = RemoteEngine.get().externalTerrainRenderer();
        LanRenderMod.LOGGER.info("LAN Render Offload ready: receiver={}:{} enabled={} failOpen={} compression={} responseCompression={} immediateMinVertices={} localOptimizations={} localTerrainBatching={} terrainEngine={} backgroundThrottle={} adaptiveUploadBudget={} uploadBudgetKiB={} abTiming={} externalTerrainRenderer={}",
                config.receiverHost, config.receiverPort, config.enabled, config.failOpen, config.compression,
                config.responseCompression, config.immediateMinVertices, config.localOptimizations,
                config.localTerrainBatching, config.terrainEngine, config.backgroundThrottle, config.adaptiveUploadBudget,
                config.uploadBudgetKiB, config.abTiming, externalTerrainRenderer);
        LanRenderMod.LOGGER.info("LanRender custom engine ready: terrainEngine={}, adaptive upload pacing, background throttle", config.terrainEngine);
        if (externalTerrainRenderer) {
            LanRenderMod.LOGGER.info("Sodium/Embeddium detected: the external renderer draws terrain; LanRender offload and local terrain hooks are off.");
        }
        return config;
    }
}
