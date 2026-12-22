package dev.lanrender.client;

import dev.lanrender.LanRenderConfig;
import dev.lanrender.LanRenderMod;
import dev.lanrender.net.RemoteEngine;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Client entry point. Loads the receiver settings and wires connection resets
 * to world join and leave events.
 */
@Mod(value = LanRenderMod.MODID, dist = Dist.CLIENT)
public final class LanRenderClient {
    public LanRenderClient(IEventBus modBus, ModContainer container) {
        LanRenderConfig config = LanRenderConfig.load(FMLPaths.CONFIGDIR.get());
        RemoteEngine.get().configure(config);
        PerformanceEngine.configure(config);
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn.class, event -> {
            RemoteEngine.get().reconnectNow();
            TerrainEngine.requestReset();
            PerformanceEngine.requestResetAbTiming();
        });
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, event -> {
            RemoteEngine.get().disconnect();
            TerrainEngine.requestReset();
        });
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
    }
}
