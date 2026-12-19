package top.ceroxe.mcvulkanrt;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;

/** Try a window change without touching Options. A lost dialog is never implicit approval. */
final class DisplayTrial extends ConfirmScreen {
    private static final long DURATION = 15_000_000_000L;
    private final LongSupplier clock;
    private final long deadline;
    private final GraphicsLanguage language;
    private final Runnable restore;
    private final BooleanSupplier valid;
    private boolean resolved;

    static DisplayTrial begin(Window window, GraphicsSession session, Consumer<Boolean> decision, LongSupplier clock) {
        boolean previous = window.isFullscreen();
        Optional<VideoMode> mode = window.getPreferredFullscreenVideoMode();
        var monitor = window.findBestMonitor();
        boolean desired = (boolean)session.require("fullscreen").selected();
        boolean resolution = session.require("fullscreenResolution").changed();
        // A resolution selected in windowed mode must be tried on the actual monitor before saving.
        boolean trial = desired || resolution;
        Runnable restore = () -> {
            window.setPreferredFullscreenVideoMode(mode);
            change(window, previous);
        };
        try {
            if (resolution) session.require("fullscreenResolution").publish();
            var errors = new com.mojang.blaze3d.GLFWErrorCapture();
            try (var scope = new com.mojang.blaze3d.GLFWErrorScope(errors)) { change(window, trial); }
            if (errors.firstError() != null) throw new IllegalStateException(errors.firstError().toString());
            if (resolution && monitor != null) {
                var actual = org.lwjgl.glfw.GLFW.glfwGetVideoMode(monitor.monitor());
                var expected = monitor.getPreferredVidMode(window.getPreferredFullscreenVideoMode());
                if (actual == null || actual.width() != expected.getWidth() || actual.height() != expected.getHeight()
                        || actual.refreshRate() != expected.getRefreshRate()) throw new IllegalStateException("Monitor did not accept the selected mode");
            }
            // Do not let an unrelated save serialize a temporary mode.
            window.setPreferredFullscreenVideoMode(mode);
            BooleanSupplier valid = () -> window.isFullscreen() == trial && (!trial || monitor != null && monitor == window.findBestMonitor());
            if (!valid.getAsBoolean()) throw new IllegalStateException("Display mode not available");
            return new DisplayTrial(session.language, clock, restore, valid, keep -> {
                if (!keep || desired != trial) restore.run();
                decision.accept(keep);
            });
        } catch (RuntimeException error) {
            restore.run();
            throw error;
        }
    }

    private static void change(Window window, boolean full) {
        if (window.isFullscreen() != full) {
            window.toggleFullScreen();
            window.updateFullscreenIfChanged();
        } else if (full) window.changeFullscreenVideoMode();
    }

    private DisplayTrial(GraphicsLanguage language, LongSupplier clock, Runnable restore, BooleanSupplier valid, Consumer<Boolean> decision) {
        super(decision::accept, label(language, "displayTitle"), label(language, "displayHint"), label(language, "keep"), label(language, "revert", 15));
        this.language = language;
        this.clock = clock;
        this.deadline = clock.getAsLong() + DURATION;
        this.restore = restore;
        this.valid = valid;
    }

    private static Component label(GraphicsLanguage language, String key, Object... args) {
        return language.local(Component.translatable("mcvulkanrt.ui." + key, args));
    }

    @Override protected void addButtons(net.minecraft.client.gui.layouts.LinearLayout buttons) {
        yesButton = buttons.addChild(net.minecraft.client.gui.components.Button.builder(yesButtonComponent, b -> finish(true)).build());
        noButton = buttons.addChild(net.minecraft.client.gui.components.Button.builder(noButtonComponent, b -> finish(false)).build());
    }
    @Override public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        if (event.isEscape()) { finish(false); return true; }
        return super.keyPressed(event);
    }
    @Override public void onClose() { finish(false); }
    @Override public void tick() {
        super.tick();
        long remaining = deadline - clock.getAsLong();
        if (remaining <= 0 || !valid.getAsBoolean()) finish(false);
        else noButton.setMessage(label(language, "revert", Math.ceilDiv(remaining, 1_000_000_000L)));
    }
    private void finish(boolean accept) {
        if (resolved) return;
        resolved = true;
        callback.accept(accept && deadline - clock.getAsLong() > 0 && valid.getAsBoolean());
    }
    @Override public void removed() {
        if (!resolved) { resolved = true; restore.run(); }
        super.removed();
    }
    void rollback() { restore.run(); }
}
