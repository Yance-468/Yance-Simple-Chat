package dev.craftfriends.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.craftfriends.hub.HubClient;
import dev.craftfriends.hub.HubClient.FriendEntry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Hub-backed Friends overlay, entered from the title screen, pause menu, or the O key. */
public final class FriendsScreen extends Screen {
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
    private static final int SECTION = 0xFFD8DDE6;
    private static final int ERROR = 0xFFFF7777;

    private static final int ROW_STEP = 23;
    private static final int ROW_HEIGHT = 21;
    private static final int REQUEST_STEP = 22;
    private static final int REQUEST_HEIGHT = 21;
    private static final int TAB_HEIGHT = 20;

    private enum Tab { FRIENDS, REQUESTS, ADD }

    private enum LineKind { HEADER_INCOMING, INCOMING, HEADER_OUTGOING, OUTGOING }

    private record RequestLine(LineKind kind, String name) {
    }

    private final Screen parent;
    private List<FriendEntry> friends = List.of();
    private List<String> incoming = List.of();
    private List<String> outgoing = List.of();
    private List<String> suggestions = List.of();
    private boolean hasSnapshot;
    private HubClient.Response lastError;
    private boolean backgroundDrawn;

    private Tab tab = Tab.FRIENDS;
    private String selected;
    private boolean deleteArmed;
    private int friendsPage;
    private int requestsPage;
    private int addPage;
    private String addDraft = "";
    private EditBox addField;
    private Button addButton;

    private Component statusMessage = Component.empty();
    private int statusColor = MUTED;
    private long statusUntil;

    public FriendsScreen(Screen parent) {
        super(Component.translatable("craftfriends.screen.title"));
        this.parent = parent;
        HubClient.Response latest = ClientFriends.latestData();
        if (latest != null) {
            copyData(latest);
        }
        this.lastError = ClientFriends.lastError();
        reconcileSelection();
    }

    private void copyData(HubClient.Response response) {
        this.friends = List.copyOf(response.friends);
        this.incoming = List.copyOf(response.incoming);
        this.outgoing = List.copyOf(response.outgoing);
        this.suggestions = List.copyOf(response.suggestions);
        this.hasSnapshot = true;
    }

