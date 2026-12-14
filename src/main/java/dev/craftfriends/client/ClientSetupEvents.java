package dev.craftfriends.client;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Client-only setup, invoked from the mod constructor only when Dist is CLIENT. */
public final class ClientSetupEvents {
    private ClientSetupEvents() {
    }

    public static void initialize(IEventBus modEventBus) {
        modEventBus.addListener(ClientSetupEvents::onRegisterKeyMappings);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onClientTick);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onScreenInit);
    }

    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(ClientFriends.OPEN_FRIENDS);
    }
}
