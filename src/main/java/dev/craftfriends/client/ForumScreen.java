package dev.craftfriends.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.craftfriends.crypto.E2ee;
import dev.craftfriends.hub.HubClient;
import dev.craftfriends.hub.HubClient.FriendEntry;
import dev.craftfriends.hub.HubClient.ForumMessage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** In-game forum: a public channel, friend-only DMs, and click-a-poster-to-add-friend. */
public final class ForumScreen extends Screen {
    private static final int PANEL_BG = 0xE8101218;
    private static final int HEADER_BG = 0xE8181C25;
    private static final int PANEL_BORDER = 0xFF5B6472;
    private static final int ROW_BG = 0xB3181E28;
    private static final int ROW_HOVER = 0xB32B3442;
    private static final int ROW_SELECTED = 0xB32E4B62;
    private static final int ACCENT = 0xFF9DD0FF;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int MUTED = 0xFFC0C4CC;
    private static final int DIM = 0xFF8D949F;
    private static final int ONLINE = 0xFF65EE7A;
    private static final int OFFLINE = 0xFF99A0AA;
    private static final int ERROR = 0xFFFF7777;

    private static final int MESSAGE_STEP = 42;
    private static final int MESSAGE_HEIGHT = 40;
    private static final int FRIEND_STEP = 23;
    private static final int TAB_HEIGHT = 20;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private enum Tab { PUBLIC, PRIVATE }

    private final Screen parent;
    private Tab tab = Tab.PUBLIC;
    private List<FriendEntry> friends = List.of();
    private List<ForumMessage> messages = List.of();
    private String selectedFriend;
    private int publicPage;
    private int privatePage;
    private int friendPage;
    private String draft = "";
    private EditBox input;
    private Button sendButton;
    private String requestedChannel;
    private boolean jumpToLatest = true;
    private int ticksSinceMessages;
    private Component statusMessage = Component.empty();
    private int statusColor = MUTED;
    private long statusUntil;
    private boolean backgroundDrawn;

    public ForumScreen(Screen parent) {
        this(parent, null);
    }

    /** Open the forum, optionally jumping straight to the private chat with this friend. */
    public ForumScreen(Screen parent, String initialFriend) {
        super(Component.translatable("craftfriends.forum.title"));
        this.parent = parent;
        HubClient.Response latest = ClientFriends.latestData();
        if (latest != null) {
            this.friends = List.copyOf(latest.friends);
        }
        if (initialFriend != null && !initialFriend.isBlank()) {
            for (FriendEntry friend : friends) {
                if (friend.name.equals(initialFriend)) {
                    this.tab = Tab.PRIVATE;
                    this.selectedFriend = initialFriend;
                    break;
                }
            }
        }
        reconcileFriend();
    }

    // ------------------------------------------------------------------
    // State and hub responses
    // ------------------------------------------------------------------

    public void applyResponse(HubClient.Response response) {
        if (response.needAuth) {
            ClientFriends.requireAuth(parent, ClientFriends.OpenTarget.FORUM);
            return;
        }
        if (input != null) {
            draft = input.getValue();
        }
        boolean wasFocused = input != null && input.isFocused();
        if (response.hasData) {
            this.friends = List.copyOf(response.friends);
            reconcileFriend();
            if (response.key != null && !response.key.isEmpty()) {
                showStatus(responseMessage(response), response.ok ? ONLINE : ERROR, 5000);
            }
            rebuildWidgets();
            if (wasFocused && input != null) {
                setInitialFocus(input);
            }
        } else if (response.key != null && !response.key.isEmpty()) {
            showStatus(responseMessage(response), ERROR, 8000);
        }
    }

