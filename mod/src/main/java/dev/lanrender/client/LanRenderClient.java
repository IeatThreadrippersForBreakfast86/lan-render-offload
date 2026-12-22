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
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn.class, event -> {
            RemoteEngine.get().reconnectNow();
            LocalTerrainRenderer.requestReset();
        });
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, event -> {
            RemoteEngine.get().disconnect();
            LocalTerrainRenderer.requestReset();
        });
        LanRenderMod.LOGGER.info("LAN Render Offload ready: receiver={}:{} enabled={} failOpen={} compression={} responseCompression={} immediateMinVertices={} localOptimizations={} localTerrainBatching={}",
                config.receiverHost, config.receiverPort, config.enabled, config.failOpen, config.compression,
                config.responseCompression, config.immediateMinVertices, config.localOptimizations, config.localTerrainBatching);
    }
}
