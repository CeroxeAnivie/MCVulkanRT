package top.ceroxe.mcvulkanrt.diagnostics;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RtPresentationBridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
    public static final String CAPTURE_COUNT_PROPERTY = "mcvulkanrt.smokeScreenshot.captureCount";
    public static final String CAPTURE_INTERVAL_MILLIS_PROPERTY =
            "mcvulkanrt.smokeScreenshot.captureIntervalMillis";
    public static final String REQUIRE_RT_SHARED_FRESHNESS_PROPERTY =
            "mcvulkanrt.smokeScreenshot.requireRtSharedFreshness";
    public static final String MAX_RT_SHARED_LAG_PROPERTY = "mcvulkanrt.smokeScreenshot.maxRtSharedLag";

    private static final String DEFAULT_FILENAME = "mcvulkanrt-smoke.png";
    private static final int DEFAULT_MIN_WORLD_FRAMES = 90;
    private static final int DEFAULT_MAX_WAIT_WORLD_FRAMES = 600;
    private static final int DEFAULT_CAPTURE_COUNT = 1;
    private static final int DEFAULT_CAPTURE_INTERVAL_MILLIS = 1_000;

    private static final AtomicLong worldFrames = new AtomicLong();
    private static final AtomicBoolean requested = new AtomicBoolean();
    private static final AtomicBoolean captureInFlight = new AtomicBoolean();
    private static final AtomicInteger completedCaptures = new AtomicInteger();
    private static final AtomicLong lastCaptureNanos = new AtomicLong();
    private static final AtomicBoolean failureLogged = new AtomicBoolean();

    private SmokeScreenshotCapture() {
    }

    public static void afterRenderFrame(Minecraft minecraft) {
        if (!Boolean.getBoolean(ENABLED_PROPERTY) || requested.get() || captureInFlight.get()) {
            return;
        }
        if (!worldReady(minecraft)) {
            if (completedCaptures.get() == 0) {
                worldFrames.set(0L);
            }
            return;
        }
        if (!SmokeCameraPoseController.dynamicTrajectoryReady()) {
            worldFrames.set(0L);
            return;
        }

        long frames = worldFrames.incrementAndGet();
        boolean renderedAllSections = renderedAllSections(minecraft);
        RtSharedFreshness rtSharedFreshness = rtSharedFreshness();
        int captureCount = positiveIntProperty(CAPTURE_COUNT_PROPERTY, DEFAULT_CAPTURE_COUNT);
        int captureIndex = completedCaptures.get() + 1;
        if (!captureWindowReached(
                frames,
                renderedAllSections,
                rtSharedFreshness.ready(),
                captureIndex,
                lastCaptureNanos.get(),
                System.nanoTime(),
                positiveIntProperty(CAPTURE_INTERVAL_MILLIS_PROPERTY, DEFAULT_CAPTURE_INTERVAL_MILLIS)
        )) {
            return;
        }
        RenderTarget target = minecraft.gameRenderer.mainRenderTarget();
        if (target == null || target.width <= 0 || target.height <= 0) {
            return;
        }
        if (!captureInFlight.compareAndSet(false, true)) {
            return;
        }

        Path screenshotPath = screenshotPath(minecraft, captureIndex, captureCount);
        MCVulkanRT.LOGGER.info(
                "mcvulkanrt smoke screenshot requested: path={}, capture={}/{}, worldFrames={}, "
                        + "renderedAllSections={}, {}, screen=none, overlay=none, target={}x{}",
                screenshotPath,
                captureIndex,
                captureCount,
                frames,
                renderedAllSections,
                rtSharedFreshness.asLogFragment(),
                target.width,
                target.height
        );
        try {
            Screenshot.takeScreenshot(
                    target,
                    image -> writeScreenshot(screenshotPath, image, captureIndex, captureCount)
            );
        } catch (RuntimeException | LinkageError ex) {
            captureInFlight.set(false);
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

    static boolean screenshotRequested() {
        return requested.get();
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

    private static boolean captureWindowReached(
            long frames,
            boolean renderedAllSections,
            boolean rtSharedFresh,
            int captureIndex,
            long lastCaptureNanos,
            long nowNanos,
            int captureIntervalMillis
    ) {
        if (!rtSharedFresh) {
            return false;
        }
        if (captureIndex > 1) {
            long intervalNanos = captureIntervalMillis * 1_000_000L;
            return lastCaptureNanos > 0L && nowNanos - lastCaptureNanos >= intervalNanos;
        }
        int minFrames = positiveIntProperty(MIN_WORLD_FRAMES_PROPERTY, DEFAULT_MIN_WORLD_FRAMES);
        if (frames < minFrames) {
            return false;
        }
        int maxWaitFrames = positiveIntProperty(MAX_WAIT_WORLD_FRAMES_PROPERTY, DEFAULT_MAX_WAIT_WORLD_FRAMES);
        return renderedAllSections || frames >= Math.max(minFrames, maxWaitFrames);
    }

    private static RtSharedFreshness rtSharedFreshness() {
        boolean renderReplacementEnabled = RendererCore.renderReplacementEnabled();
        boolean requireFreshness = Boolean.parseBoolean(
                System.getProperty(REQUIRE_RT_SHARED_FRESHNESS_PROPERTY, Boolean.toString(renderReplacementEnabled))
        );
        RtPresentationBridge.PresentationSummary presentation = MCVulkanRT.renderer().presentationBridge().summary();
        return rtSharedFreshness(
                renderReplacementEnabled,
                requireFreshness,
                MCVulkanRT.renderer().renderReplacementFrames(),
                presentation.lastSharedSequence(),
                presentation.lastExpectedFrameStateSequence(),
                positiveLongProperty(MAX_RT_SHARED_LAG_PROPERTY, RtPresentationBridge.MAX_SHARED_FRAME_SEQUENCE_LAG)
        );
    }

    static RtSharedFreshness rtSharedFreshness(
            boolean renderReplacementEnabled,
            boolean requireFreshness,
            long renderReplacementFrames,
            long sharedSequence,
            long expectedFrameStateSequence,
            long maxLag
    ) {
        if (maxLag < 0L) {
            throw new IllegalArgumentException("maxLag must not be negative");
        }
        if (!renderReplacementEnabled) {
            return RtSharedFreshness.ready(
                    "rtReplacementDisabled",
                    sharedSequence,
                    expectedFrameStateSequence,
                    maxLag
            );
        }
        if (!requireFreshness) {
            return RtSharedFreshness.ready(
                    "rtSharedFreshnessDisabled",
                    sharedSequence,
                    expectedFrameStateSequence,
                    maxLag
            );
        }
        if (renderReplacementFrames <= 0L) {
            return RtSharedFreshness.waiting(
                    "rtReplacementNotPresented",
                    sharedSequence,
                    expectedFrameStateSequence,
                    maxLag
            );
        }
        if (sharedSequence < 0L) {
            return RtSharedFreshness.waiting("missingSharedFrame", sharedSequence, expectedFrameStateSequence, maxLag);
        }
        if (expectedFrameStateSequence < 0L) {
            return RtSharedFreshness.waiting(
                    "missingExpectedFrameState",
                    sharedSequence,
                    expectedFrameStateSequence,
                    maxLag
            );
        }
        if (sharedSequence > expectedFrameStateSequence) {
            return RtSharedFreshness.waiting("futureSharedFrame", sharedSequence, expectedFrameStateSequence, maxLag);
        }
        long lag = expectedFrameStateSequence - sharedSequence;
        if (lag > maxLag) {
            return RtSharedFreshness.waiting("rtSharedLagTooHigh", sharedSequence, expectedFrameStateSequence, maxLag);
        }
        return RtSharedFreshness.ready("rtSharedFresh", sharedSequence, expectedFrameStateSequence, maxLag);
    }

    private static boolean renderedAllSections(Minecraft minecraft) {
        return minecraft.levelRenderer != null && minecraft.levelRenderer.hasRenderedAllSections();
    }

    private static Path screenshotPath(Minecraft minecraft, int captureIndex, int captureCount) {
        return minecraft.gameDirectory.toPath()
                .resolve(Screenshot.SCREENSHOT_DIR)
                .resolve(sequenceScreenshotFilename(screenshotFilename(), captureIndex, captureCount))
                .toAbsolutePath()
                .normalize();
    }

    static String sequenceScreenshotFilename(String filename, int captureIndex, int captureCount) {
        Objects.requireNonNull(filename, "filename");
        if (captureCount <= 0 || captureIndex <= 0 || captureIndex > captureCount) {
            throw new IllegalArgumentException("invalid smoke screenshot sequence index");
        }
        if (captureCount == 1 || captureIndex == captureCount) {
            return filename;
        }
        int extensionIndex = filename.toLowerCase(Locale.ROOT).lastIndexOf(".png");
        String stem = extensionIndex >= 0 ? filename.substring(0, extensionIndex) : filename;
        return String.format(Locale.ROOT, "%s-%02d-of-%02d.png", stem, captureIndex, captureCount);
    }

    private static void writeScreenshot(Path screenshotPath, NativeImage image, int captureIndex, int captureCount) {
        try (image) {
            Files.createDirectories(screenshotPath.getParent());
            image.writeToFile(screenshotPath);
            completedCaptures.set(captureIndex);
            lastCaptureNanos.set(System.nanoTime());
            if (captureIndex == captureCount) {
                requested.set(true);
                MCVulkanRT.LOGGER.info(
                        "mcvulkanrt smoke screenshot saved: path={}, capture={}/{}, size={}x{}",
                        screenshotPath,
                        captureIndex,
                        captureCount,
                        image.getWidth(),
                        image.getHeight()
                );
            } else {
                MCVulkanRT.LOGGER.info(
                        "mcvulkanrt smoke screenshot sample saved: path={}, capture={}/{}, size={}x{}",
                        screenshotPath,
                        captureIndex,
                        captureCount,
                        image.getWidth(),
                        image.getHeight()
                );
            }
        } catch (IOException | RuntimeException ex) {
            if (failureLogged.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.warn("mcvulkanrt smoke screenshot write failed: path={}", screenshotPath, ex);
            }
        } finally {
            captureInFlight.set(false);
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

    private static long positiveLongProperty(String property, long defaultValue) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed >= 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    record RtSharedFreshness(
            boolean ready,
            String reason,
            long sharedSequence,
            long expectedFrameStateSequence,
            long lag,
            long maxLag
    ) {
        RtSharedFreshness {
            reason = Objects.requireNonNull(reason, "reason");
            if (lag < -1L) {
                throw new IllegalArgumentException("lag must be -1 or greater");
            }
            if (maxLag < 0L) {
                throw new IllegalArgumentException("maxLag must not be negative");
            }
        }

        static RtSharedFreshness ready(
                String reason,
                long sharedSequence,
                long expectedFrameStateSequence,
                long maxLag
        ) {
            return new RtSharedFreshness(
                    true,
                    reason,
                    sharedSequence,
                    expectedFrameStateSequence,
                    lag(sharedSequence, expectedFrameStateSequence),
                    maxLag
            );
        }

        static RtSharedFreshness waiting(
                String reason,
                long sharedSequence,
                long expectedFrameStateSequence,
                long maxLag
        ) {
            return new RtSharedFreshness(
                    false,
                    reason,
                    sharedSequence,
                    expectedFrameStateSequence,
                    lag(sharedSequence, expectedFrameStateSequence),
                    maxLag
            );
        }

        String asLogFragment() {
            return "rtSharedFreshness{ready=" + ready
                    + ", reason=" + reason
                    + ", sharedSeq=" + sharedSequence
                    + ", expectedSeq=" + expectedFrameStateSequence
                    + ", lag=" + lag
                    + ", maxLag=" + maxLag
                    + "}";
        }

        private static long lag(long sharedSequence, long expectedFrameStateSequence) {
            if (sharedSequence < 0L || expectedFrameStateSequence < 0L || sharedSequence > expectedFrameStateSequence) {
                return -1L;
            }
            return expectedFrameStateSequence - sharedSequence;
        }
    }
}
