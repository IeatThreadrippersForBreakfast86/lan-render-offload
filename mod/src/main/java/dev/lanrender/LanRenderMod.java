package dev.lanrender;

import com.mojang.logging.LogUtils;
import dev.lanrender.chunky.ChunkyAutoPregen;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

@Mod(LanRenderMod.MODID)
public final class LanRenderMod {
    public static final String MODID = "lanrender";
    public static final Logger LOGGER = LogUtils.getLogger();

    public LanRenderMod() {
        LOGGER.info("LAN Render Offload loaded (NeoForge 1.21.1)");
        NeoForge.EVENT_BUS.addListener(ServerStartedEvent.class, ChunkyAutoPregen::onServerStarted);
        NeoForge.EVENT_BUS.addListener(ServerStoppedEvent.class, event -> ChunkyAutoPregen.onServerStopped());
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, ChunkyAutoPregen::onServerTick);
    }
}
