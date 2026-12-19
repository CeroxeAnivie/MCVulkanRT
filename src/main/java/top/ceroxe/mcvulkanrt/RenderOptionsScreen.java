package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.util.function.Supplier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.ui.UiTheme;
import top.ceroxe.mcvulkanrt.ui.visual.McvSettingsView;

/** Host only. The vanilla menu remains reachable even when a resource pack contains invalid UI. */
public final class RenderOptionsScreen extends Screen {
    private final Screen parent;
    private final Supplier<Screen> vanilla;
    private final UiTheme theme = new UiTheme(this::action);
    private final McvSettingsView view;
    private GraphicsSession session;
    private int ticks;
    private boolean applying;
    private java.util.function.LongSupplier clock = System::nanoTime;
    private boolean themeFailed;
    private boolean hidHud;

    public static Screen open(Screen parent, Supplier<Screen> vanilla) {
        try {
            return new RenderOptionsScreen(parent, vanilla);
        } catch (IOException | RuntimeException failure) {
            MCVulkanRTClient.LOG.error("Could not open graphics settings; falling back to Minecraft", failure);
            var client = net.minecraft.client.Minecraft.getInstance();
            var message = Component.translatable("mcvulkanrt.ui.fallback");
            return new net.minecraft.client.gui.screens.AlertScreen(() -> client.gui.setScreen(vanilla.get()),
                    Component.translatable("options.videoTitle"), message, Component.translatable("options.video"), true) {
                @Override public void onClose() { client.gui.setScreen(parent); }
            };
        }
    }

    private RenderOptionsScreen(Screen parent, Supplier<Screen> vanilla) throws IOException {
        super(Component.translatable("options.videoTitle"));
        this.parent = parent;
        this.vanilla = vanilla;
        boolean chinese = RenderSettings.language(minecraft.getLanguageManager().getSelected()).equals("zh_cn");
        session = new GraphicsSession(minecraft, new GraphicsLanguage(minecraft, chinese), this::edited);
        theme.reload(session.menuRows(), chinese);
        view = new McvSettingsView(theme, theme.rows(), theme::activate);
        var warnings = minecraft.getGpuWarnlistManager();
        warnings.resetWarnings();
        if (minecraft.options.improvedTransparency().get()) warnings.dismissWarning();
        showRestart();
    }

    private void edited() { view.invalidatePending(); if (!applying && !themeFailed) showRestart(); }
    private Component text(String key) { return session.language.local(Component.translatable(key)); }

    private boolean showRestart() {
        boolean restart = minecraft.options.isRestartRequiredToApplyVideoSettings() || RenderSettings.VANILLA_WATER.needsRestart()
                || RenderSettings.COMPACT_LIGHTING.needsRestart();
        if (themeFailed) view.message(text("mcvulkanrt.ui.themeError"), true);
        else view.message(restart ? text("options.restartRequired") : null);
        return restart || themeFailed;
    }

    private void refresh(boolean renew) {
        try {
            var updated = renew ? new GraphicsSession(minecraft, session.language, this::edited) : session;
            var language = theme.stale() ? new GraphicsLanguage(minecraft, theme.chinese()) : updated.language;
            theme.reload(updated.menuRows(), theme.chinese());
            themeFailed = false;
            updated.language = language;
            session = updated;
            view.setRows(theme.rows());
            showRestart();
        } catch (IOException | RuntimeException failure) {
            MCVulkanRTClient.LOG.error("Could not reload graphics menu; keeping previous UI", failure);
            themeFailed = true;
            view.message(text("mcvulkanrt.ui.themeError"), true);
        }
    }

    private void switchLanguage() {
        boolean chinese = !theme.chinese();
        try {
            var language = new GraphicsLanguage(minecraft, chinese);
            theme.reload(session.menuRows(), chinese);
            themeFailed = false;
            session.language = language;
            view.setRows(theme.rows());
            showRestart();
            RenderSettings.saveLanguage(chinese ? "zh_cn" : "en_us");
        } catch (IOException | RuntimeException failure) {
            MCVulkanRTClient.LOG.error("Could not switch or remember graphics menu language", failure);
            view.message(text("mcvulkanrt.ui.languageError"), true);
        }
    }

    @Override public void tick() {
        view.tick();
        if (++ticks % 5 == 0 && theme.stale()) refresh(false);
    }

    @Override public void resize(int width, int height) {
        super.resize(width, height);
        if (!applying && !session.changed()) refresh(true);
    }

    private void action(String action) {
        switch (action) {
            case "language" -> switchLanguage();
            case "apply" -> apply();
            case "undo" -> { session.undo(); refresh(true); }
            case "done" -> onClose();
            case "reset" -> session.resetPage(theme.pages().get(view.pageIndex()), theme.rows());
            case "resetAll" -> minecraft.gui.setScreen(new ConfirmScreen(accepted -> {
                if (accepted) session.resetAll();
                minecraft.gui.setScreen(this);
            }, text("mcvulkanrt.ui.resetAll"), text("mcvulkanrt.ui.resetAllHint"), text("gui.yes"), text("gui.no")));
            case "vanilla" -> leave(vanilla);
            default -> throw new IllegalArgumentException(action);
        }
    }

