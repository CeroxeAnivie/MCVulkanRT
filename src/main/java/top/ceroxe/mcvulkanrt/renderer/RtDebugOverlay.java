package top.ceroxe.mcvulkanrt.renderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.FrameEndTimingSnapshot;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;

/** Renderer diagnostics drawn through Minecraft 26.2's official GUI extraction path. */
public final class RtDebugOverlay {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.overlay.fps.enabled";
    public static final String VERBOSE_PROPERTY = "mcvulkanrt.overlay.fps.verbose";

    private static final int BACKGROUND = 0xA0000000;
    private static final int TEXT = 0xFFB6F6FF;
    private static final int X = 4;
    private static final int Y = 4;
    private static final int PAD_X = 3;
    private static final int PAD_Y = 2;
    public static final long DISPLAY_REFRESH_NANOS = 200_000_000L;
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

    public static boolean shouldRefreshDisplay(long nowNanos, long nextRefreshNanos) {
        if (nowNanos < 0L || nextRefreshNanos < 0L) {
            throw new IllegalArgumentException("overlay refresh timestamps must not be negative");
        }
        return nowNanos >= nextRefreshNanos;
    }

    private static String[] buildLines(Minecraft minecraft) {
            RendererDiagnosticSnapshot diagnostics = MCVulkanRT.diagnostics().diagnosticsSnapshot();
            RendererTelemetry.FrameRateSnapshot frameRate = diagnostics.frameRate();
            String displayAverageFps = diagnostics.completedFrameAverageFps();
            RtPresentationBridge.PresentationSummary presentation = diagnostics.presentation();
            FrameEndTimingSnapshot frameEndTiming = diagnostics.frameEndTiming();
            RtCore.RuntimeActivity runtimeActivity = diagnostics.runtimeActivity();
            long replacementFrames = diagnostics.renderReplacementFrames();
            long failClosedFrames = diagnostics.failClosedRenderReplacementFrames();
            long fallbackFrames = diagnostics.vanillaFallbackRenderReplacementFrames();
            long heldFrames = diagnostics.heldRenderReplacementFrames();
            String clientUi = clientUiFragment(minecraft);
            String blockReason = diagnostics.sceneReadiness()
                    .frameDispatchBlockReason(diagnostics.backlog());
            String mode = takeoverMode(
                    RendererCore.renderReplacementEnabled(),
                    replacementFrames,
                    heldFrames,
                    failClosedFrames,
                    presentation.hasPresentedFrame(),
                    runtimeActivity.hasFrameDispatch(),
                    blockReason
            );
            String performanceLine = "MCVulkanRT | MC 200ms " + displayAverageFps + " FPS"
                    + " | current " + frameRate.currentFps() + " FPS"
                    + " | frame " + frameRate.currentFrameMillis() + " ms";
            String takeoverLine = "TAKEOVER: " + mode
                    + " | RT visual 200ms " + presentation.visualFps200ms() + " FPS"
                    + " | RT 1s " + presentation.visualFps1s()
                    + " | low250 " + presentation.visualLow250msFps()
                    + " | stall " + presentation.visualCurrentStallMillis() + " ms"
                    + " (max " + presentation.visualMaxStallMillis() + ")";
            if (Boolean.getBoolean(VERBOSE_PROPERTY)) {
                return new String[]{
                        performanceLine,
                        takeoverLine,
                        "loop 200ms avg " + displayAverageFps
                        + " | loop 250ms low " + diagnostics.completedWindowLowFps()
                        + " | current " + frameRate.currentFps()
                        + " | avg " + frameRate.averageFps()
                        + " | visual unique " + presentation.uniqueVisualPresentations()
                        + " | redraw FPS " + presentation.fps()
                        + " | fallback " + fallbackFrames
                        + " | sceneSkip " + diagnostics.renderReplacementSceneSkips()
                        + " | " + diagnostics.hardwarePressure().overlayFragment()
                        + " | upload " + presentation.lastUploadMillis() + " ms"
                        + " | blit " + presentation.lastBlitMillis() + " ms"
                        + " | " + presentation.extentOverlayFragment(),
                        presentation.timingOverlayFragment()
                        + " | " + frameEndTiming.overlayFragment(),
                        clientLoadFragment(minecraft)
                };
            } else {
                return new String[]{performanceLine, takeoverLine};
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
                /* One native shadow state prepares glyphs once; two text states doubled HUD allocation. */
                graphics.text(minecraft.font, lines[index], X + PAD_X, lineY, TEXT, true);
            }
    }

    private static boolean shouldRender() {
        String configured = System.getProperty(ENABLED_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            return Boolean.parseBoolean(configured);
        }
        // This build is an RT renderer under active validation. Hiding its
        // ownership state by default made incomplete-frame flicker impossible
        // to classify in screenshots; operators may still explicitly opt out.
        return true;
    }

    static String takeoverMode(
            boolean replacementEnabled,
            long replacementFrames,
            long heldFrames,
            long failClosedFrames,
            boolean hasPresentedFrame,
            boolean hasFrameDispatch,
            String blockReason
    ) {
        if (replacementFrames < 0L || heldFrames < 0L || failClosedFrames < 0L) {
            throw new IllegalArgumentException("takeover counters must not be negative");
        }
        String checkedReason = blockReason == null || blockReason.isBlank() ? "unknown" : blockReason;
        if (!replacementEnabled) {
            return "RT OFF";
        }
        if (replacementFrames > 0L) {
            return "RT ACTIVE | hold=" + heldFrames + " | failClosed=" + failClosedFrames
                    + ("ready".equals(checkedReason) ? "" : " | block=" + checkedReason);
        }
        if (hasPresentedFrame) {
            return "RT PRESENT / TAKEOVER WAIT | block=" + checkedReason;
        }
        if (hasFrameDispatch) {
            return "RT TRACE / TAKEOVER WAIT | block=" + checkedReason;
        }
        return "RT WARMUP | block=" + checkedReason;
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