    public void applyResponse(HubClient.Response response) {
        if (response.needAuth) {
            ClientFriends.requireAuth(parent, ClientFriends.OpenTarget.FRIENDS);
            return;
        }
        if (addField != null) {
            addDraft = addField.getValue();
        }
        boolean wasFocused = addField != null && addField.isFocused();
        boolean firstData = !hasSnapshot;
        if (response.hasData) {
            copyData(response);
            lastError = null;
            if (response.key != null && !response.key.isEmpty()) {
                showStatus(responseMessage(response), response.ok ? ONLINE : ERROR, 5000);
            } else if (firstData) {
                showStatus(Component.translatable("craftfriends.status.connected"), ONLINE, 2500);
            }
        } else {
            lastError = response;
            if (response.key != null && !response.key.isEmpty()) {
                showStatus(responseMessage(response), ERROR, 8000);
            }
        }
        reconcileSelection();
        rebuildWidgets();
        if (wasFocused && tab == Tab.ADD && addField != null) {
            setInitialFocus(addField);
        }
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

    private void reconcileSelection() {
        if (selected != null && friends.stream().noneMatch(friend -> friend.name.equals(selected))) {
            selected = null;
        }
        if (selected == null && !friends.isEmpty()) {
            selected = friends.get(0).name;
        }
    }

    private FriendEntry selectedFriend() {
        if (selected == null) {
            return null;
        }
        for (FriendEntry friend : friends) {
            if (friend.name.equals(selected)) {
                return friend;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Geometry
    // ------------------------------------------------------------------

    private int panelWidth() {
        return Math.min(500, Math.max(1, width - 12));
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

    private int actionY() {
        return contentBottom() - 20;
    }

    private int selectedY() {
        return actionY() - 12;
    }

    private int friendsListTop() {
        return contentTop() + 16;
    }

    private int friendsListBottom() {
        return selectedY() - 3;
    }

    private int friendsPageSize() {
        return Math.max(1, (friendsListBottom() - friendsListTop()) / ROW_STEP);
    }

    private int requestsListTop() {
        return contentTop();
    }

    private int pagerY() {
        return contentBottom() - 16;
    }

    private int requestsPageSize() {
        return Math.max(1, (pagerY() - requestsListTop()) / REQUEST_STEP);
    }

    private int addFieldY() {
        return contentTop() + 14;
    }

    private int addNoteY() {
        return contentTop() + 38;
    }

    private int suggestHeaderY() {
        return contentTop() + 51;
    }

    private int suggestListTop() {
        return contentTop() + 64;
    }

    private int addPageSize() {
        return Math.max(1, (pagerY() - suggestListTop()) / ROW_STEP);
    }

    private static int pageCount(int total, int pageSize) {
        return Math.max(1, (total + pageSize - 1) / pageSize);
    }

    private void clampPages() {
        friendsPage = Math.max(0, Math.min(friendsPage, pageCount(friends.size(), friendsPageSize()) - 1));
        requestsPage = Math.max(0, Math.min(requestsPage, pageCount(buildRequestLines().size(), requestsPageSize()) - 1));
        addPage = Math.max(0, Math.min(addPage, pageCount(suggestions.size(), addPageSize()) - 1));
    }

    // ------------------------------------------------------------------
    // Widget construction
    // ------------------------------------------------------------------

    @Override
    protected void init() {
        clampPages();
        int tabWidth = (contentWidth() - 8) / 3;
        Tab[] tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            Tab value = tabs[i];
            addRenderableWidget(new TabButton(value, contentLeft() + i * (tabWidth + 4), tabY(), tabWidth, TAB_HEIGHT,
                    tabLabel(value)));
        }
        addRenderableWidget(Button.builder(Component.translatable("craftfriends.refresh"), button -> {
                    showStatus(Component.translatable("craftfriends.status.connecting"), MUTED, 5000);
                    ClientFriends.requestSync();
                }).bounds(contentRight() - 62, top() + 11, 62, 18).build());

        if (!hasSnapshot) {
            addRenderableWidget(Button.builder(Component.translatable("craftfriends.retry"), button -> {
                        showStatus(Component.translatable("craftfriends.status.connecting"), MUTED, 5000);
                        ClientFriends.requestSync();
                    }).bounds(contentLeft() + contentWidth() / 2 - 50, contentTop() + 80, 100, 20).build());
            return;
        }
        switch (tab) {
            case FRIENDS -> initFriendsTab();
            case REQUESTS -> initRequestsTab();
            case ADD -> initAddTab();
        }
    }

    private Component tabLabel(Tab value) {
        return switch (value) {
            case FRIENDS -> Component.translatable("craftfriends.tab.friends", friends.size());
            case REQUESTS -> Component.translatable("craftfriends.tab.requests", incoming.size() + outgoing.size());
            case ADD -> Component.translatable("craftfriends.tab.add");
        };
    }

    private void initFriendsTab() {
        int pageSize = friendsPageSize();
        int start = friendsPage * pageSize;
        int end = Math.min(friends.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            addRenderableWidget(new FriendRow(friends.get(i), contentLeft(),
                    friendsListTop() + (i - start) * ROW_STEP, contentWidth(), ROW_HEIGHT));
        }
        if (pageCount(friends.size(), pageSize) > 1) {
            addPagerButtons(contentTop() - 2, 16,
                    () -> { friendsPage = Math.max(0, friendsPage - 1); deleteArmed = false; rebuildWidgets(); },
                    () -> { friendsPage++; deleteArmed = false; rebuildWidgets(); });
        }

        FriendEntry selectedView = selectedFriend();
        if (selectedView == null) {
            return;
        }
        int buttonWidth = Math.min(190, contentWidth());
        Button remove = Button.builder(Component.translatable(deleteArmed
                        ? "craftfriends.action.remove_confirm" : "craftfriends.action.remove"), button -> {
                    if (!deleteArmed) {
                        deleteArmed = true;
                        rebuildWidgets();
                    } else {
                        deleteArmed = false;
                        ClientFriends.action("remove", selectedView.name);
                    }
                }).bounds(contentLeft() + (contentWidth() - buttonWidth) / 2, actionY(), buttonWidth, 20).build();
        addRenderableWidget(remove);
    }

    private void initRequestsTab() {
        List<RequestLine> lines = buildRequestLines();
        int pageSize = requestsPageSize();
        int start = requestsPage * pageSize;
        int end = Math.min(lines.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            RequestLine line = lines.get(i);
            if (line.name() == null) {
                continue;
            }
            int y = requestsListTop() + (i - start) * REQUEST_STEP + 1;
            switch (line.kind()) {
                case INCOMING -> {
                    addSmallButton("craftfriends.action.accept", contentRight() - 96, y, 46,
                            () -> ClientFriends.action("accept", line.name()));
                    addSmallButton("craftfriends.action.deny", contentRight() - 48, y, 46,
                            () -> ClientFriends.action("deny", line.name()));
                }
                case OUTGOING -> addSmallButton("craftfriends.action.cancel", contentRight() - 74, y, 72,
                        () -> ClientFriends.action("cancel", line.name()));
                default -> {
                }
            }
        }
        if (pageCount(lines.size(), pageSize) > 1) {
            addPagerButtons(pagerY(), 16,
                    () -> { requestsPage = Math.max(0, requestsPage - 1); rebuildWidgets(); },
                    () -> { requestsPage++; rebuildWidgets(); });
        }
    }

    private void initAddTab() {
        addField = new EditBox(font, contentLeft(), addFieldY(), contentWidth() - 84, 20,
                Component.translatable("craftfriends.add.hint"));
        addField.setMaxLength(16);
        addField.setValue(addDraft);
        addField.setHint(Component.translatable("craftfriends.add.hint"));
        addField.setResponder(value -> {
            addDraft = value;
            updateAddButton();
        });
        addRenderableWidget(addField);
        addButton = Button.builder(Component.translatable("craftfriends.add.send"), button -> submitAdd())
                .bounds(contentRight() - 80, addFieldY(), 80, 20).build();
        addRenderableWidget(addButton);
        updateAddButton();
        setInitialFocus(addField);

        int pageSize = addPageSize();
        int start = addPage * pageSize;
        int end = Math.min(suggestions.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            String playerName = suggestions.get(i);
            Button add = Button.builder(Component.translatable("craftfriends.action.add"),
                    button -> ClientFriends.action("add", playerName))
                    .bounds(contentRight() - 62, suggestListTop() + (i - start) * ROW_STEP + 1, 60, 20).build();
            addRenderableWidget(add);
        }
        if (pageCount(suggestions.size(), pageSize) > 1) {
            addPagerButtons(pagerY(), 16,
                    () -> { addPage = Math.max(0, addPage - 1); rebuildWidgets(); },
                    () -> { addPage++; rebuildWidgets(); });
        }
    }

    private void addSmallButton(String key, int x, int y, int width, Runnable action) {
        addRenderableWidget(Button.builder(Component.translatable(key), button -> action.run())
                .bounds(x, y, width, 18).build());
    }

    private void addPagerButtons(int y, int height, Runnable previous, Runnable next) {
        addRenderableWidget(Button.builder(Component.literal("<"), button -> previous.run())
                .bounds(contentRight() - 44, y, 20, height).build());
        addRenderableWidget(Button.builder(Component.literal(">"), button -> next.run())
                .bounds(contentRight() - 22, y, 20, height).build());
    }

    private void updateAddButton() {
        if (addButton != null) {
            addButton.active = !addDraft.trim().isEmpty();
        }
    }

    private void submitAdd() {
        String name = addDraft.trim();
        if (!name.isEmpty()) {
            ClientFriends.action("add", name);
        }
    }

    private void switchTab(Tab target) {
        if (tab == target) {
            return;
        }
        if (addField != null) {
            addDraft = addField.getValue();
        }
        tab = target;
        deleteArmed = false;
        rebuildWidgets();
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        backgroundDrawn = false;
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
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
        graphics.drawString(font, Component.translatable("craftfriends.screen.title"), 0, 0, TEXT, false);
        graphics.pose().popPose();
        graphics.drawString(font, Component.translatable("craftfriends.screen.subtitle"), x + 17, y + 30, MUTED, false);
        graphics.drawString(font, "Yance Simple Chat", x + w - 14 - font.width("Yance Simple Chat"), y + 30, DIM, false);

        if (!hasSnapshot) {
            renderNoData(graphics);
        } else {
            switch (tab) {
                case FRIENDS -> renderFriends(graphics);
                case REQUESTS -> renderRequests(graphics);
                case ADD -> renderAdd(graphics);
            }
        }

        super.render(graphics, mouseX, mouseY, partialTick);
        if (System.currentTimeMillis() < statusUntil && !statusMessage.getString().isEmpty()) {
            graphics.drawCenteredString(font, statusMessage, x + w / 2, footerY(), statusColor);
        } else {
            graphics.drawCenteredString(font, Component.translatable("craftfriends.footer"), x + w / 2, footerY(), DIM);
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

    private void renderNoData(GuiGraphics graphics) {
        int centerX = contentLeft() + contentWidth() / 2;
        int y = contentTop() + 22;
        if (lastError != null && lastError.key != null && !lastError.key.isEmpty()) {
            drawWrappedCentered(graphics, responseMessage(lastError), centerX, y, contentWidth() - 24, ERROR);
            drawWrappedCentered(graphics, Component.translatable("craftfriends.status.hub_hint"), centerX,
                    y + font.lineHeight * 3 + 10, contentWidth() - 24, MUTED);
        } else {
            drawWrappedCentered(graphics, Component.translatable("craftfriends.status.connecting"), centerX, y,
                    contentWidth() - 24, MUTED);
        }
    }

    private void renderFriends(GuiGraphics graphics) {
        long online = friends.stream().filter(friend -> friend.online).count();
        graphics.drawString(font, Component.translatable("craftfriends.friends.heading", online, friends.size()),
                contentLeft() + 2, contentTop() + 3, MUTED, false);
        int pageSize = friendsPageSize();
        int pages = pageCount(friends.size(), pageSize);
        if (pages > 1) {
            drawPageLabel(graphics, friendsPage, pages, contentTop() + 3);
        }
        if (friends.isEmpty()) {
            drawWrappedCentered(graphics, Component.translatable("craftfriends.friends.empty"),
                    contentLeft() + contentWidth() / 2, contentTop() + 40, contentWidth() - 30, MUTED);
            return;
        }
        FriendEntry selectedView = selectedFriend();
        if (selectedView != null) {
            graphics.drawString(font, Component.translatable("craftfriends.friends.selected", selectedView.name),
                    contentLeft() + 2, selectedY() + 1, MUTED, false);
            Component hint = Component.translatable("craftfriends.friends.avatar_hint");
            graphics.drawString(font, hint, contentRight() - font.width(hint), selectedY() + 1, DIM, false);
        }
    }

    private void renderRequests(GuiGraphics graphics) {
        List<RequestLine> lines = buildRequestLines();
        if (lines.isEmpty()) {
            drawWrappedCentered(graphics, Component.translatable("craftfriends.requests.empty"),
                    contentLeft() + contentWidth() / 2, contentTop() + 26, contentWidth() - 30, MUTED);
            return;
        }
        int pageSize = requestsPageSize();
        int start = requestsPage * pageSize;
        int end = Math.min(lines.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            RequestLine line = lines.get(i);
            int rowY = requestsListTop() + (i - start) * REQUEST_STEP;
            if (line.name() == null) {
                graphics.drawString(font, Component.translatable(line.kind() == LineKind.HEADER_INCOMING
                        ? "craftfriends.requests.section.incoming" : "craftfriends.requests.section.outgoing"),
                        contentLeft() + 2, rowY + 6, SECTION, false);
                continue;
            }
            graphics.fill(contentLeft(), rowY, contentRight(), rowY + REQUEST_HEIGHT, ROW_BG);
            Component text = requestText(line);
            drawClipped(graphics, text, contentLeft() + 5, rowY + 6, TEXT, contentWidth() - 104);
        }
        int pages = pageCount(lines.size(), pageSize);
        if (pages > 1) {
            drawPageLabel(graphics, requestsPage, pages, pagerY() + 4);
        }
    }

    private void renderAdd(GuiGraphics graphics) {
        graphics.drawString(font, Component.translatable("craftfriends.add.prompt"), contentLeft() + 2,
                contentTop() + 2, TEXT, false);
        drawClipped(graphics, Component.translatable("craftfriends.add.note"), contentLeft() + 2, addNoteY(),
                MUTED, contentWidth());
        graphics.drawString(font, Component.translatable("craftfriends.add.online", suggestions.size()),
                contentLeft() + 2, suggestHeaderY(), MUTED, false);
        if (suggestions.isEmpty()) {
            drawWrappedCentered(graphics, Component.translatable("craftfriends.add.empty"),
                    contentLeft() + contentWidth() / 2, suggestListTop() + 18, contentWidth() - 30, MUTED);
            return;
        }
        int pageSize = addPageSize();
        int start = addPage * pageSize;
        int end = Math.min(suggestions.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            String playerName = suggestions.get(i);
            int rowY = suggestListTop() + (i - start) * ROW_STEP;
            graphics.fill(contentLeft(), rowY, contentRight(), rowY + ROW_HEIGHT, ROW_BG);
            drawPlayerHead(graphics, playerName, contentLeft() + 5, rowY + 2, 16);
            drawClipped(graphics, Component.literal(playerName), contentLeft() + 27, rowY + 6, TEXT,
                    contentWidth() - 94);
        }
        int pages = pageCount(suggestions.size(), pageSize);
        if (pages > 1) {
            drawPageLabel(graphics, addPage, pages, pagerY() + 4);
        }
    }

    private void drawPageLabel(GuiGraphics graphics, int page, int pages, int y) {
        Component label = Component.translatable("craftfriends.page", page + 1, pages);
        graphics.drawString(font, label, contentRight() - 48 - font.width(label), y, MUTED, false);
    }

    private List<RequestLine> buildRequestLines() {
        List<RequestLine> lines = new ArrayList<>();
        if (!incoming.isEmpty()) {
            lines.add(new RequestLine(LineKind.HEADER_INCOMING, null));
            for (String name : incoming) {
                lines.add(new RequestLine(LineKind.INCOMING, name));
            }
        }
        if (!outgoing.isEmpty()) {
            lines.add(new RequestLine(LineKind.HEADER_OUTGOING, null));
            for (String name : outgoing) {
                lines.add(new RequestLine(LineKind.OUTGOING, name));
            }
        }
        return lines;
    }

    private Component requestText(RequestLine line) {
        Component name = Component.literal(line.name()).withStyle(ChatFormatting.WHITE);
        return line.kind() == LineKind.INCOMING
                ? Component.translatable("craftfriends.requests.incoming", name)
                : Component.translatable("craftfriends.requests.outgoing", name);
    }

    private void drawWrappedCentered(GuiGraphics graphics, Component text, int centerX, int y, int maxWidth, int color) {
        List<FormattedCharSequence> lines = font.split(text, Math.max(40, maxWidth));
        for (int i = 0; i < lines.size(); i++) {
            graphics.drawCenteredString(font, lines.get(i), centerX, y + i * (font.lineHeight + 2), color);
        }
    }

    private void drawClipped(GuiGraphics graphics, Component text, int x, int y, int color, int maxWidth) {
        if (maxWidth <= 0) {
            return;
        }
        graphics.enableScissor(x, y - 1, x + maxWidth, y + font.lineHeight + 1);
        graphics.drawString(font, text, x, y, color, false);
        graphics.disableScissor();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (tab == Tab.ADD && hasSnapshot
                && (keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER)) {
            if (addButton != null && addButton.active) {
                submitAdd();
                return true;
            }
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

    private final class TabButton extends AbstractButton {
        private final Tab target;

        private TabButton(Tab target, int x, int y, int width, int height, Component message) {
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
            graphics.drawCenteredString(FriendsScreen.this.font, getMessage(), getX() + width / 2,
                    getY() + (height - 8) / 2, selectedTab ? 0xFF0B261E : TEXT);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class FriendRow extends AbstractWidget {
        private final FriendEntry friend;

        private FriendRow(FriendEntry friend, int x, int y, int width, int height) {
            super(x, y, width, height, Component.literal(friend.name));
            this.friend = friend;
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            playDownSound(Minecraft.getInstance().getSoundManager());
            if (!friend.name.equals(selected)) {
                selected = friend.name;
                deleteArmed = false;
            }
            if (isAvatarHovered(mouseX, mouseY)) {
                ClientFriends.openPrivateChat(friend.name);
                return;
            }
            rebuildWidgets();
        }

        private boolean isAvatarHovered(double mouseX, double mouseY) {
            int avatarX = getX() + 5;
            int avatarY = getY() + (height - 16) / 2;
            return mouseX >= avatarX - 3 && mouseX < avatarX + 19
                    && mouseY >= avatarY - 2 && mouseY < avatarY + 18;
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            boolean chosen = friend.name.equals(selected);
            int background = chosen ? ROW_SELECTED : (isHovered() ? ROW_HOVER : ROW_BG);
            graphics.fill(getX(), getY(), getX() + width, getY() + height, background);
            graphics.renderOutline(getX(), getY(), width, height, chosen ? ACCENT : 0xFF2A3A50);

            int avatarX = getX() + 5;
            int avatarY = getY() + (height - 16) / 2;
            drawPlayerHead(graphics, friend.name, avatarX, avatarY, 16);
            if (isAvatarHovered(mouseX, mouseY)) {
                graphics.renderOutline(avatarX - 2, avatarY - 2, 20, 20, ACCENT);
            }
            graphics.drawString(font, friend.name, avatarX + 22, getY() + 6, TEXT, false);

            Component status = friend.online
                    ? Component.translatable("craftfriends.friends.online", stateName(friend.state))
                    : Component.translatable("craftfriends.friends.offline");
            int statusWidth = font.width(status);
            int statusX = getX() + width - 6 - statusWidth;
            int dotX = statusX - 9;
            graphics.fill(dotX, getY() + 9, dotX + 4, getY() + 13, friend.online ? ONLINE : OFFLINE);
            graphics.drawString(font, status, statusX, getY() + 7, friend.online ? ONLINE : OFFLINE, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private static Component stateName(String state) {
        return switch (state == null ? "" : state) {
            case "ingame" -> Component.translatable("craftfriends.state.ingame");
            case "menu" -> Component.translatable("craftfriends.state.menu");
            default -> Component.translatable("craftfriends.state.online");
        };
    }

    private static void drawPlayerHead(GuiGraphics graphics, String name, int x, int y, int size) {
        Minecraft minecraft = Minecraft.getInstance();
        PlayerInfo info = minecraft.getConnection() == null ? null : minecraft.getConnection().getPlayerInfo(name);
        PlayerSkin skin = info != null ? info.getSkin() : DefaultPlayerSkin.get(offlineUuid(name));
        graphics.fill(x - 1, y - 1, x + size + 1, y + size + 1, 0xFF000000);
        PlayerFaceRenderer.draw(graphics, skin, x, y, size);
    }

    private static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }
}