    private void onMessages(String channel, HubClient.Response response) {
        if (response.needAuth) {
            applyResponse(response);
            return;
        }
        if (!channel.equals(channelKey())) {
            return;
        }
        if (response.ok && response.messages != null) {
            int oldPage = tab == Tab.PUBLIC ? publicPage : privatePage;
            int oldPages = pageCount(messages.size(), messagePageSize());
            this.messages = List.copyOf(response.messages);
            int newPages = pageCount(messages.size(), messagePageSize());
            boolean follow = jumpToLatest || oldPage >= oldPages - 1;
            int newPage = follow ? newPages - 1 : Math.min(oldPage, newPages - 1);
            if (tab == Tab.PUBLIC) {
                publicPage = newPage;
            } else {
                privatePage = newPage;
            }
            jumpToLatest = false;
        }
        applyResponse(response);
    }

    private static Component responseMessage(HubClient.Response response) {
        if (response.key == null || response.key.isEmpty()) {
            return Component.translatable("craftfriends.msg.hub_bad_response");
        }
        return Component.translatable(response.key, response.args.toArray());
    }

    private void showStatus(Component message, int color, long durationMillis) {
        this.statusMessage = message;
        this.statusColor = color;
        this.statusUntil = System.currentTimeMillis() + durationMillis;
    }

    private void reconcileFriend() {
        String next = selectedFriend;
        boolean found = false;
        if (next != null) {
            for (FriendEntry friend : friends) {
                if (friend.name.equals(next)) {
                    found = true;
                    break;
                }
            }
        }
        if (!found) {
            next = friends.isEmpty() ? null : friends.get(0).name;
        }
        if (next == null ? selectedFriend != null : !next.equals(selectedFriend)) {
            selectedFriend = next;
            messages = List.of();
            requestedChannel = null;
            privatePage = 0;
            jumpToLatest = true;
        }
    }

    private String channelKey() {
        if (tab == Tab.PUBLIC) {
            return "";
        }
        return friends.isEmpty() ? null : selectedFriend;
    }

    private void requestChannel(String channel) {
        if (channel == null) {
            return;
        }
        requestedChannel = channel;
        ticksSinceMessages = 0;
        HubClient.forum(channel, response -> onMessages(channel, response));
    }

    private void ensureChannelRequested() {
        String key = channelKey();
        if (key != null && !key.equals(requestedChannel)) {
            messages = List.of();
            requestChannel(key);
        }
    }

    /** Called by the client tick hook while this screen is open. */
    public void tick() {
        ticksSinceMessages++;
        if (ticksSinceMessages < 60) {
            return;
        }
        String key = channelKey();
        if (key != null && key.equals(requestedChannel)) {
            requestChannel(key);
        }
    }

    private void switchTab(Tab target) {
        if (tab == target) {
            return;
        }
        draft = "";
        tab = target;
        messages = List.of();
        requestedChannel = null;
        jumpToLatest = true;
        ticksSinceMessages = 0;
        rebuildWidgets();
    }

    private void selectFriend(String name) {
        if (name.equals(selectedFriend)) {
            return;
        }
        draft = "";
        selectedFriend = name;
        messages = List.of();
        requestedChannel = null;
        privatePage = 0;
        jumpToLatest = true;
        ticksSinceMessages = 0;
        rebuildWidgets();
    }

    // ------------------------------------------------------------------
    // Geometry
    // ------------------------------------------------------------------

    private int panelWidth() {
        return Math.min(520, Math.max(1, width - 12));
    }

    private int panelHeight() {
        return Math.min(354, Math.max(1, height - 12));
    }

    private int left() {
        return (width - panelWidth()) / 2;
    }

    private int top() {
        return (height - panelHeight()) / 2;
    }

    private int contentLeft() {
        return left() + 14;
    }

    private int contentRight() {
        return left() + panelWidth() - 14;
    }

    private int contentWidth() {
        return contentRight() - contentLeft();
    }

    private int tabY() {
        return top() + 47;
    }

    private int contentTop() {
        return top() + 77;
    }

    private int footerY() {
        return top() + panelHeight() - 16;
    }

    private int contentBottom() {
        return footerY() - 8;
    }