    private void apply() {
        if (session.needsWarning()) {
            var warning = minecraft.getGpuWarnlistManager();
            var transparency = Component.translatable("options.improvedTransparency");
            var detail = Component.translatable("options.graphics.warning.message", transparency, transparency);
            if (warning.getRendererWarnings() != null) detail.append("\n").append(Component.translatable("options.graphics.warning.renderer", warning.getRendererWarnings()));
            if (warning.getVendorWarnings() != null) detail.append("\n").append(Component.translatable("options.graphics.warning.vendor", warning.getVendorWarnings()));
            if (warning.getVersionWarnings() != null) detail.append("\n").append(Component.translatable("options.graphics.warning.version", warning.getVersionWarnings()));
            minecraft.gui.setScreen(new ConfirmScreen(accepted -> {
                minecraft.gui.setScreen(this);
                if (accepted) { warning.dismissWarning(); apply(); }
            }, text("options.graphics.warning.title"), session.language.local(detail),
                    text("options.graphics.warning.accept"), text("options.graphics.warning.cancel")));
            return;
        }
        if (session.displayChanged()) {
            if (!session.sameMonitor()) { view.message(text("mcvulkanrt.ui.monitorChanged"), true); return; }
            try { tryDisplay(); }
            catch (RuntimeException error) {
                MCVulkanRTClient.LOG.warn("Display trial rejected: {}", error.getMessage());
                session.revertDisplay();
                view.message(text("mcvulkanrt.ui.modeError"), true);
            }
        } else commit(null);
    }

    private void tryDisplay() {
        var dialog = DisplayTrial.begin(minecraft.getWindow(), session, accepted -> {
            var trial = (DisplayTrial)minecraft.gui.screen();
            minecraft.gui.setScreen(this);
            if (accepted) commit(trial);
            else {
                session.revertDisplay();
                view.message(text("mcvulkanrt.ui.reverted"), McvSettingsView.Notice.WARNING);
            }
        }, clock);
        try { minecraft.gui.setScreen(dialog); }
        catch (RuntimeException error) { dialog.rollback(); throw error; }
    }

    private void commit(DisplayTrial trial) {
        applying = true;
        try {
            session.apply();
            refresh(true);
            if (!showRestart()) view.message(text("mcvulkanrt.ui.applied"), McvSettingsView.Notice.SUCCESS);
        } catch (IOException | RuntimeException failure) {
            if (trial != null) trial.rollback();
            MCVulkanRTClient.LOG.error("Could not apply graphics settings", failure);
            view.message(text(failure.getSuppressed().length > 0 ? "mcvulkanrt.ui.restoreError" : "mcvulkanrt.ui.saveError"), true);
        } finally { applying = false; }
    }

    @Override public void onClose() { leave(() -> parent); }
    @Override public void added() {
        super.added();
        if (minecraft.level != null && !minecraft.gui.hud.isHidden()) {
            minecraft.gui.hud.toggle();
            hidHud = true;
        }
    }
    @Override public void removed() {
        session.stopPreview();
        if (hidHud && minecraft.gui.hud.isHidden()) minecraft.gui.hud.toggle();
        hidHud = false;
        super.removed();
    }

    private void leave(Supplier<Screen> destination) {
        if (!session.changed()) {
            minecraft.gui.setScreen(destination.get());
            return;
        }
        minecraft.gui.setScreen(new ConfirmScreen(discard -> minecraft.gui.setScreen(discard ? destination.get() : this),
                text("mcvulkanrt.ui.discard"), text("mcvulkanrt.ui.unsaved"), text("gui.yes"), text("gui.no")));
    }

    @Override public void extractBackground(GuiGraphicsExtractor g, int x, int y, float delta) {
        if (minecraft.level == null) extractPanorama(g, delta);
        minecraft.gui.hud.extractDeferredSubtitles();
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float delta) {
        view.previewActive(session.preview(view.dragging(), view.comparing()));
        view.render(g, width, height, x, y);
    }
    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return view.mouseClicked(event.x(), event.y(), event.button());
    }
    @Override public boolean mouseReleased(MouseButtonEvent event) {
        return view.mouseReleased(event.x(), event.y(), event.button());
    }
    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        return view.mouseDragged(event.x(), event.y(), event.button());
    }
    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (minecraft.hasControlDown() && vertical != 0) {
            var scale = session.require("guiScale");
            int current = scale.value() == 0 ? scale.max()+1 : scale.value();
            int next = Math.clamp(current + (int)Math.signum(vertical), 1, scale.max()+1);
            scale.set(next > scale.max() ? 0 : next);
            return true;
        }
        return view.mouseScrolled(x, y, vertical);
    }
    @Override public boolean keyPressed(KeyEvent e) {
        return view.keyPressed(e.key(), e.scancode(), e.modifiers()) || super.keyPressed(e);
    }
    @Override public boolean keyReleased(KeyEvent e) { return view.keyReleased(e.key(), e.scancode(), e.modifiers()); }
    @Override public boolean charTyped(CharacterEvent e) {
        if (!e.isAllowedChatCharacter()) return false;
        boolean consumed = false;
        for (char c : e.codepointAsString().toCharArray()) consumed |= view.charTyped(c, 0);
        return consumed;
    }

    GraphicsSession session() { return session; }
    void clock(java.util.function.LongSupplier clock) { this.clock = clock; }
    McvSettingsView view() { return view; }
}
