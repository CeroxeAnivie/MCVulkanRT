package top.ceroxe.mcvulkanrt.diagnostics;

public final class SmokeScreenshotCaptureSelfTest {
    private SmokeScreenshotCaptureSelfTest() {
    }

    public static void main(String[] args) {
        sanitizesSmokeScreenshotFilename();
        appendsPngExtensionForHarnessArtifacts();
        waitsForFreshRtSharedFrameWhenReplacementIsEnabled();
        ignoresRtFreshnessWhenReplacementIsDisabled();
        rejectsImpossibleFutureSharedFrame();
        namesIntermediateSequenceCapturesWithoutMovingTheFinalArtifact();
        System.out.println("SmokeScreenshotCaptureSelfTest passed");
    }

    private static void sanitizesSmokeScreenshotFilename() {
        String previous = System.getProperty(SmokeScreenshotCapture.FILENAME_PROPERTY);
        try {
            System.setProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, "..\\bad/name");
            require(
                    ".._bad_name.png".equals(SmokeScreenshotCapture.screenshotFilename()),
                    "smoke screenshot filename must stay inside Minecraft's screenshots directory"
            );
        } finally {
            restoreProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, previous);
        }
    }

    private static void appendsPngExtensionForHarnessArtifacts() {
        String previous = System.getProperty(SmokeScreenshotCapture.FILENAME_PROPERTY);
        try {
            System.setProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, "mcvulkanrt-smoke");
            require(
                    "mcvulkanrt-smoke.png".equals(SmokeScreenshotCapture.screenshotFilename()),
                    "smoke screenshot filename must be a PNG artifact"
            );
        } finally {
            restoreProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, previous);
        }
    }

    private static void waitsForFreshRtSharedFrameWhenReplacementIsEnabled() {
        SmokeScreenshotCapture.RtSharedFreshness notPresented = SmokeScreenshotCapture.rtSharedFreshness(
                true,
                true,
                0L,
                120L,
                124L,
                12L
        );
        require(!notPresented.ready(), "RT replacement smoke capture must wait until a frame was actually presented");
        require(
                "rtReplacementNotPresented".equals(notPresented.reason()),
                "missing replacement presentation reason mismatch"
        );

        SmokeScreenshotCapture.RtSharedFreshness stale = SmokeScreenshotCapture.rtSharedFreshness(
                true,
                true,
                1L,
                124L,
                180L,
                12L
        );
        require(!stale.ready(), "RT replacement smoke capture must reject badly lagged shared frames");
        require("rtSharedLagTooHigh".equals(stale.reason()), "stale shared frame reason mismatch");
        require(stale.lag() == 56L, "stale shared frame lag should be measured");

        SmokeScreenshotCapture.RtSharedFreshness fresh = SmokeScreenshotCapture.rtSharedFreshness(
                true,
                true,
                1L,
                168L,
                180L,
                12L
        );
        require(fresh.ready(), "RT replacement smoke capture should accept shared frames at the lag boundary");
        require("rtSharedFresh".equals(fresh.reason()), "fresh shared frame reason mismatch");
    }

    private static void ignoresRtFreshnessWhenReplacementIsDisabled() {
        SmokeScreenshotCapture.RtSharedFreshness freshness = SmokeScreenshotCapture.rtSharedFreshness(
                false,
                true,
                0L,
                -1L,
                -1L,
                12L
        );
        require(freshness.ready(), "vanilla baseline smoke screenshots must not require RT shared frames");
        require("rtReplacementDisabled".equals(freshness.reason()), "baseline freshness reason mismatch");
    }

    private static void rejectsImpossibleFutureSharedFrame() {
        SmokeScreenshotCapture.RtSharedFreshness freshness = SmokeScreenshotCapture.rtSharedFreshness(
                true,
                true,
                1L,
                181L,
                180L,
                12L
        );
        require(!freshness.ready(), "future shared frame sequencing must be rejected");
        require("futureSharedFrame".equals(freshness.reason()), "future shared frame reason mismatch");
    }

    private static void namesIntermediateSequenceCapturesWithoutMovingTheFinalArtifact() {
        require(
                "view-01-of-04.png".equals(
                        SmokeScreenshotCapture.sequenceScreenshotFilename("view.png", 1, 4)
                ),
                "intermediate smoke captures must retain their sequence identity"
        );
        require(
                "view.png".equals(SmokeScreenshotCapture.sequenceScreenshotFilename("view.png", 4, 4)),
                "the final capture must preserve the harness-requested artifact path"
        );
        require(
                "view.png".equals(SmokeScreenshotCapture.sequenceScreenshotFilename("view.png", 1, 1)),
                "single smoke captures must preserve their legacy artifact path"
        );
        expectFailure(() -> SmokeScreenshotCapture.sequenceScreenshotFilename("view.png", 0, 4));
        expectFailure(() -> SmokeScreenshotCapture.sequenceScreenshotFilename("view.png", 5, 4));
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected failure");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