    private int inputY() {
        return contentBottom() - 20;
    }

    private int messageListTop() {
        return contentTop() + 16;
    }

    private int messageListBottom() {
        return inputY() - 6;
    }

    private int messagePageSize() {
        return Math.max(1, (messageListBottom() - messageListTop()) / MESSAGE_STEP);
    }

    private int leftColumnWidth() {
        return Math.min(150, Math.max(100, contentWidth() / 3));
    }

    private int rightX() {
        return contentLeft() + leftColumnWidth() + 8;
    }

    private int rightWidth() {
        return contentWidth() - leftColumnWidth() - 8;
    }

    private int friendListTop() {
        return contentTop() + 16;
    }

    private int friendListBottom() {
        return contentBottom() - 16;
    }

    private int friendPageSize() {
        return Math.max(1, (friendListBottom() - friendListTop()) / FRIEND_STEP);
    }

    private static int pageCount(int total, int pageSize) {
        return Math.max(1, (total + pageSize - 1) / pageSize);
    }

    private void clampPages() {
        publicPage = Math.max(0, Math.min(publicPage, pageCount(messages.size(), messagePageSize()) - 1));
        privatePage = Math.max(0, Math.min(privatePage, pageCount(messages.size(), messagePageSize()) - 1));
        friendPage = Math.max(0, Math.min(friendPage, pageCount(friends.size(), friendPageSize()) - 1));
    }

    // ------------------------------------------------------------------
    // Widget construction
    // ------------------------------------------------------------------

    @Override
    protected void init() {
        clampPages();
        int tabWidth = (contentWidth() - 4) / 2;
        addRenderableWidget(new ForumTabButton(Tab.PUBLIC, contentLeft(), tabY(), tabWidth, TAB_HEIGHT,
                Component.translatable("craftfriends.forum.tab.public")));
        addRenderableWidget(new ForumTabButton(Tab.PRIVATE, contentLeft() + tabWidth + 4, tabY(), tabWidth, TAB_HEIGHT,
                Component.translatable("craftfriends.forum.tab.private")));
        addRenderableWidget(Button.builder(Component.translatable("craftfriends.refresh"), button -> {
                    String key = channelKey();
                    if (key != null) {
                        requestChannel(key);
                    }
                    ClientFriends.requestSync();
                }).bounds(contentRight() - 62, top() + 11, 62, 18).build());
        if (tab == Tab.PUBLIC) {
            initPublicTab();
        } else {
            initPrivateTab();
        }
        ensureChannelRequested();
    }

    private void initPublicTab() {
        int pageSize = messagePageSize();
        addAuthorButtons(contentLeft(), contentWidth(), publicPage, pageSize);
        if (pageCount(messages.size(), pageSize) > 1) {
            addMessagePager(contentTop() - 2, 16,
                    () -> { publicPage = Math.max(0, publicPage - 1); jumpToLatest = false; rebuildWidgets(); },
                    () -> { publicPage++; jumpToLatest = false; rebuildWidgets(); });
        }
        addInput(contentLeft(), contentWidth(), "craftfriends.forum.input.public_hint", null);
    }

