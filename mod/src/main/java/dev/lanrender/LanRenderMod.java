package dev.lanrender;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

@Mod(LanRenderMod.MODID)
public final class LanRenderMod {
    public static final String MODID = "lanrender";
    public static final Logger LOGGER = LogUtils.getLogger();

    public LanRenderMod() {
        LOGGER.info("LAN Render Offload loaded (NeoForge 1.21.1)");
    }
}
