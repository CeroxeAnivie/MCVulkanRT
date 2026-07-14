package top.ceroxe.mcvulkanrt.renderer;

/** Verifies the independent trailing-average HUD and slowest-frame JFR contracts. */
public final class FrameLowFpsWindowSelfTest {
    private FrameLowFpsWindowSelfTest() {
    }

    public static void main(String[] args) {
        closesOnlyAtQuarterSecondBoundary();
        selectsLargestIntervalAndMatchingFrameEvidence();
        startsAFreshWindowAfterClose();
        marksOnlyStrictWindowMaximumCandidates();
        formatsCompletedWindowForHudAndJfr();
        averagesOnlyFramesCompletedInsideTrailingWindow();
        growsTrailingWindowWithoutDroppingSamples();
        refreshesOverlayAtExactlyFiveHertz();
        System.out.println("FrameLowFpsWindowSelfTest passed");
    }

    private static void closesOnlyAtQuarterSecondBoundary() {
        MinecraftRenderFrameTiming.LowFpsWindow window = new MinecraftRenderFrameTiming.LowFpsWindow();
        MinecraftRenderFrameTiming.FrameSummary frame = frame(1L, 700_000L);
        require(window.observe(1_000_000_000L, 700_000L, frame).completedWindow() == null,
                "the first sample must open, not close, the quarter-second window");
        require(window.observe(1_249_999_999L, 800_000L, frame).completedWindow() == null,
                "a window must not refresh before 250 ms");
        MinecraftRenderFrameTiming.LowFpsWindowSnapshot closed =
                window.observe(1_250_000_000L, 900_000L, frame).completedWindow();
        require(closed != null && closed.windowNanos() == 250_000_000L,
                "a window must refresh at exactly 250 ms");
    }

    private static void selectsLargestIntervalAndMatchingFrameEvidence() {
        MinecraftRenderFrameTiming.LowFpsWindow window = new MinecraftRenderFrameTiming.LowFpsWindow();
        MinecraftRenderFrameTiming.FrameSummary fast = frame(10L, 600_000L);
        MinecraftRenderFrameTiming.FrameSummary slow = frame(11L, 850_000L);
        window.observe(2_000_000_000L, 600_000L, fast);
        window.observe(2_100_000_000L, 1_250_000L, slow);
        MinecraftRenderFrameTiming.LowFpsWindowSnapshot closed =
                window.observe(2_250_000_000L, 800_000L, fast).completedWindow();
        require(closed != null, "the acceptance window must close");
        require(closed.maxIntervalNanos() == 1_250_000L,
                "low FPS must use the largest frame interval, not an average");
        require(Math.abs(closed.lowFps() - 800.0D) < 0.0001D,
                "1.25 ms must report 800 FPS");
        require(closed.slowestPreviousFrame().frameSequence() == 11L,
                "the slowest interval must retain its matching previous-frame stages");
        require(closed.outsideFrameNanos() == 400_000L,
                "the window must separate frame-body time from the unsampled interval remainder");
    }

    private static void startsAFreshWindowAfterClose() {
        MinecraftRenderFrameTiming.LowFpsWindow window = new MinecraftRenderFrameTiming.LowFpsWindow();
        MinecraftRenderFrameTiming.FrameSummary oldSlow = frame(20L, 2_000_000L);
        MinecraftRenderFrameTiming.FrameSummary newFast = frame(21L, 500_000L);
        window.observe(3_000_000_000L, 2_000_000L, oldSlow);
        require(window.observe(3_250_000_000L, 1_500_000L, oldSlow).completedWindow() != null,
                "first window must close");
        require(window.observe(3_499_999_999L, 500_000L, newFast).completedWindow() == null,
                "new window must retain its own quarter-second boundary");
        MinecraftRenderFrameTiming.LowFpsWindowSnapshot next =
                window.observe(3_500_000_000L, 600_000L, newFast).completedWindow();
        require(next != null && next.maxIntervalNanos() == 600_000L,
                "closed-window samples must not leak into the next low-FPS window");
    }

    private static void marksOnlyStrictWindowMaximumCandidates() {
        MinecraftRenderFrameTiming.LowFpsWindow window = new MinecraftRenderFrameTiming.LowFpsWindow();
        MinecraftRenderFrameTiming.FrameSummary frame = frame(30L, 500_000L);
        require(window.observe(4_000_000_000L, 700_000L, frame).newMaximum(),
                "the first positive interval must establish a candidate");
        require(!window.observe(4_050_000_000L, 700_000L, frame).newMaximum(),
                "an equal interval must not emit duplicate candidate evidence");
        require(!window.observe(4_100_000_000L, 600_000L, frame).newMaximum(),
                "a faster interval must not emit candidate evidence");
        require(window.observe(4_150_000_000L, 900_000L, frame).newMaximum(),
                "a strict maximum increase must emit candidate evidence");
        require(window.observe(4_250_000_000L, 1_000_000L, frame).completedWindow() != null,
                "the candidate contract must not change the quarter-second close");
        require(window.observe(4_300_000_000L, 400_000L, frame).newMaximum(),
                "a closed window must reset candidate comparison state");
    }

    private static void formatsCompletedWindowForHudAndJfr() {
        require("800.0".equals(RendererTelemetry.fpsString(1_250_000L)),
                "HUD must format the same maximum interval committed to the JFR window");
        require("78.4".equals(RendererTelemetry.fpsString(12_755_000L)),
                "12.755 ms must visibly report 78.4 FPS without average-FPS substitution");
    }

    private static void averagesOnlyFramesCompletedInsideTrailingWindow() {
        MinecraftRenderFrameTiming.CompletedFrameRateWindow window =
                new MinecraftRenderFrameTiming.CompletedFrameRateWindow();
        require(window.observe(1_000_000_000L) == 0L, "the first completion has no frame interval");
        require(window.observe(1_001_000_000L) == 1_000_000L, "one completed 1 ms frame must report 1000 FPS");
        require(window.observe(1_003_000_000L) == 1_500_000L,
                "the trailing average must use all completed frame intervals");
        require(window.observe(1_202_000_000L) == 100_500_000L,
                "the 200 ms boundary must evict only intervals whose completion left the window");
        require(window.size() == 2, "exactly two recent completion intervals must remain");
    }

    private static void growsTrailingWindowWithoutDroppingSamples() {
        MinecraftRenderFrameTiming.CompletedFrameRateWindow window =
                new MinecraftRenderFrameTiming.CompletedFrameRateWindow();
        long now = 2_000_000_000L;
        window.observe(now);
        for (int frame = 0; frame < 1_024; frame++) {
            now += 100_000L;
            require(window.observe(now) == 100_000L, "a stable 0.1 ms stream must retain its average");
        }
        require(window.size() == 1_024, "the trailing ring must grow instead of discarding in-window frames");
    }

    private static void refreshesOverlayAtExactlyFiveHertz() {
        long refresh = RtDebugOverlay.DISPLAY_REFRESH_NANOS;
        require(refresh == 200_000_000L, "overlay refresh cadence must be exactly 200 ms");
        require(!RtDebugOverlay.shouldRefreshDisplay(refresh - 1L, refresh),
                "overlay must not refresh early");
        require(RtDebugOverlay.shouldRefreshDisplay(refresh, refresh),
                "overlay must refresh at the exact deadline");
    }

    private static MinecraftRenderFrameTiming.FrameSummary frame(long sequence, long totalNanos) {
        return new MinecraftRenderFrameTiming.FrameSummary(
                sequence,
                totalNanos,
                totalNanos,
                new long[MinecraftRenderFrameTiming.Stage.values().length],
                true
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
