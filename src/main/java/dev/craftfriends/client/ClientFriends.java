package dev.craftfriends.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.craftfriends.config.HubConfig;
import dev.craftfriends.crypto.E2ee;
import dev.craftfriends.hub.HubClient;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.HashSet;
import java.util.Set;

/** Client-side state: hub heartbeat, overlay/forum entry points, auth gating, and toasts. */
public final class ClientFriends {
    public static final KeyMapping OPEN_FRIENDS = new KeyMapping(
            "key.craftfriends.open", InputConstants.Type.KEYSYM, InputConstants.KEY_O, "key.categories.craftfriends");

    public enum OpenTarget { FRIENDS, FORUM }

    private static final Set<String> knownIncoming = new HashSet<>();
    private static final Set<String> knownOnline = new HashSet<>();
    private static boolean baselineReady;
    private static HubClient.Response latestData;
    private static HubClient.Response lastError;
    private static boolean syncInFlight;
    private static int ticksSinceSync = 1000;
    /** -1 until the first sync establishes the latest DM id; afterwards new friend DMs arrive via sync. */
    private static long dmCursor = -1L;
    /** Friend to open after a successful AuthScreen login, if the click came from a friend avatar. */
    private static String pendingPrivateFriend;

    private ClientFriends() {
    }

    public static void openFriends() {
        pendingPrivateFriend = null;
        openTarget(OpenTarget.FRIENDS);
    }

    public static void openForum() {
        pendingPrivateFriend = null;
        openTarget(OpenTarget.FORUM);
    }

    /** Called when the avatar in a friend row is clicked: open that friend's private chat directly. */
    public static void openPrivateChat(String friendName) {
        if (friendName == null || friendName.isBlank()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Screen parent = minecraft.screen;
        if (parent instanceof ForumScreen || parent instanceof AuthScreen) {
            return;
        }
        if (HubConfig.get().token == null || HubConfig.get().token.isEmpty()) {
            pendingPrivateFriend = friendName;
            minecraft.setScreen(new AuthScreen(parent, OpenTarget.FORUM));
            return;
        }
        pendingPrivateFriend = null;
        minecraft.setScreen(new ForumScreen(parent, friendName));
        requestSync();
    }

    private static void openTarget(OpenTarget target) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen parent = minecraft.screen;
        if ((target == OpenTarget.FRIENDS && parent instanceof FriendsScreen)
                || (target == OpenTarget.FORUM && parent instanceof ForumScreen)
                || parent instanceof AuthScreen) {
            return;
        }
        if (HubConfig.get().token == null || HubConfig.get().token.isEmpty()) {
            minecraft.setScreen(new AuthScreen(parent, target));
            return;
        }
        openTargetWithParent(parent, target);
    }

    /** Used by AuthScreen after a successful login/register. */
    public static void openTargetWithParent(Screen parent, OpenTarget target) {
        Minecraft minecraft = Minecraft.getInstance();
        String dmFriend = pendingPrivateFriend;
        pendingPrivateFriend = null;
        if (target == OpenTarget.FRIENDS) {
            minecraft.setScreen(new FriendsScreen(parent));
        } else {
            minecraft.setScreen(new ForumScreen(parent, dmFriend));
        }
        requestSync();
    }

    /** Called when a hub response says the session token is missing or expired. */
    public static void requireAuth(Screen parent, OpenTarget target) {
        HubConfig.get().token = "";
        HubConfig.get().save();
        latestData = null;
        baselineReady = false;
        knownIncoming.clear();
        knownOnline.clear();
        syncInFlight = false;
        ticksSinceSync = 1000;
        dmCursor = -1L;
        Minecraft.getInstance().setScreen(new AuthScreen(parent, target));
    }

    public static void onAuthenticated(Screen parent, OpenTarget target) {
        latestData = null;
        lastError = null;
        baselineReady = false;
        knownIncoming.clear();
        knownOnline.clear();
        syncInFlight = false;
        ticksSinceSync = 1000;
        dmCursor = -1L;
        openTargetWithParent(parent, target);
    }

