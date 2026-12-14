package dev.craftfriends;

import com.mojang.logging.LogUtils;
import dev.craftfriends.client.ClientSetupEvents;
import dev.craftfriends.config.HubConfig;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

/**
 * CraftFriends — a client-side friends overlay backed by the CraftFriends Hub.
 * Minecraft 1.21.1 / NeoForge 21.1.x.
 */
@Mod(CraftFriends.MODID)
public final class CraftFriends {
    public static final String MODID = "craftfriends";
    public static final String VERSION = "1.0.0";
    public static final Logger LOGGER = LogUtils.getLogger();

    public CraftFriends(IEventBus modEventBus, ModContainer modContainer) {
        HubConfig.load();
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ClientSetupEvents.initialize(modEventBus);
        }
        LOGGER.info("Yance Simple Chat {} loaded (friend hub: {})", VERSION, HubConfig.get().hubUrl);
    }
}