    private void initPrivateTab() {
        if (friends.isEmpty() || selectedFriend == null) {
            return;
        }
        int pageSize = friendPageSize();
        int start = friendPage * pageSize;
        int end = Math.min(friends.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            FriendEntry friend = friends.get(i);
            addRenderableWidget(new FriendChoiceButton(friend.name, friend.online, friend.name.equals(selectedFriend),
                    contentLeft(), friendListTop() + (i - start) * FRIEND_STEP, leftColumnWidth(), 20));
        }
        if (pageCount(friends.size(), pageSize) > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), button -> {
                friendPage = Math.max(0, friendPage - 1);
                rebuildWidgets();
            }).bounds(contentLeft(), contentBottom() - 16, 20, 16).build());
            addRenderableWidget(Button.builder(Component.literal(">"), button -> {
                friendPage++;
                rebuildWidgets();
            }).bounds(contentLeft() + 22, contentBottom() - 16, 20, 16).build());
        }

        int messagePageSize = messagePageSize();
        addAuthorButtons(rightX(), rightWidth(), privatePage, messagePageSize);
        if (pageCount(messages.size(), messagePageSize) > 1) {
            addMessagePager(contentTop() - 2, 16,
                    () -> { privatePage = Math.max(0, privatePage - 1); jumpToLatest = false; rebuildWidgets(); },
                    () -> { privatePage++; jumpToLatest = false; rebuildWidgets(); });
        }
        addInput(rightX(), rightWidth(), "craftfriends.forum.input.private_hint", selectedFriend);
    }

    private void addMessagePager(int y, int height, Runnable previous, Runnable next) {
        addRenderableWidget(Button.builder(Component.literal("<"), button -> previous.run())
                .bounds(contentRight() - 44, y, 20, height).build());
        addRenderableWidget(Button.builder(Component.literal(">"), button -> next.run())
                .bounds(contentRight() - 22, y, 20, height).build());
    }

    private void addAuthorButtons(int listX, int listWidth, int page, int pageSize) {
        int start = page * pageSize;
        int end = Math.min(messages.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            ForumMessage message = messages.get(i);
            String myName = ClientFriends.myName();
            if (message.author.isEmpty() || message.author.equals(myName)) {
                continue;
            }
            int rowY = messageListTop() + (i - start) * MESSAGE_STEP + 2;
            int width = Math.min(authorButtonWidth(message.author), listWidth - 64);
            if (width > 20) {
                addRenderableWidget(Button.builder(Component.literal(message.author), button -> {
                            ClientFriends.action("add", message.author);
                        }).tooltip(Tooltip.create(Component.translatable("craftfriends.forum.click_to_add")))
                        .bounds(listX + 4, rowY, width, 16).build());
            }
        }
    }

    private int authorButtonWidth(String name) {
        return Math.min(110, 14 + font.width(name));
    }

    private void addInput(int x, int width, String hintKey, String friendName) {
        input = new EditBox(font, x, inputY(), width - 64, 20, Component.translatable(hintKey));
        input.setMaxLength(400);
        input.setValue(draft);
        input.setHint(friendName == null ? Component.translatable(hintKey)
                : Component.translatable(hintKey, friendName));
        input.setResponder(value -> {
            draft = value;
            updateSendButton();
        });
        addRenderableWidget(input);
        sendButton = Button.builder(Component.translatable("craftfriends.forum.send"), button -> submitMessage())
                .bounds(contentRight() - 60, inputY(), 60, 20).build();
        addRenderableWidget(sendButton);
        updateSendButton();
    }

    private void updateSendButton() {
        if (sendButton != null) {
            sendButton.active = !draft.trim().isEmpty();
        }
    }

    private void submitMessage() {
        String channel = channelKey();
        if (channel == null) {
            return;
        }
        String text = draft.trim();
        if (text.isEmpty()) {
            return;
        }
        String requested = channel;
        String encrypted = E2ee.encryptMessage(channel, text);
        if (encrypted == null) {
            showStatus(Component.translatable("craftfriends.e2ee.encrypt_failed"), ERROR, 6000);
            return;
        }
        HubClient.postForum(requested, encrypted, response -> {
            if (!requested.equals(channelKey())) {
                return;
            }
            if (response.ok) {
                draft = "";
                jumpToLatest = true;
            }
            onMessages(requested, response);
        });
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        backgroundDrawn = false;
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int x = left();
        int y = top();
        int w = panelWidth();
        int h = panelHeight();
        graphics.fill(x, y, x + w, y + h, PANEL_BG);
        graphics.fill(x, y, x + w, y + 44, HEADER_BG);
        graphics.fill(x, y + 44, x + w, y + 45, PANEL_BORDER);
        graphics.renderOutline(x, y, w, h, PANEL_BORDER);
        graphics.pose().pushPose();
        graphics.pose().translate(x + 16.0F, y + 10.0F, 0.0F);
        graphics.pose().scale(1.35F, 1.35F, 1.0F);
        graphics.drawString(font, Component.translatable("craftfriends.forum.title"), 0, 0, TEXT, false);
        graphics.pose().popPose();
        graphics.drawString(font, Component.translatable("craftfriends.forum.subtitle"), x + 17, y + 30, MUTED, false);
        graphics.drawString(font, "Yance Simple Chat", x + w - 14 - font.width("Yance Simple Chat"), y + 30, DIM, false);

        if (tab == Tab.PUBLIC) {
            renderPublic(graphics);
        } else {
            renderPrivate(graphics);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
        if (System.currentTimeMillis() < statusUntil && !statusMessage.getString().isEmpty()) {
            graphics.drawCenteredString(font, statusMessage, x + w / 2, footerY(), statusColor);
        } else {
            graphics.drawCenteredString(font, Component.translatable("craftfriends.forum.footer"), x + w / 2, footerY(), DIM);
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (backgroundDrawn) {
            return;
        }
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        backgroundDrawn = true;
    }

    private void renderPublic(GuiGraphics graphics) {
        graphics.drawString(font, Component.translatable("craftfriends.forum.public.heading"), contentLeft() + 2,
                contentTop() + 3, MUTED, false);
        int pages = pageCount(messages.size(), messagePageSize());
        if (pages > 1) {
            drawPageLabel(graphics, publicPage, pages, contentTop() + 3, contentRight());
        }
        if (messages.isEmpty()) {
            drawWrappedCentered(graphics, Component.translatable("craftfriends.forum.empty.public"),
                    contentLeft() + contentWidth() / 2, messageListTop() + 24, contentWidth() - 30, MUTED);
            return;
        }
        renderMessages(graphics, contentLeft(), contentWidth(), publicPage);
    }

    private void renderPrivate(GuiGraphics graphics) {
        if (friends.isEmpty() || selectedFriend == null) {
            drawWrappedCentered(graphics, Component.translatable("craftfriends.forum.no_friends"),
                    contentLeft() + contentWidth() / 2, contentTop() + 34, contentWidth() - 30, MUTED);
            return;
        }
        graphics.drawString(font, Component.translatable("craftfriends.forum.friends.heading"), contentLeft() + 2,
                contentTop() + 3, MUTED, false);
        int fpages = pageCount(friends.size(), friendPageSize());
        if (fpages > 1) {
            Component label = Component.translatable("craftfriends.page", friendPage + 1, fpages);
            graphics.drawString(font, label, contentLeft() + 48, contentBottom() - 11, MUTED, false);
        }
        graphics.drawString(font, Component.translatable("craftfriends.forum.with", selectedFriend), rightX() + 2,
                contentTop() + 3, MUTED, false);
        int pages = pageCount(messages.size(), messagePageSize());
        if (pages > 1) {
            drawPageLabel(graphics, privatePage, pages, contentTop() + 3, contentRight());
        }
        if (messages.isEmpty()) {
            drawWrappedCentered(graphics, Component.translatable("craftfriends.forum.empty.private", selectedFriend),
                    rightX() + rightWidth() / 2, messageListTop() + 24, rightWidth() - 24, MUTED);
            return;
        }
        renderMessages(graphics, rightX(), rightWidth(), privatePage);
    }

    private void renderMessages(GuiGraphics graphics, int listX, int listWidth, int page) {
        int pageSize = messagePageSize();
        int start = page * pageSize;
        int end = Math.min(messages.size(), start + pageSize);
        String myName = ClientFriends.myName();
        for (int i = start; i < end; i++) {
            ForumMessage message = messages.get(i);
            int rowY = messageListTop() + (i - start) * MESSAGE_STEP;
            graphics.fill(listX, rowY, listX + listWidth, rowY + MESSAGE_HEIGHT, ROW_BG);
            if (message.author.equals(myName) || message.author.isEmpty()) {
                graphics.drawString(font, message.author, listX + 8, rowY + 4, TEXT, false);
            }
            String time = timeString(message.at);
            graphics.drawString(font, time, listX + listWidth - 4 - font.width(time), rowY + 5, DIM, false);
            String shown = E2ee.decryptForDisplay(tab == Tab.PRIVATE ? selectedFriend : "", message.author, message.text);
            List<FormattedCharSequence> lines = font.split(Component.literal(shown), Math.max(40, listWidth - 12));
            for (int line = 0; line < lines.size() && line < 2; line++) {
                graphics.drawString(font, lines.get(line), listX + 6, rowY + 20 + line * 10, TEXT, false);
            }
        }
    }

    private static String timeString(double at) {
        long seconds = (long) at;
        if (seconds <= 0) {
            return "";
        }
        ZonedDateTime time = Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault());
        return time.toLocalDate().equals(LocalDate.now()) ? time.format(TIME_FORMAT) : time.format(DATE_FORMAT);
    }

    private void drawPageLabel(GuiGraphics graphics, int page, int pages, int y, int rightEdge) {
        Component label = Component.translatable("craftfriends.page", page + 1, pages);
        graphics.drawString(font, label, rightEdge - 48 - font.width(label), y, MUTED, false);
    }

    private void drawWrappedCentered(GuiGraphics graphics, Component text, int centerX, int y, int maxWidth, int color) {
        List<FormattedCharSequence> lines = font.split(text, Math.max(40, maxWidth));
        for (int i = 0; i < lines.size(); i++) {
            graphics.drawCenteredString(font, lines.get(i), centerX, y + i * (font.lineHeight + 2), color);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER)
                && input != null && input.isFocused()) {
            submitMessage();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------
    // Custom widgets
    // ------------------------------------------------------------------

    private final class ForumTabButton extends AbstractButton {
        private final Tab target;

        private ForumTabButton(Tab target, int x, int y, int width, int height, Component message) {
            super(x, y, width, height, message);
            this.target = target;
        }

        @Override
        public void onPress() {
            switchTab(target);
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            boolean selectedTab = tab == target;
            int background = selectedTab ? ACCENT : (isHovered() ? 0xFF2E4058 : 0xFF202E42);
            graphics.fill(getX(), getY(), getX() + width, getY() + height, background);
            graphics.renderOutline(getX(), getY(), width, height, selectedTab ? ACCENT : PANEL_BORDER);
            graphics.drawCenteredString(ForumScreen.this.font, getMessage(), getX() + width / 2,
                    getY() + (height - 8) / 2, selectedTab ? 0xFF0B261E : TEXT);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class FriendChoiceButton extends AbstractButton {
        private final String friendName;
        private final boolean online;
        private final boolean selected;

        private FriendChoiceButton(String friendName, boolean online, boolean selected,
                                   int x, int y, int width, int height) {
            super(x, y, width, height, Component.literal(friendName));
            this.friendName = friendName;
            this.online = online;
            this.selected = selected;
        }

        @Override
        public void onPress() {
            selectFriend(friendName);
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int background = selected ? ROW_SELECTED : (isHovered() ? ROW_HOVER : ROW_BG);
            graphics.fill(getX(), getY(), getX() + width, getY() + height, background);
            graphics.renderOutline(getX(), getY(), width, height, selected ? ACCENT : 0xFF2A3A50);
            graphics.drawString(ForumScreen.this.font, friendName, getX() + 6, getY() + 6, TEXT, false);
            int dotX = getX() + width - 12;
            graphics.fill(dotX, getY() + 8, dotX + 4, getY() + 12, online ? ONLINE : OFFLINE);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }
}
