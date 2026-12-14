package dev.craftfriends.client;

import dev.craftfriends.config.HubConfig;
import dev.craftfriends.hub.HubClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Registration/login gate. Every friend and forum feature requires a registered Hub account. */
public final class AuthScreen extends Screen {
    private static final int PANEL_BG = 0xE8101218;
    private static final int PANEL_BORDER = 0xFF5B6472;
    private static final int ACCENT = 0xFF9DD0FF;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int MUTED = 0xFFC0C4CC;
    private static final int DIM = 0xFF8D949F;
    private static final int ERROR = 0xFFFF7777;

    private final Screen parent;
    private final ClientFriends.OpenTarget target;
    private EditBox passwordField;
    private EditBox confirmField;
    private Button registerButton;
    private Button loginButton;
    private Button backButton;
    private boolean busy;
    private Component statusMessage = Component.empty();
    private int statusColor = ERROR;
    private long statusUntil;
    private boolean backgroundDrawn;

    public AuthScreen(Screen parent, ClientFriends.OpenTarget target) {
        super(Component.translatable("craftfriends.auth.title"));
        this.parent = parent;
        this.target = target;
    }

    private int panelWidth() {
        return Math.min(420, Math.max(1, width - 12));
    }

    private int panelHeight() {
        return Math.min(300, Math.max(1, height - 12));
    }

    private int left() {
        return (width - panelWidth()) / 2;
    }

    private int top() {
        return (height - panelHeight()) / 2;
    }

    private int fieldLeft() {
        return left() + 22;
    }

    private int fieldWidth() {
        return panelWidth() - 44;
    }

    private int passwordY() {
        return top() + 70;
    }

    private int confirmY() {
        return top() + 104;
    }

    private int buttonsY() {
        return top() + 128;
    }

    private int backY() {
        return top() + 151;
    }

    private int noteY() {
        return top() + 176;
    }

    @Override
    protected void init() {
        passwordField = new EditBox(font, fieldLeft(), passwordY(), fieldWidth(), 18,
                Component.translatable("craftfriends.auth.password_hint"));
        passwordField.setMaxLength(64);
        passwordField.setHint(Component.translatable("craftfriends.auth.password_hint"));
        addRenderableWidget(passwordField);
        confirmField = new EditBox(font, fieldLeft(), confirmY(), fieldWidth(), 18,
                Component.translatable("craftfriends.auth.confirm_hint"));
        confirmField.setMaxLength(64);
        confirmField.setHint(Component.translatable("craftfriends.auth.confirm_hint"));
        addRenderableWidget(confirmField);

        int buttonWidth = (fieldWidth() - 6) / 2;
        registerButton = Button.builder(Component.translatable("craftfriends.auth.register"),
                button -> submit("register")).bounds(fieldLeft(), buttonsY(), buttonWidth, 20).build();
        loginButton = Button.builder(Component.translatable("craftfriends.auth.login"),
                button -> submit("login")).bounds(fieldLeft() + buttonWidth + 6, buttonsY(), buttonWidth, 20).build();
        addRenderableWidget(registerButton);
        addRenderableWidget(loginButton);
        backButton = Button.builder(Component.translatable("craftfriends.auth.back"), button -> onClose())
                .bounds(fieldLeft(), backY(), fieldWidth(), 18).build();
        addRenderableWidget(backButton);
        updateBusyState();
        setInitialFocus(passwordField);
    }

    private void updateBusyState() {
        if (registerButton != null) {
            registerButton.active = !busy;
        }
        if (loginButton != null) {
            loginButton.active = !busy;
        }
        if (backButton != null) {
            backButton.active = !busy;
        }
        if (passwordField != null) {
            passwordField.setEditable(!busy);
        }
        if (confirmField != null) {
            confirmField.setEditable(!busy);
        }
    }

    private void submit(String op) {
        if (busy) {
            return;
        }
        String password = passwordField.getValue();
        if (password.length() < 6) {
            showStatus(Component.translatable("craftfriends.auth.password_invalid"), ERROR);
            return;
        }
        if ("register".equals(op) && !password.equals(confirmField.getValue())) {
            showStatus(Component.translatable("craftfriends.auth.password_mismatch"), ERROR);
            return;
        }
        busy = true;
        updateBusyState();
        showStatus(Component.translatable("craftfriends.auth.busy"), MUTED);
        HubClient.authenticate(op, password, response -> {
            if (Minecraft.getInstance().screen != this) {
                return;
            }
            busy = false;
            if (response.ok && response.token != null && !response.token.isEmpty()) {
                HubConfig.get().token = response.token;
                HubConfig.get().save();
                ClientFriends.onAuthenticated(parent, target);
                return;
            }
            updateBusyState();
            showStatus(responseMessage(response), ERROR);
        });
    }

    private void showStatus(Component message, int color) {
        statusMessage = message;
        statusColor = color;
        statusUntil = System.currentTimeMillis() + 8000;
    }

    private static Component responseMessage(HubClient.Response response) {
        if (response.key == null || response.key.isEmpty()) {
            return Component.translatable("craftfriends.msg.hub_bad_response");
        }
        return Component.translatable(response.key, response.args.toArray());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        backgroundDrawn = false;
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int x = left();
        int y = top();
        int w = panelWidth();
        int h = panelHeight();
        graphics.fill(x, y, x + w, y + h, PANEL_BG);
        graphics.renderOutline(x, y, w, h, PANEL_BORDER);
        graphics.fill(x, y, x + w, y + 3, ACCENT);

        graphics.pose().pushPose();
        graphics.pose().translate(x + 18.0F, y + 10.0F, 0.0F);
        graphics.pose().scale(1.25F, 1.25F, 1.0F);
        graphics.drawString(font, Component.translatable("craftfriends.auth.title"), 0, 0, TEXT, false);
        graphics.pose().popPose();
        drawClipped(graphics, Component.translatable("craftfriends.auth.subtitle"), x + 20, y + 29, MUTED, w - 40);
        String name = ClientFriends.myName() == null ? "?" : ClientFriends.myName();
        drawClipped(graphics, Component.translatable("craftfriends.auth.account", name), x + 20, y + 44, TEXT, w - 40);

        graphics.drawString(font, Component.translatable("craftfriends.auth.password_label"), fieldLeft(), y + 58, MUTED, false);
        graphics.drawString(font, Component.translatable("craftfriends.auth.confirm_label"), fieldLeft(), y + 92, MUTED, false);

        drawWrapped(graphics, Component.translatable("craftfriends.auth.note"), x + 20, noteY(), w - 40, DIM);
        if (System.currentTimeMillis() < statusUntil && !statusMessage.getString().isEmpty()) {
            drawWrappedCentered(graphics, statusMessage, x + w / 2, Math.min(y + h - 24, noteY() + 26),
                    w - 36, statusColor);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (backgroundDrawn) {
            return;
        }
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        backgroundDrawn = true;
    }

    private void drawWrapped(GuiGraphics graphics, Component text, int x, int y, int width, int color) {
        List<FormattedCharSequence> lines = font.split(text, Math.max(40, width));
        for (int i = 0; i < lines.size() && i < 2; i++) {
            graphics.drawString(font, lines.get(i), x, y + i * (font.lineHeight + 2), color, false);
        }
    }

    private void drawWrappedCentered(GuiGraphics graphics, Component text, int centerX, int y, int width, int color) {
        List<FormattedCharSequence> lines = font.split(text, Math.max(40, width));
        for (int i = 0; i < lines.size() && i < 2; i++) {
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
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
