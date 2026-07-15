package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.List;

/** Verifies renderer-level telemetry formatting, refresh policy, and diagnostic publication. */
public final class FrameTelemetryFormattingSelfTest {
    private FrameTelemetryFormattingSelfTest() {
    }

    public static void main(String[] args) {
        formatsCompletedWindowForHudAndJfr();
        refreshesOverlayAtExactlyFiveHertz();
        publishesVisibleAndDrawableSectionsAsOneImmutableObservation();
        publishesCoherentBridgeEvidenceToDiagnostics();
        exposesEmptyBridgeEvidenceBeforeTheFirstObservedFrame();
        System.out.println("FrameTelemetryFormattingSelfTest passed");
    }

    private static void formatsCompletedWindowForHudAndJfr() {
        require("800.0".equals(RendererTelemetry.fpsString(1_250_000L)),
                "HUD must format the same maximum interval committed to the JFR window");
        require("78.4".equals(RendererTelemetry.fpsString(12_755_000L)),
                "12.755 ms must visibly report 78.4 FPS without average-FPS substitution");
    }

    private static void refreshesOverlayAtExactlyFiveHertz() {
        long refresh = RtDebugOverlay.DISPLAY_REFRESH_NANOS;
        require(refresh == 200_000_000L, "overlay refresh cadence must be exactly 200 ms");
        require(!RtDebugOverlay.shouldRefreshDisplay(refresh - 1L, refresh),
                "overlay must not refresh early");
        require(RtDebugOverlay.shouldRefreshDisplay(refresh, refresh),
                "overlay must refresh at the exact deadline");
    }

    private static void publishesVisibleAndDrawableSectionsAsOneImmutableObservation() {
        SectionKey oldSection = new SectionKey(0, 0, 0);
        SectionKey newSection = new SectionKey(1, 0, 0);
        List<SectionKey> visible = new ArrayList<>(List.of(oldSection));
        RendererCore.RasterSectionObservation first = RendererCore.RasterSectionObservation.capture(
                1L,
                visible,
                List.of(oldSection)
        );
        RendererCore.RasterSectionObservation second = RendererCore.RasterSectionObservation.capture(
                2L,
                List.of(newSection),
                List.of()
        );

        visible.clear();
        require(first.visibleSectionKeys().equals(List.of(oldSection)),
                "published raster observations must not retain mutable bridge lists");
        require(second.revision() == 2L
                        && second.visibleSectionKeys().equals(List.of(newSection))
                        && second.drawableSectionKeys().isEmpty(),
                "a newer visibility observation must retain its own drawable list rather than an older frame's list");
    }

    private static void publishesCoherentBridgeEvidenceToDiagnostics() {
        RendererCore renderer = new RendererCore();
        try {
            RtTakeoverBridgeTelemetry.Snapshot telemetry = new RtTakeoverBridgeTelemetry.Snapshot(
                    41L, 11L, 12L, 13L, 14L, 15L, 16L,
                    1, 2, 3, 4, 5, 6
            );
            RtTakeoverBridgeTelemetry.ResidentWindowSnapshot residentWindow =
                    new RtTakeoverBridgeTelemetry.ResidentWindowSnapshot(
                            31, 20, 11, 4, 2, 7,
                            32, true, 24, 3, -4
                    );
            RtTakeoverBridgeTelemetry.OwnershipSnapshot ownership =
                    new RtTakeoverBridgeTelemetry.OwnershipSnapshot(
                            20, 31, 11, 18, 3, 4, 5, 6, 7, residentWindow,
                            8L, 9L, 10L, 11L, 12L, 13L, 14L, 15L
                    );

            renderer.onObservedBridgeFrame(new RtTakeoverBridgeTelemetry.Publication(telemetry, ownership));
            RendererDiagnosticSnapshot diagnostics = renderer.diagnosticsSnapshot();

            require(diagnostics.bridgeTelemetry() == telemetry,
                    "diagnostics must retain the exact bridge telemetry snapshot that was published");
            require(diagnostics.bridgeOwnership() == ownership,
                    "diagnostics must retain the exact bridge ownership snapshot that was published");
        } finally {
            renderer.close();
        }
    }

    private static void exposesEmptyBridgeEvidenceBeforeTheFirstObservedFrame() {
        RendererCore renderer = new RendererCore();
        try {
            RendererDiagnosticSnapshot diagnostics = renderer.diagnosticsSnapshot();

            require(diagnostics.bridgeTelemetry().equals(RtTakeoverBridgeTelemetry.Snapshot.empty()),
                    "bootstrap diagnostics must expose neutral bridge telemetry instead of null");
            require(diagnostics.bridgeOwnership().equals(RtTakeoverBridgeTelemetry.OwnershipSnapshot.empty()),
                    "bootstrap diagnostics must expose neutral bridge ownership instead of null");
        } finally {
            renderer.close();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
