package top.ceroxe.mcvulkanrt.renderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.HardwarePressureMonitor;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.FrameEndTimingSnapshot;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;

/**
 * Temporary in-game diagnostics drawn through Minecraft 26.2's GUI extraction
 * path. Keeping this inside the official HUD pipeline avoids a second window or
 * direct framebuffer writes while RT presentation is still CPU-readback based.
 */
public final class RtDebugOverlay {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.overlay.fps.enabled";
    public static final String VERBOSE_PROPERTY = "mcvulkanrt.overlay.fps.verbose";

    private static final int BACKGROUND = 0xA0000000;
    private static final int TEXT = 0xFFB6F6FF;
    private static final int TEXT_SHADOW = 0xFF001018;
    private static final int X = 4;
    private static final int Y = 4;
    private static final int PAD_X = 3;
    private static final int PAD_Y = 2;
    static final long DISPLAY_REFRESH_NANOS = 200_000_000L;
    private static volatile long nextDisplayRefreshNanos;
    private static volatile String[] cachedLines = new String[0];

    private RtDebugOverlay() {
    }

    public static void extract(GuiGraphicsExtractor graphics) {
        if (!shouldRender()) {
            return;
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            long now = System.nanoTime();
            String[] lines = cachedLines;
            if (lines.length == 0 || shouldRefreshDisplay(now, nextDisplayRefreshNanos)) {
                lines = buildLines(minecraft);
                cachedLines = lines;
                nextDisplayRefreshNanos = now + DISPLAY_REFRESH_NANOS;
            }
            drawLines(graphics, minecraft, lines);
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("rt debug overlay extraction failed", ex);
        }
    }

    static boolean shouldRefreshDisplay(long nowNanos, long nextRefreshNanos) {
        if (nowNanos < 0L || nextRefreshNanos < 0L) {
            throw new IllegalArgumentException("overlay refresh timestamps must not be negative");
        }
        return nowNanos >= nextRefreshNanos;
    }

    private static String[] buildLines(Minecraft minecraft) {
            RendererTelemetry telemetry = MCVulkanRT.renderer().telemetry();
            RendererTelemetry.FrameRateSnapshot frameRate = telemetry.frameRateSnapshot();
            String displayAverageFps = telemetry.overlayCompletedFrameAverageFps();
            HardwarePressureMonitor.Snapshot pressure =
                    MCVulkanRT.renderer().telemetry().hardwarePressureSnapshot();
            RtPresentationBridge.PresentationSummary presentation = MCVulkanRT.renderer().presentationBridge().summary();
            FrameEndTimingSnapshot frameEndTiming = MCVulkanRT.renderer().frameEndTimingSnapshot();
            RtCore.RuntimeActivity runtimeActivity = MCVulkanRT.renderer().rtCore().runtimeActivity();
            long replacementFrames = MCVulkanRT.renderer().renderReplacementFrames();
            long failClosedFrames = MCVulkanRT.renderer().failClosedRenderReplacementFrames();
            long fallbackFrames = MCVulkanRT.renderer().vanillaFallbackRenderReplacementFrames();
            long heldFrames = MCVulkanRT.renderer().heldRenderReplacementFrames();
            String clientUi = clientUiFragment(minecraft);
            String mode = replacementFrames > 0L
                    ? "RT ACTIVE"
                    : (fallbackFrames > 0L
                    ? "RT WARMUP"
                    : (presentation.hasPresentedFrame()
                    ? "RT PRESENT"
                    : (runtimeActivity.hasFrameDispatch() ? "RT TRACE" : "RT WARMUP")));
            String line = "MCVulkanRT " + displayAverageFps + " FPS"
                    + " | " + mode
                    + " | repl " + replacementFrames
                    + "/" + presentation.blits()
                    + " | fallback " + fallbackFrames
                    + " | closed " + failClosedFrames
                    + " | hold " + heldFrames
                    + " | skip " + MCVulkanRT.renderer().renderReplacementSceneSkips()
                    + " | ui " + clientUi
                    + " | " + frameRate.currentFrameMillis() + " ms";
            if (Boolean.getBoolean(VERBOSE_PROPERTY)) {
                return new String[]{
                        line,
                        "200ms avg " + displayAverageFps
                        + " | 250ms low " + telemetry.consumeOverlayWindowLowFps()
                        + " | current " + frameRate.currentFps()
                        + " | avg " + frameRate.averageFps()
                        + " | " + pressure.overlayFragment()
                        + " | upload " + presentation.lastUploadMillis() + " ms"
                        + " | blit " + presentation.lastBlitMillis() + " ms"
                        + " | " + presentation.extentOverlayFragment(),
                        presentation.timingOverlayFragment()
                        + " | " + frameEndTiming.overlayFragment(),
                        clientLoadFragment(minecraft)
                };
            } else {
                return new String[]{line};
            }
    }

    private static void drawLines(GuiGraphicsExtractor graphics, Minecraft minecraft, String[] lines) {
            int width = 0;
            for (String overlayLine : lines) {
                width = Math.max(width, minecraft.font.width(overlayLine));
            }
            width += PAD_X * 2;
            int lineStep = minecraft.font.lineHeight + 1;
            int height = minecraft.font.lineHeight * lines.length + Math.max(0, lines.length - 1) + PAD_Y * 2;
            graphics.nextStratum();
            graphics.fill(X, Y, X + width, Y + height, BACKGROUND);
            for (int index = 0; index < lines.length; index++) {
                int lineY = Y + PAD_Y + index * lineStep;
                graphics.text(minecraft.font, lines[index], X + PAD_X + 1, lineY + 1, TEXT_SHADOW, false);
                graphics.text(minecraft.font, lines[index], X + PAD_X, lineY, TEXT, false);
            }
    }

    private static boolean shouldRender() {
        String configured = System.getProperty(ENABLED_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            return Boolean.parseBoolean(configured);
        }
        return RtPresentationBridge.enabled()
                || RendererCore.renderReplacementEnabled();
    }

    private static String clientUiFragment(Minecraft minecraft) {
        if (minecraft == null || minecraft.gui == null) {
            return "mc?";
        }
        return simpleName(minecraft.gui.screen()) + "/" + simpleName(minecraft.gui.overlay());
    }

    private static String clientLoadFragment(Minecraft minecraft) {
        if (minecraft == null) {
            return "client unavailable";
        }
        boolean sectionsRendered = minecraft.levelRenderer != null && minecraft.levelRenderer.hasRenderedAllSections();
        return "client loadDone=" + minecraft.isGameLoadFinished()
                + " | level=" + (minecraft.level != null)
                + " | player=" + (minecraft.player != null)
                + " | allSections=" + sectionsRendered
                + " | ui " + clientUiFragment(minecraft);
    }

    private static String simpleName(Object value) {
        return value == null ? "-" : value.getClass().getSimpleName();
    }
}
