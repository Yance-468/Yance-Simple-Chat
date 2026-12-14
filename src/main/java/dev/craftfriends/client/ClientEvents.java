package dev.craftfriends.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.social.SocialInteractionsScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/** Adds Friends and Forum buttons to the title screen, pause menu and vanilla Social Interactions screen. */
public final class ClientEvents {
    private ClientEvents() {
    }

    public static void onClientTick(ClientTickEvent.Post event) {
        while (ClientFriends.OPEN_FRIENDS.consumeClick()) {
            Minecraft minecraft = Minecraft.getInstance();
            Screen screen = minecraft.screen;
            if (screen == null || screen instanceof TitleScreen || screen instanceof PauseScreen
                    || screen instanceof SocialInteractionsScreen || screen instanceof ForumScreen) {
                ClientFriends.openFriends();
            }
        }
        ClientFriends.tick();
        if (Minecraft.getInstance().screen instanceof ForumScreen forum) {
            forum.tick();
        }
    }

    public static void onScreenInit(ScreenEvent.Init.Post event) {
        Screen screen = event.getScreen();
        if (screen instanceof TitleScreen) {
            // Like Minecraft 26.3: visible buttons directly on the title screen.
            event.addListener(Button.builder(Component.translatable("craftfriends.button.open"),
                    button -> ClientFriends.openFriends()).bounds(screen.width - 116, 8, 106, 20).build());
            event.addListener(Button.builder(Component.translatable("craftfriends.button.forum"),
                    button -> ClientFriends.openForum()).bounds(screen.width - 206, 8, 86, 20).build());
        } else if (screen instanceof PauseScreen || screen instanceof SocialInteractionsScreen) {
            event.addListener(Button.builder(Component.translatable("craftfriends.button.open"),
                    button -> ClientFriends.openFriends()).bounds(10, 10, 110, 20).build());
            event.addListener(Button.builder(Component.translatable("craftfriends.button.forum"),
                    button -> ClientFriends.openForum()).bounds(124, 10, 86, 20).build());
        }
    }
}
