package top.ceroxe.mcvulkanrt.diagnostics;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Smoke-only screenshot trigger that uses Minecraft's own framebuffer capture
 * path. External desktop screenshots are useful, but this gives the harness a
 * deterministic PNG of the same main render target the game would capture for
 * F2, without injecting input into the user's window.
 */
public final class SmokeScreenshotCapture {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.smokeScreenshot.enabled";
    public static final String FILENAME_PROPERTY = "mcvulkanrt.smokeScreenshot.filename";
    public static final String MIN_WORLD_FRAMES_PROPERTY = "mcvulkanrt.smokeScreenshot.minWorldFrames";
    public static final String MAX_WAIT_WORLD_FRAMES_PROPERTY = "mcvulkanrt.smokeScreenshot.maxWaitWorldFrames";

    private static final String DEFAULT_FILENAME = "mcvulkanrt-smoke.png";
    private static final int DEFAULT_MIN_WORLD_FRAMES = 90;
    private static final int DEFAULT_MAX_WAIT_WORLD_FRAMES = 600;

    private static final AtomicLong worldFrames = new AtomicLong();
    private static final AtomicBoolean requested = new AtomicBoolean();
    private static final AtomicBoolean failureLogged = new AtomicBoolean();

    private SmokeScreenshotCapture() {
    }

    public static void afterRenderFrame(Minecraft minecraft) {
        if (!Boolean.getBoolean(ENABLED_PROPERTY) || requested.get()) {
            return;
        }
        if (!worldReady(minecraft)) {
            worldFrames.set(0L);
            return;
        }

        long frames = worldFrames.incrementAndGet();
        boolean renderedAllSections = renderedAllSections(minecraft);
        if (!captureWindowReached(frames, renderedAllSections)) {
            return;
        }
        RenderTarget target = minecraft.gameRenderer.mainRenderTarget();
        if (target == null || target.width <= 0 || target.height <= 0) {
            return;
        }
        if (!requested.compareAndSet(false, true)) {
            return;
        }

        Path screenshotPath = screenshotPath(minecraft);
        MCVulkanRT.LOGGER.info(
                "mcvulkanrt smoke screenshot requested: path={}, worldFrames={}, renderedAllSections={}, screen=none, overlay=none, target={}x{}",
                screenshotPath,
                frames,
                renderedAllSections,
                target.width,
                target.height
        );
        try {
            Screenshot.takeScreenshot(target, image -> writeScreenshot(screenshotPath, image));
        } catch (RuntimeException | LinkageError ex) {
            if (failureLogged.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.warn("mcvulkanrt smoke screenshot capture failed: path={}", screenshotPath, ex);
            }
        }
    }

    static String screenshotFilename() {
        String configured = System.getProperty(FILENAME_PROPERTY, DEFAULT_FILENAME);
        String trimmed = configured == null ? "" : configured.trim();
        if (trimmed.isEmpty()) {
            trimmed = DEFAULT_FILENAME;
        }
        String sanitized = trimmed.replace('\\', '_').replace('/', '_');
        return sanitized.toLowerCase(Locale.ROOT).endsWith(".png") ? sanitized : sanitized + ".png";
    }

    private static boolean worldReady(Minecraft minecraft) {
        return minecraft != null
                && minecraft.isGameLoadFinished()
                && minecraft.level != null
                && minecraft.player != null
                && minecraft.gameRenderer != null
                && minecraft.gui != null
                && minecraft.gui.screen() == null
                && minecraft.gui.overlay() == null;
    }

    private static boolean captureWindowReached(long frames, boolean renderedAllSections) {
        int minFrames = positiveIntProperty(MIN_WORLD_FRAMES_PROPERTY, DEFAULT_MIN_WORLD_FRAMES);
        if (frames < minFrames) {
            return false;
        }
        int maxWaitFrames = positiveIntProperty(MAX_WAIT_WORLD_FRAMES_PROPERTY, DEFAULT_MAX_WAIT_WORLD_FRAMES);
        return renderedAllSections || frames >= Math.max(minFrames, maxWaitFrames);
    }

    private static boolean renderedAllSections(Minecraft minecraft) {
        return minecraft.levelRenderer != null && minecraft.levelRenderer.hasRenderedAllSections();
    }

    private static Path screenshotPath(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath()
                .resolve(Screenshot.SCREENSHOT_DIR)
                .resolve(screenshotFilename())
                .toAbsolutePath()
                .normalize();
    }

    private static void writeScreenshot(Path screenshotPath, NativeImage image) {
        try (image) {
            Files.createDirectories(screenshotPath.getParent());
            image.writeToFile(screenshotPath);
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke screenshot saved: path={}, size={}x{}",
                    screenshotPath,
                    image.getWidth(),
                    image.getHeight()
            );
        } catch (IOException | RuntimeException ex) {
            if (failureLogged.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.warn("mcvulkanrt smoke screenshot write failed: path={}", screenshotPath, ex);
            }
        }
    }

    private static int positiveIntProperty(String property, int defaultValue) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