    public static void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getUser() == null || HubConfig.get().token == null || HubConfig.get().token.isEmpty()) {
            return;
        }
        ticksSinceSync++;
        if (syncInFlight) {
            return;
        }
        // Like the vanilla 26.3 friends list, keep a quiet background presence heartbeat.
        boolean hubScreen = minecraft.screen instanceof FriendsScreen || minecraft.screen instanceof ForumScreen;
        int interval = hubScreen ? 60 : 100;
        if (ticksSinceSync >= interval) {
            requestSync();
        }
    }

    public static void requestSync() {
        if (syncInFlight || HubConfig.get().token == null || HubConfig.get().token.isEmpty()) {
            return;
        }
        syncInFlight = true;
        ticksSinceSync = 0;
        HubClient.sync(dmCursor, response -> {
            syncInFlight = false;
            handleResponse(response, true);
        });
    }

    public static void action(String op, String friend) {
        if (HubConfig.get().token == null || HubConfig.get().token.isEmpty()) {
            return;
        }
        HubClient.send(op, friend, response -> handleResponse(response, false));
    }

    private static void handleResponse(HubClient.Response response, boolean periodic) {
        ticksSinceSync = 0;
        if (response.needAuth) {
            HubConfig.get().token = "";
            HubConfig.get().save();
        }
        if (response.hasData) {
            latestData = response;
            lastError = null;
            Set<String> incomingNow = new HashSet<>(response.incoming);
            Set<String> onlineNow = new HashSet<>();
            for (HubClient.FriendEntry friend : response.friends) {
                if (friend.online) {
                    onlineNow.add(friend.name);
                }
            }
            if (baselineReady) {
                for (String name : incomingNow) {
                    if (!knownIncoming.contains(name)) {
                        toast("craftfriends.toast.request.title", "craftfriends.toast.request.text", name);
                    }
                }
                if (periodic) {
                    for (String name : onlineNow) {
                        if (!knownOnline.contains(name)) {
                            toast("craftfriends.toast.online.title", "craftfriends.toast.online.text", name);
                        }
                    }
                }
            }
            knownIncoming.clear();
            knownIncoming.addAll(incomingNow);
            knownOnline.clear();
            knownOnline.addAll(onlineNow);
            baselineReady = true;
            if (periodic) {
                processDmSync(response);
            }
        } else {
            lastError = response;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof FriendsScreen screen) {
            screen.applyResponse(response);
        } else if (minecraft.screen instanceof ForumScreen screen) {
            screen.applyResponse(response);
        }
    }

    /** Show friend DMs received since the previous sync in the vanilla chat HUD / chat history. */
    private static void processDmSync(HubClient.Response response) {
        if (dmCursor < 0) {
            // First sync after login: establish the baseline instead of replaying the whole history.
            dmCursor = Math.max(0L, response.dmLastId);
            return;
        }
        if (response.messages != null) {
            String me = myName();
            for (HubClient.ForumMessage message : response.messages) {
                if (message.id > dmCursor && !message.author.equals(me)) {
                    Minecraft minecraft = Minecraft.getInstance();
                    String shown = E2ee.decryptForDisplay(message.author, message.author, message.text);
                    Component line = Component.translatable("craftfriends.chat.dm", message.author, shown)
                            .withStyle(ChatFormatting.AQUA);
                    minecraft.gui.getChat().addMessage(line);
                }
            }
        }
        if (response.dmLastId > dmCursor) {
            dmCursor = response.dmLastId;
        }
    }

    private static void toast(String titleKey, String textKey, String name) {
        Minecraft minecraft = Minecraft.getInstance();
        SystemToast.add(minecraft.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                Component.translatable(titleKey), Component.translatable(textKey, name));
    }

    public static HubClient.Response latestData() {
        return latestData;
    }

    public static HubClient.Response lastError() {
        return lastError;
    }

    public static String myName() {
        User user = Minecraft.getInstance().getUser();
        return user == null ? null : user.getName();
    }
}
