package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundSectionEpoch;
import top.ceroxe.mcvulkanrt.renderer.presentation.VisualPresentedFrameRate;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Verifies renderer-level telemetry formatting, refresh policy, and diagnostic publication. */
public final class FrameTelemetryFormattingSelfTest {
    private FrameTelemetryFormattingSelfTest() {
    }

    public static void main(String[] args) {
        formatsCompletedWindowForHudAndJfr();
        refreshesOverlayAtExactlyFiveHertz();
        formatsUnambiguousTakeoverStates();
        measuresOnlyUniqueSuccessfulVisualPresentations();
        publishesVisibleAndDrawableSectionsAsOneImmutableObservation();
        preservesPackedVisibilityIdentityAcrossFacadeCoreAndForeground();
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

    private static void formatsUnambiguousTakeoverStates() {
        require("RT OFF".equals(RtDebugOverlay.takeoverMode(
                        false, 0L, 0L, 0L, false, false, "worldTlasNotReady")),
                "disabled replacement must never be presented as warmup or takeover");
        require("RT WARMUP | block=worldTlasNotReady".equals(RtDebugOverlay.takeoverMode(
                        true, 0L, 0L, 0L, false, false, "worldTlasNotReady")),
                "warmup must expose the current structured readiness reason");
        require("RT TRACE / TAKEOVER WAIT | block=rtSectionBuildsPending".equals(
                        RtDebugOverlay.takeoverMode(
                                true, 0L, 0L, 0L, false, true, "rtSectionBuildsPending")),
                "dispatch without takeover must remain visibly distinct from active replacement");
        require("RT ACTIVE | hold=7 | failClosed=2 | block=rendererBacklogPending".equals(
                        RtDebugOverlay.takeoverMode(
                                true, 11L, 7L, 2L, true, true, "rendererBacklogPending")),
                "active replacement must expose cumulative hold/fail-closed evidence and current block");
        require("RT ACTIVE | hold=0 | failClosed=0".equals(RtDebugOverlay.takeoverMode(
                        true, 1L, 0L, 0L, true, true, "ready")),
                "healthy active replacement must not display a synthetic rejection reason");
    }

    private static void measuresOnlyUniqueSuccessfulVisualPresentations() {
        MutableNanoClock clock = new MutableNanoClock();
        VisualPresentedFrameRate rate = new VisualPresentedFrameRate(clock::now);

        require(rate.recordFreshSharedPresentation(7L), "first shared sequence must advance visual progress");
        clock.advanceMillis(50L);
        require(!rate.recordFreshSharedPresentation(7L), "a repeated shared sequence must be a redraw, not a frame");
        clock.advanceMillis(50L);
        require(!rate.recordFreshSharedPresentation(6L), "a regressed sequence must not refresh visual progress");
        VisualPresentedFrameRate.Snapshot repeated = rate.snapshot();
        require(repeated.uniquePresentations() == 1L && repeated.ignoredNonProgressPresentations() == 2L,
                "duplicate and regressed presentations must be diagnosed without increasing visual FPS");

        // Failed attempts and held-frame redraws never call the fresh-presentation boundary.
        clock.advanceMillis(400L);
        VisualPresentedFrameRate.Snapshot frozen = rate.snapshot();
        require(frozen.fps200msTenths() == 0L && frozen.currentStallNanos() == 500_000_000L,
                "a 500 ms frozen image must rapidly decay to zero visual FPS and expose its stall");
        require(frozen.low250msTenths() == 0L && frozen.maxStallNanos() == 500_000_000L,
                "the visual low and maximum stall must preserve freeze evidence");

        clock.advanceMillis(10L);
        require(rate.recordFreshSharedPresentation(20L),
                "a sequence jump represents one newly visible image and must recover progress once");
        VisualPresentedFrameRate.Snapshot recovered = rate.snapshot();
        require(recovered.uniquePresentations() == 2L,
                "sequence gaps must not fabricate the missing intermediate images");
        require(recovered.fps200msTenths() == 50L,
                "one unique presentation in 200 ms must report 5.0 visual FPS");
        require(recovered.maxStallNanos() == 510_000_000L,
                "recovery must retain the completed freeze as the maximum visual stall");
    }

    private static final class MutableNanoClock {
        private long nowNanos;

        private long now() {
            return nowNanos;
        }

        private void advanceMillis(long millis) {
            nowNanos = Math.addExact(nowNanos, Math.multiplyExact(millis, 1_000_000L));
        }
    }

    private static void publishesVisibleAndDrawableSectionsAsOneImmutableObservation() {
        SectionKey oldSection = new SectionKey(0, 0, 0);
        SectionKey newSection = new SectionKey(1, 0, 0);
        List<SectionKey> visible = new ArrayList<>(List.of(oldSection));
        RendererRasterSectionObservation first = RendererRasterSectionObservation.capture(
                1L,
                visible,
                List.of(oldSection)
        );
        RendererRasterSectionObservation second = RendererRasterSectionObservation.capture(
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

    private static void preservesPackedVisibilityIdentityAcrossFacadeCoreAndForeground() {
        RendererCore renderer = new RendererCore();
        try {
            RendererFrameState frameState = new RendererFrameState(
                    3L, true, 1920, 1080,
                    8.0D, 72.0D, 8.0D,
                    15.0F, 180.0F,
                    0.0F, 0.0F, -1.0F,
                    1.0F, 0.0F, 0.0F,
                    0.0F, 1.0F, 0.0F,
                    1.0F, 1.0F, 1.0F,
                    0.0F, -1.0F, 0.0F,
                    false, true
            );
            PackedSectionMembership publication = PackedSectionMembership.canonicalDistinct(
                    List.of(new SectionKey(0, 4, 0), new SectionKey(1, 4, 0))
            );
            RendererObservationFacade facade = new RendererObservationFacade(renderer);
            facade.onObservedLevelFrameState(frameState);
            facade.onObservedVisibleSections(publication, publication);

            require(renderer.latestRendererViewForTest().visibleSectionMembership() == publication,
                    "facade, core, and scene authority must retain one packed visibility publication");
            RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
            epoch.observeVisibleSections(
                    frameState,
                    5L,
                    publication.orderedKeys(),
                    publication,
                    publication.orderedKeys()
            );
            require(epoch.frozenSectionKeys() == publication,
                    "foreground and successor authority must retain the same immutable packed membership");
            RendererRasterSectionObservation observation =
                    RendererRasterSectionObservation.capture(4L, publication, publication);
            require(observation.visibleMembership() == publication
                            && observation.drawableMembership() == publication,
                    "core raster observation must not refreeze an already immutable packed membership");
            RendererViewState view = RendererViewState.host(5L, frameState, publication);
            require(view.visibleSectionMembership() == publication
                            && view.visibleSectionKeySet() == publication,
                    "renderer view and native admission must share the exact packed publication");
            require(RendererCore.overlapCount(publication, Set.of(new SectionKey(1, 4, 0))) == 1,
                    "successor diagnostics must probe the existing packed publication without rebuilding it");
            require(RendererCore.overlapCount(publication, Set.of(new SectionKey(2, 4, 0))) == 0,
                    "successor diagnostics must observe changed availability without stale overlap state");
        } finally {
            renderer.close();
        }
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
