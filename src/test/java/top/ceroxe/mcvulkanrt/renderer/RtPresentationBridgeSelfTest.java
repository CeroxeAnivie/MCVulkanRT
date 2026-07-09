package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.rt.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;

import java.nio.ByteBuffer;

public final class RtPresentationBridgeSelfTest {
    private RtPresentationBridgeSelfTest() {
    }

    public static void main(String[] args) {
        validatesUploadByteCount();
        copiesSnapshotRowsForMinecraftBlitOriginByDefault();
        preservesHorizontalPixelOrderWhenExplicitlyDisablingPresentationFlip();
        canCopySnapshotRowsWithExplicitPresentationFlip();
        canDisableDefaultPresentationFlipWithProperty();
        rejectsUndersizedSnapshotCopyBuffer();
        snapshotsDoNotExposeMutableByteArrays();
        disabledPresentationDoesNotRequireMinecraftRenderState();
        summarizesInitialPresentationTelemetry();
        rtReplacementDefaultsToGpuSharedPresentation();
        reusesSharedImportsAcrossFrameSequences();
        detectsReusableCachedSharedFrames();
        detectsSafeHeldSharedFrontBuffers();
        detectsSafeHeldCpuReadbackFrames();
        detectsVisualOnlyHeldFramesWithoutWeakeningFreshness();
        renderReplacementKeepsGpuSharedPresentationOptIn();
        presentationGateRejectsIncompleteWorldScene();
        sceneReadinessControlsFrameDispatchEligibility();
        backfillSkipsStreamingGapsAlreadyCoveredByPendingRtBuilds();
        backfillTreatsDynamicPendingAsDynamicNotTerrainCredit();
        presentationGateAcceptsCaughtUpWorldScene();
        visualOutputGateKeepsRtDiagnosticsSeparateFromMainWorldReplacement();
        renderReplacementRejectsRejectedVisualDecisions();
        renderReplacementAcceptsStableStreamingRtScene();
        renderReplacementDefersOnlyBeforeFirstCommittedFrame();
        renderReplacementFailClosedModeIsDefault();
        pipelineStatusLogGateRatesInitialPeriodicSlowFramesAndFailures();
        frameEndTimingLogGateRateLimitsSlowFrames();
        postVanillaPresentationNeverCoversMainWorld();
        visualCandidateGateTracksAccountedStreamingWithoutReplacement();
        visualStabilityGateAcceptsCoveredStreamingFramesAfterStableOutput();
        visualStabilityGateAcceptsSharedFrameSequencesWithoutCpuSnapshots();
        System.out.println("RtPresentationBridgeSelfTest passed");
    }

    private static void validatesUploadByteCount() {
        require(RtPresentationBridge.requiredUploadBytes(2, 3) == 24, "RGBA8 upload byte count mismatch");
        RuntimeException zeroWidth = expectFailure(() -> RtPresentationBridge.requiredUploadBytes(0, 3));
        require(zeroWidth instanceof IllegalArgumentException, "zero width should be rejected");
        RuntimeException overflow = expectFailure(() -> RtPresentationBridge.requiredUploadBytes(Integer.MAX_VALUE, 2));
        require(overflow instanceof IllegalArgumentException, "overflow dimensions should be rejected");
    }

    private static void copiesSnapshotRowsForMinecraftBlitOriginByDefault() {
        RtFrameSnapshot snapshot = snapshot(7L, 2, 2);
        ByteBuffer buffer = ByteBuffer.allocateDirect(RtPresentationBridge.requiredUploadBytes(2, 2));
        RtPresentationBridge.copySnapshotToBuffer(snapshot, buffer);

        require(buffer.position() == 0, "upload buffer should be flipped for reading");
        require(buffer.remaining() == 16, "upload buffer remaining byte count mismatch");
        byte[] copied = new byte[16];
        buffer.get(copied);
        require(java.util.Arrays.equals(copied, new byte[]{
                8, 9, 10, 11,
                12, 13, 14, 15,
                0, 1, 2, 3,
                4, 5, 6, 7
        }), "presentation upload should flip RT readback rows for Minecraft's blit origin by default");
    }

    private static void preservesHorizontalPixelOrderWhenExplicitlyDisablingPresentationFlip() {
        int topLeft = rgba8(1, 0, 0, 255);
        int topRight = rgba8(2, 0, 0, 255);
        int bottomLeft = rgba8(3, 0, 0, 255);
        int bottomRight = rgba8(4, 0, 0, 255);
        RtFrameSnapshot snapshot = RtFrameSnapshot.capture(new byte[]{
                (byte) topLeft, (byte) (topLeft >>> 8), (byte) (topLeft >>> 16), (byte) (topLeft >>> 24),
                (byte) topRight, (byte) (topRight >>> 8), (byte) (topRight >>> 16), (byte) (topRight >>> 24),
                (byte) bottomLeft, (byte) (bottomLeft >>> 8), (byte) (bottomLeft >>> 16), (byte) (bottomLeft >>> 24),
                (byte) bottomRight, (byte) (bottomRight >>> 8), (byte) (bottomRight >>> 16), (byte) (bottomRight >>> 24)
        }, 2, 2, 9L);
        ByteBuffer buffer = ByteBuffer.allocateDirect(RtPresentationBridge.requiredUploadBytes(2, 2));
        RtPresentationBridge.copySnapshotToBuffer(snapshot, buffer, false);

        require(readRgba8(buffer, 0) == topLeft, "upload origin should keep the RT top-left pixel");
        require(readRgba8(buffer, 1) == topRight, "upload must preserve left-to-right order on the top row");
        require(readRgba8(buffer, 2) == bottomLeft, "bottom-left should remain on the second upload row");
        require(readRgba8(buffer, 3) == bottomRight, "upload must preserve left-to-right order on the bottom row");
    }

    private static void canCopySnapshotRowsWithExplicitPresentationFlip() {
        RtFrameSnapshot snapshot = snapshot(8L, 2, 2);
        ByteBuffer buffer = ByteBuffer.allocateDirect(RtPresentationBridge.requiredUploadBytes(2, 2));
        RtPresentationBridge.copySnapshotToBuffer(snapshot, buffer, true);

        byte[] copied = new byte[16];
        buffer.get(copied);
        require(java.util.Arrays.equals(copied, new byte[]{
                8, 9, 10, 11,
                12, 13, 14, 15,
                0, 1, 2, 3,
                4, 5, 6, 7
        }), "explicit presentation flip should invert snapshot rows");
    }

    private static void canDisableDefaultPresentationFlipWithProperty() {
        String previous = System.getProperty(RtPresentationBridge.VERTICAL_FLIP_PROPERTY);
        try {
            System.clearProperty(RtPresentationBridge.VERTICAL_FLIP_PROPERTY);
            require(RtPresentationBridge.verticalFlipEnabled(), "presentation should flip vertically by default");
            System.setProperty(RtPresentationBridge.VERTICAL_FLIP_PROPERTY, "false");
            require(!RtPresentationBridge.verticalFlipEnabled(), "presentation vertical flip property should disable the default");
            System.setProperty(RtPresentationBridge.VERTICAL_FLIP_PROPERTY, "true");
            require(RtPresentationBridge.verticalFlipEnabled(), "presentation vertical flip property should accept true");
        } finally {
            restoreProperty(RtPresentationBridge.VERTICAL_FLIP_PROPERTY, previous);
        }
    }

    private static void rejectsUndersizedSnapshotCopyBuffer() {
        RtFrameSnapshot snapshot = snapshot(8L, 2, 2);
        RuntimeException undersized = expectFailure(() -> snapshot.copyRgba8To(ByteBuffer.allocate(15)));
        require(undersized instanceof IllegalArgumentException, "undersized direct copy target should be rejected");
    }

    private static void snapshotsDoNotExposeMutableByteArrays() {
        byte[] bytes = rgbaBytes(2, 1);
        RtFrameSnapshot snapshot = RtFrameSnapshot.capture(bytes, 2, 1, 9L);

        bytes[0] = 99;
        require(Byte.toUnsignedInt(snapshot.copyRgba8()[0]) == 0, "constructor must defensively copy input bytes");

        byte[] exposed = snapshot.copyRgba8();
        exposed[1] = 88;
        require(Byte.toUnsignedInt(snapshot.copyRgba8()[1]) == 1, "accessor must defensively copy output bytes");

        byte[] recordAccessorBytes = snapshot.rgba8();
        recordAccessorBytes[1] = 77;
        require(Byte.toUnsignedInt(snapshot.rgba8()[1]) == 1, "record accessor must not expose mutable frame bytes");
    }

    private static void disabledPresentationDoesNotRequireMinecraftRenderState() {
        String previousRenderReplacement = System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
        String previousPresentation = System.getProperty(RtPresentationBridge.ENABLED_PROPERTY);
        try {
            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "false");
            System.clearProperty(RtPresentationBridge.ENABLED_PROPERTY);
            RtPresentationBridge bridge = new RtPresentationBridge();
            boolean presented = bridge.present(null, snapshot(3L, 1, 1));
            RtPresentationBridge.PresentationSummary summary = bridge.summary();
            require(!presented, "disabled presentation should report no presented frame");
            require(!summary.enabled(), "presentation should be disabled only after explicit RT replacement opt-out");
            require(summary.calls() == 1L, "presentation call count mismatch");
            require(summary.skippedDisabled() == 1L, "disabled presentation should skip before touching render state");
            require(summary.uploads() == 0L, "disabled presentation must not upload");
            require(summary.blits() == 0L, "disabled presentation must not blit");
            require(!summary.hasPresentedFrame(), "disabled presentation must not report a presented frame");
        } finally {
            restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousRenderReplacement);
            restoreProperty(RtPresentationBridge.ENABLED_PROPERTY, previousPresentation);
        }
    }

    private static void summarizesInitialPresentationTelemetry() {
        RtPresentationBridge.PresentationSummary summary = new RtPresentationBridge().summary();
        require("0.0".equals(summary.fps()), "initial presentation FPS should be stable");
        require(summary.lastUploadMillis() == 0L, "initial upload telemetry should be zero");
        require(summary.lastBlitMillis() == 0L, "initial blit telemetry should be zero");
        require(summary.asLogFragment().contains("fps=0.0"), "presentation summary should expose FPS for smoke logs");
        require(summary.asLogFragment().contains("lastUploadMillis=0"),
                "presentation summary should expose upload timing for smoke logs");
        require(summary.sharedSemaphoreWaitSkippedFenceSatisfied() == 0L,
                "initial fence-satisfied semaphore skip count should be zero");
        require(summary.asLogFragment().contains("sharedSemaphoreWaitSkippedFenceSatisfied=0"),
                "presentation summary should expose fence-satisfied shared wait skips for smoke logs");
    }

    private static void rtReplacementDefaultsToGpuSharedPresentation() {
        String previous = System.getProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY);
        String previousRenderReplacement = System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
        try {
            System.clearProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY);
            System.clearProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
            RtPresentationBridge bridge = new RtPresentationBridge();
            RtPresentationBridge.PresentationSummary summary = bridge.summary();
            require(RendererCore.renderReplacementEnabled(), "RT replacement must be enabled by default");
            require(summary.enabled(), "presentation bridge must be enabled by default for RT replacement");
            require(summary.gpuSharedEnabled(), "GPU shared presentation must be the default RT replacement path");
            require(summary.sharedAttempts() == 0L, "initial shared attempt count should be zero");
            require(summary.asLogFragment().contains("gpuSharedEnabled=true"),
                    "presentation summary should expose default shared path enablement");
            require(summary.asLogFragment().contains("sharedBlits=0"),
                    "presentation summary should expose shared blit count");
            require(summary.asLogFragment().contains("sharedCachedBlits=0"),
                    "presentation summary should expose cached shared blit count");

            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "false");
            RtPresentationBridge diagnosticBridge = new RtPresentationBridge();
            RtPresentationBridge.PresentationSummary diagnosticSummary = diagnosticBridge.summary();
            require(!RendererCore.renderReplacementEnabled(), "explicit false must disable RT replacement");
            require(!diagnosticSummary.gpuSharedEnabled(),
                    "GPU shared presentation should not turn on by default after RT replacement opt-out");
        } finally {
            restoreProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY, previous);
            restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousRenderReplacement);
        }
    }

    private static void reusesSharedImportsAcrossFrameSequences() {
        RtCore.SharedFrameImage first = sharedFrame(44L, 2560, 1494, 0x1010L, 0x2020L, 64L << 20, true);
        RtCore.SharedFrameImage nextSequence = sharedFrame(45L, 2560, 1494, 0x1010L, 0x2020L, 64L << 20, true);
        RtCore.SharedFrameImage differentImage = sharedFrame(45L, 2560, 1494, 0x1011L, 0x2020L, 64L << 20, true);
        RtCore.SharedFrameImage differentExtent = sharedFrame(45L, 1920, 1080, 0x1010L, 0x2020L, 64L << 20, true);
        RtCore.SharedFrameImage differentAllocation =
                sharedFrame(45L, 2560, 1494, 0x1010L, 0x2020L, 128L << 20, true);
        RtCore.SharedFrameImage differentDedicated =
                sharedFrame(45L, 2560, 1494, 0x1010L, 0x2020L, 64L << 20, false);

        require(
                RtPresentationBridge.sameSharedImportStorage(first, nextSequence),
                "shared GL import cache must be keyed by Vulkan storage, not by frame sequence"
        );
        require(
                !RtPresentationBridge.sameSharedImportStorage(first, differentImage),
                "shared GL import cache must distinguish different Vulkan images"
        );
        require(
                !RtPresentationBridge.sameSharedImportStorage(first, differentExtent),
                "shared GL import cache must distinguish different extents"
        );
        require(
                !RtPresentationBridge.sameSharedImportStorage(first, differentAllocation),
                "shared GL import cache must distinguish different memory allocations"
        );
        require(
                !RtPresentationBridge.sameSharedImportStorage(first, differentDedicated),
                "shared GL import cache must distinguish dedicated and suballocated images"
        );
    }

    private static void detectsReusableCachedSharedFrames() {
        require(
                RtPresentationBridge.cachedSharedBlitAvailable(44L, 44L, true, 46L),
                "same shared frame sequence with a cached GL import should be reusable without re-export"
        );
        require(
                !RtPresentationBridge.cachedSharedBlitAvailable(45L, 44L, true, 46L),
                "new shared frame sequence must not reuse the previous semaphore wait"
        );
        require(
                !RtPresentationBridge.cachedSharedBlitAvailable(44L, 44L, false, 46L),
                "cached shared blit requires an existing GL import"
        );
        require(
                !RtPresentationBridge.cachedSharedBlitAvailable(-1L, 44L, true, 46L),
                "unavailable shared frame sequence must not hit the cached blit path"
        );
        require(
                !RtPresentationBridge.cachedSharedBlitAvailable(44L, 44L, true, 400L),
                "cached RT front buffer must not hide an unbounded stale shared frame"
        );
        require(
                RtPresentationBridge.sharedFrameFreshEnough(44L, 56L),
                "shared frame at the configured lag boundary should remain presentable"
        );
        require(
                !RtPresentationBridge.sharedFrameFreshEnough(44L, 57L),
                "shared frame past the configured lag boundary should be rejected"
        );
        require(
                !RtPresentationBridge.sharedFrameFreshEnough(45L, 44L),
                "future shared frames should not be accepted for an older observed game frame"
        );
        require(
                !RtPresentationBridge.sharedFramePresentable(44L, 400L),
                "lagged completed shared frame must obey the same freshness bound as smoke capture"
        );
        require(
                !RtPresentationBridge.sharedFramePresentable(45L, 44L),
                "front-buffer policy must still reject impossible future shared frames"
        );
    }

    private static void detectsSafeHeldSharedFrontBuffers() {
        require(
                RtPresentationBridge.heldSharedBlitAvailable(44L, true, 44L),
                "held front-buffer blit should allow the last successfully presented shared import"
        );
        require(
                !RtPresentationBridge.heldSharedBlitAvailable(44L, true, 44L, 400L),
                "held front-buffer blit must not bypass the shared-frame freshness bound"
        );
        require(
                !RtPresentationBridge.heldSharedBlitAvailable(44L, true, 45L),
                "held front-buffer blit must not present a newer import that never passed synchronization"
        );
        require(
                !RtPresentationBridge.heldSharedBlitAvailable(-1L, true, -1L),
                "held front-buffer blit requires at least one presented shared frame"
        );
        require(
                !RtPresentationBridge.heldSharedBlitAvailable(44L, false, 44L),
                "held front-buffer blit requires a cached GL import"
        );
    }

    private static void detectsSafeHeldCpuReadbackFrames() {
        require(
                RtPresentationBridge.heldCpuReadbackBlitAvailable(44L, true, 56L),
                "held CPU readback blit should allow a diagnostic texture at the freshness boundary"
        );
        require(
                !RtPresentationBridge.heldCpuReadbackBlitAvailable(44L, true, 57L),
                "held CPU readback blit must not hide an unbounded stale diagnostic texture"
        );
        require(
                !RtPresentationBridge.heldCpuReadbackBlitAvailable(45L, true, 44L),
                "held CPU readback blit must reject impossible future frame sequencing"
        );
        require(
                !RtPresentationBridge.heldCpuReadbackBlitAvailable(44L, false, 56L),
                "held CPU readback blit requires an allocated presentation target"
        );
        require(
                !RtPresentationBridge.heldCpuReadbackBlitAvailable(-1L, true, 56L),
                "held CPU readback blit requires a previous uploaded snapshot"
        );
    }

    private static void detectsVisualOnlyHeldFramesWithoutWeakeningFreshness() {
        require(
                RtPresentationBridge.visualHeldSharedBlitAvailable(44L, true, 44L, 400L),
                "visual-only shared hold should keep the last committed RT front buffer instead of clearing blue"
        );
        require(
                !RtPresentationBridge.sharedFramePresentable(44L, 400L),
                "visual-only hold must not weaken the fresh/current presentation contract"
        );
        require(
                !RtPresentationBridge.visualHeldSharedBlitAvailable(44L, true, 45L, 400L),
                "visual-only shared hold must not present an import that never completed a successful blit"
        );
        require(
                !RtPresentationBridge.visualHeldSharedBlitAvailable(45L, true, 45L, 44L),
                "visual-only shared hold must reject impossible future frame sequencing"
        );
        require(
                !RtPresentationBridge.visualHeldSharedBlitAvailable(-1L, true, -1L, 400L),
                "visual-only shared hold requires a previous presented shared frame"
        );
        require(
                !RtPresentationBridge.visualHeldSharedBlitAvailable(44L, false, 44L, 400L),
                "visual-only shared hold requires a cached GL import"
        );
        require(
                RtPresentationBridge.visualHeldCpuReadbackBlitAvailable(44L, true, 400L),
                "visual-only CPU hold should keep the last committed diagnostic front buffer instead of clearing blue"
        );
        require(
                !RtPresentationBridge.visualHeldCpuReadbackBlitAvailable(45L, true, 44L),
                "visual-only CPU hold must reject future frame sequencing"
        );
        require(
                !RtPresentationBridge.visualHeldCpuReadbackBlitAvailable(-1L, true, 400L),
                "visual-only CPU hold requires a previous presented upload"
        );
        require(
                !RtPresentationBridge.visualHeldCpuReadbackBlitAvailable(44L, false, 400L),
                "visual-only CPU hold requires an allocated presentation target"
        );
        require(
                RtPresentationBridge.reusableVisualHoldFrame(44L, 56L),
                "visual hold may reuse only frames inside the normal shared-frame freshness fence"
        );
        require(
                RtPresentationBridge.reusableVisualHoldFrame(44L, 57L),
                "visual hold may outlive the normal freshness fence while stale holds remain separately diagnosed"
        );
    }

    private static void renderReplacementKeepsGpuSharedPresentationOptIn() {
        String previous = System.getProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY);
        String previousRenderReplacement = System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
        try {
            System.clearProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY);
            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "false");
            require(
                    !RtPresentationBridge.gpuSharedEnabled(),
                    "GPU shared presentation should stay diagnostic-off when RT replacement is explicitly disabled"
            );

            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "true");
            require(
                    RtPresentationBridge.gpuSharedEnabled(),
                    "render replacement should default to the GPU shared presentation path"
            );
            System.setProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY, "true");
            require(
                    RtPresentationBridge.gpuSharedEnabled(),
                    "explicit shared presentation opt-in should enable the GPU shared path"
            );
            System.setProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY, "false");
            require(
                    !RtPresentationBridge.gpuSharedEnabled(),
                    "explicit shared presentation opt-out should keep the GPU shared path disabled"
            );
        } finally {
            restoreProperty(RtPresentationBridge.GPU_SHARED_ENABLED_PROPERTY, previous);
            restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousRenderReplacement);
        }
    }

    private static void presentationGateRejectsIncompleteWorldScene() {
        RtFrameSnapshot snapshot = solidSnapshot(11L, 4, 4, rgba8(64, 128, 255, 255));
        RtSceneReadiness notReady = new RtSceneReadiness(false, 0, 0, 0L, 0L, -1L, -1L, false);
        RtScenePresentationGate.Decision missingTlas = RtScenePresentationGate.evaluate(
                snapshot,
                notReady,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F
        );
        require(!missingTlas.accepted(), "missing world TLAS must not cover vanilla rendering");
        require("worldTlasNotReady".equals(missingTlas.reason()), "missing TLAS reason mismatch");

        RtSceneReadiness pendingRt = new RtSceneReadiness(true, 64, 3, 1000L, 2000L, 7L, 7L, true);
        RtScenePresentationGate.Decision pendingRtBuilds = RtScenePresentationGate.evaluate(
                sparseSnapshot(15L, 4, 4),
                pendingRt,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F,
                0.60F
        );
        require(!pendingRtBuilds.accepted(), "sparse pending RT section builds must keep vanilla rendering visible");
        require("rtSectionBuildsPending".equals(pendingRtBuilds.reason()), "pending RT reason mismatch");

        RtScenePresentationGate.Decision coveredPendingRtBuilds = RtScenePresentationGate.evaluate(
                snapshot,
                pendingRt,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F,
                0.60F
        );
        require(!coveredPendingRtBuilds.accepted(), "pending RT section builds must not replace vanilla by default");
        require("rtSectionBuildsPending".equals(coveredPendingRtBuilds.reason()), "covered pending RT reason mismatch");

        RtScenePresentationGate.Decision pendingDynamicBuild = RtScenePresentationGate.evaluate(
                snapshot,
                new RtSceneReadiness(true, 65, 64, 1, 64, 1, 0, true, 0L, 2002L, 7L, 7L, false),
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F,
                0.60F
        );
        require(!pendingDynamicBuild.accepted(), "pending RT dynamic build must keep vanilla rendering visible");
        require(
                "rtDynamicBuildPending".equals(pendingDynamicBuild.reason()),
                "pending dynamic RT reason mismatch"
        );

        RtScenePresentationGate.Decision experimentalCoveredPendingRtBuilds = RtScenePresentationGate.evaluate(
                snapshot,
                pendingRt,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F,
                0.60F,
                true
        );
        require(
                experimentalCoveredPendingRtBuilds.accepted(),
                "explicit streaming replacement override should allow well-covered pending RT builds"
        );
        require("streamingReady".equals(experimentalCoveredPendingRtBuilds.reason()), "experimental pending RT reason mismatch");

        RtSceneReadiness staleStreamingTlas = new RtSceneReadiness(true, 128, 6, 24000L, 120000L, 40L, 52L, true);
        RtScenePresentationGate.Decision sparseStaleTlas = RtScenePresentationGate.evaluate(
                sparseSnapshot(12L, 4, 4),
                staleStreamingTlas,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F,
                0.60F
        );
        require(!sparseStaleTlas.accepted(), "sparse streaming TLAS must not replace vanilla");
        require("worldTlasRevisionNotCurrent".equals(sparseStaleTlas.reason()), "stale TLAS reason mismatch");

        RtScenePresentationGate.Decision coveredStaleTlas = RtScenePresentationGate.evaluate(
                snapshot,
                staleStreamingTlas,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F,
                0.60F
        );
        require(!coveredStaleTlas.accepted(), "stale streaming TLAS must not replace vanilla by default");
        require("worldTlasRevisionNotCurrent".equals(coveredStaleTlas.reason()), "covered stale TLAS reason mismatch");

        RtScenePresentationGate.Decision experimentalCoveredStaleTlas = RtScenePresentationGate.evaluate(
                snapshot,
                staleStreamingTlas,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F,
                0.60F,
                true
        );
        require(
                experimentalCoveredStaleTlas.accepted(),
                "explicit streaming replacement override should allow well-covered stale TLAS"
        );
        require("streamingReady".equals(experimentalCoveredStaleTlas.reason()), "experimental streaming ready reason mismatch");

        RtScenePresentationGate.Decision rendererBacklog = RtScenePresentationGate.evaluate(
                snapshot,
                readyScene(),
                new RendererUpdateLoop.BacklogSnapshot(1, 0, 0, 0, 4, 4, 4, 4, 4),
                true,
                0.05F
        );
        require(!rendererBacklog.accepted(), "renderer backlog must keep vanilla rendering visible");
        require("rendererBacklogPending".equals(rendererBacklog.reason()), "renderer backlog reason mismatch");

        RtScenePresentationGate.Decision streamingRendererBacklog =
                RtScenePresentationGate.evaluateVisualOutputCandidate(
                        snapshot,
                        new RtSceneReadiness(true, 12, 0, 0L, 8000L, 9L, 9L, false),
                        new RendererUpdateLoop.BacklogSnapshot(1, 0, 1, 0, 4, 4, 4, 4, 4, 12, 12, 0L)
                );
        require(
                streamingRendererBacklog.accepted(),
                "streaming replacement candidate should not stall on accounted renderer backlog"
        );
        require("ready".equals(streamingRendererBacklog.reason()), "streaming renderer backlog reason mismatch");

        RtScenePresentationGate.Decision completedTail = RtScenePresentationGate.evaluate(
                snapshot,
                new RtSceneReadiness(true, 12, 0, 0L, 8000L, 9L, 9L, false),
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 1, 4, 4, 4, 4, 4, 12, 12, 0L),
                true,
                0.05F
        );
        require(
                completedTail.accepted(),
                "completed CPU build tail alone must not permanently block a complete current RT scene"
        );

        RtScenePresentationGate.Decision coverageGap = RtScenePresentationGate.evaluate(
                snapshot,
                new RtSceneReadiness(true, 6, 0, 0L, 8000L, 9L, 9L, false),
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 8, 12, 0L),
                true,
                0.05F
        );
        require(!coverageGap.accepted(), "RT scene must not present when non-empty mesh coverage exceeds TLAS instances");
        require("rtSceneCoverageGap".equals(coverageGap.reason()), "coverage gap reason mismatch");

        RtScenePresentationGate.Decision dynamicInstancesDoNotFillTerrainGap = RtScenePresentationGate.evaluate(
                snapshot,
                new RtSceneReadiness(true, 14, 6, 8, 6, 8, 0, false, 0L, 8000L, 9L, 9L, false),
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 6, 12, 0L),
                true,
                0.05F
        );
        require(
                !dynamicInstancesDoNotFillTerrainGap.accepted(),
                "dynamic TLAS instances must not hide missing terrain sections from presentation coverage"
        );
        require(
                "rtSceneCoverageGap".equals(dynamicInstancesDoNotFillTerrainGap.reason()),
                "dynamic instance coverage gap reason mismatch"
        );

        RtSceneReadiness staleBuiltCoverage =
                new RtSceneReadiness(true, 12, 12, 0, 8, 0, 0, false, 0L, 8000L, 9L, 10L, true);
        RtScenePresentationGate.Decision staleBuiltCoverageGap = RtScenePresentationGate.evaluate(
                snapshot,
                staleBuiltCoverage,
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 12, 12, 0L),
                true,
                0.05F,
                0.60F,
                true
        );
        require(
                !staleBuiltCoverageGap.accepted(),
                "stale TLAS built coverage must gate presentation even when latest observed coverage is complete"
        );
        require(
                "rtSceneCoverageGap".equals(staleBuiltCoverageGap.reason()),
                "stale built coverage gap reason mismatch"
        );
        require(
                !staleBuiltCoverage.isStreamingFrameDispatchUseful(
                        new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 12, 12, 0L)
                ),
                "streaming dispatch must use built terrain coverage, not latest observed terrain coverage"
        );

        RtScenePresentationGate.Decision evictedCoverageGap = RtScenePresentationGate.evaluate(
                snapshot,
                new RtSceneReadiness(true, 8, 0, 0L, 8000L, 10L, 10L, false),
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 8, 5000, 12000L),
                true,
                0.05F
        );
        require(
                !evictedCoverageGap.accepted(),
                "evicted CPU mesh staging must not shrink RT coverage and hide missing TLAS instances"
        );
        require("rtSceneCoverageGap".equals(evictedCoverageGap.reason()), "evicted coverage gap reason mismatch");

        RtSceneReadiness accountedStreamingScene =
                new RtSceneReadiness(true, 5396, 96, 322172L, 17008800L, 5645L, 5646L, true);
        RendererUpdateLoop.BacklogSnapshot accountedStreamingBacklog =
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 5486, 5486, 0L);
        RtScenePresentationGate.Decision accountedStreamingStrict = RtScenePresentationGate.evaluate(
                snapshot,
                accountedStreamingScene,
                accountedStreamingBacklog,
                true,
                0.05F,
                0.60F
        );
        require(
                !accountedStreamingStrict.accepted(),
                "strict presentation gate should not mark a pending streaming tail fully ready"
        );
        require(
                "worldTlasRevisionNotCurrent".equals(accountedStreamingStrict.reason()),
                "accounted streaming strict reason mismatch"
        );

        RtScenePresentationGate.Decision accountedStreamingCandidate =
                RtScenePresentationGate.evaluateVisualOutputCandidate(
                        snapshot,
                        accountedStreamingScene,
                        accountedStreamingBacklog
                );
        require(
                accountedStreamingCandidate.accepted(),
                "visual RT candidate should allow coverage gaps fully accounted by pending RT builds"
        );
        require("streamingReady".equals(accountedStreamingCandidate.reason()), "accounted streaming reason mismatch");

        RtScenePresentationGate.Decision sparse = RtScenePresentationGate.evaluate(
                sparseSnapshot(12L, 4, 4),
                readyScene(),
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.50F
        );
        require(!sparse.accepted(), "sparse RT frames must not replace vanilla rendering");
        require("rtFrameTooSparse".equals(sparse.reason()), "sparse frame reason mismatch");
    }

    private static void sceneReadinessControlsFrameDispatchEligibility() {
        require(
                !RtSceneReadiness.unavailable().isFrameDispatchEligible(RendererUpdateLoop.BacklogSnapshot.empty()),
                "unavailable scene must not drive presentation frame dispatch"
        );
        RtSceneReadiness ready = readyScene();
        require(
                ready.isFrameDispatchEligible(RendererUpdateLoop.BacklogSnapshot.empty()),
                "caught-up RT scene should be eligible for presentation frame dispatch"
        );
        require(
                !ready.isFrameDispatchEligible(new RendererUpdateLoop.BacklogSnapshot(1, 0, 0, 0, 4, 4, 4, 4, 4)),
                "renderer backlog should defer presentation frame dispatch"
        );
        require(
                ready.isFrameProductionEligible(new RendererUpdateLoop.BacklogSnapshot(1, 0, 1, 0, 4, 4, 4, 4, 4, 64, 64, 0L)),
                "renderer backlog should not stop streaming frame production when coverage is accounted"
        );
        require(
                ready.isFrameDispatchEligible(new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 1, 4, 4, 4, 4, 4, 64, 64, 0L)),
                "completed CPU build tail alone should not defer presentation frame dispatch"
        );
        require(
                new RtSceneReadiness(true, 8, 4, 4096L, 8000L, 10L, 11L, true)
                        .isWorldTlasDispatchUseful(),
                "streaming world TLAS should be useful for background RT dispatch before visual replacement is safe"
        );
        require(
                new RtSceneReadiness(true, 8, 4, 4096L, 8000L, 10L, 11L, true)
                        .isStreamingFrameDispatchUseful(RendererUpdateLoop.BacklogSnapshot.empty()),
                "streaming TLAS with valid cached coverage should keep producing presentation probes"
        );
        require(
                new RtSceneReadiness(true, 8, 4, 4096L, 8000L, 10L, 11L, true)
                        .isStreamingFrameDispatchUseful(
                                new RendererUpdateLoop.BacklogSnapshot(1, 0, 1, 0, 4, 4, 4, 4, 4, 8, 8, 0L)
                        ),
                "accounted renderer backlog should still keep streaming frame production useful"
        );
        require(
                new RtSceneReadiness(true, 8, 4, 4096L, 8000L, 10L, 11L, true)
                        .isFrameProductionEligible(RendererUpdateLoop.BacklogSnapshot.empty()),
                "streaming TLAS with accounted coverage must keep producing fresh camera frames"
        );
        require(
                !RtSceneReadiness.unavailable().isWorldTlasDispatchUseful(),
                "unavailable scene must not be useful for world TLAS dispatch"
        );
        require(
                !new RtSceneReadiness(true, 8, 0, 0L, 8000L, 10L, 11L, false)
                        .isFrameDispatchEligible(RendererUpdateLoop.BacklogSnapshot.empty()),
                "stale TLAS revision should defer presentation frame dispatch"
        );
        RtSceneReadiness dynamicPendingScene =
                new RtSceneReadiness(true, 9, 8, 1, 8, 1, 0, true, 0L, 8000L, 10L, 10L, false);
        require(
                "rtDynamicBuildPending".equals(dynamicPendingScene.frameDispatchBlockReason(RendererUpdateLoop.BacklogSnapshot.empty())),
                "dynamic pending readiness must expose a dynamic-specific block reason"
        );
        require(
                dynamicPendingScene.isFrameProductionEligible(RendererUpdateLoop.BacklogSnapshot.empty()),
                "dynamic pending scene with accounted terrain should still produce streaming presentation probes"
        );
        RtSceneReadiness dynamicHeavyScene =
                new RtSceneReadiness(true, 14, 6, 8, 6, 8, 0, false, 0L, 8000L, 10L, 10L, false);
        RendererUpdateLoop.BacklogSnapshot terrainCoverageGap =
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 6, 12, 0L);
        require(
                !dynamicHeavyScene.isFrameDispatchEligible(terrainCoverageGap),
                "frame dispatch readiness must compare terrain coverage against terrain instances only"
        );
        require(
                "rtSceneCoverageGap".equals(dynamicHeavyScene.frameDispatchBlockReason(terrainCoverageGap)),
                "dynamic-heavy terrain coverage gap reason mismatch"
        );
        require(
                !dynamicHeavyScene.isStreamingFrameDispatchUseful(terrainCoverageGap),
                "streaming dispatch must not treat dynamic instances as terrain coverage"
        );
        require(
                dynamicHeavyScene.asLogFragment().contains("observedSectionInstances=6")
                        && dynamicHeavyScene.asLogFragment().contains("observedDynamicInstances=8")
                        && dynamicHeavyScene.asLogFragment().contains("builtSectionInstances=6")
                        && dynamicHeavyScene.asLogFragment().contains("builtDynamicInstances=8")
                        && dynamicHeavyScene.asLogFragment().contains("pendingRtDynamicBuild=false"),
                "readiness log fragment should expose section/dynamic split"
        );
        require(
                expectFailure(() -> new RtSceneReadiness(true, 14, 6, 7, 6, 7, 0, false, 0L, 8000L, 10L, 10L, false))
                        instanceof IllegalArgumentException,
                "readiness must reject mismatched total/section/dynamic instance counts"
        );
        require(
                expectFailure(() -> new RtSceneReadiness(true, 14, 6, 8, 0, 0, 0, false, 0L, 8000L, 10L, 10L, false))
                        instanceof IllegalArgumentException,
                "ready world TLAS must reject empty built coverage"
        );
        require(
                expectFailure(() -> new RtSceneReadiness(false, 14, 6, 8, 6, 8, 0, false, 0L, 8000L, -1L, 10L, false))
                        instanceof IllegalArgumentException,
                "unready world TLAS must reject non-empty built coverage"
        );
    }

    private static void backfillSkipsStreamingGapsAlreadyCoveredByPendingRtBuilds() {
        RendererUpdateLoop.BacklogSnapshot backlog =
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 96, 100, 0L);

        require(
                !RendererCore.shouldSubmitRtMeshBackfill(
                        backlog,
                        new RtSceneReadiness(true, 96, 4, 32000L, 8000L, 10L, 11L, true)
                ),
                "RT mesh backfill must not scan when pending native builds already cover the TLAS gap"
        );
        require(
                RendererCore.shouldSubmitRtMeshBackfill(
                        backlog,
                        new RtSceneReadiness(true, 96, 3, 24000L, 8000L, 10L, 11L, true)
                ),
                "RT mesh backfill should scan when observed plus pending native builds still undershoots renderable coverage"
        );
        require(
                RendererCore.shouldSubmitRtMeshBackfill(
                        backlog,
                        new RtSceneReadiness(true, 96, 0, 0L, 8000L, 10L, 10L, false)
                ),
                "RT mesh backfill should recover a real coverage gap after pending native builds drain"
        );
    }

    private static void backfillTreatsDynamicPendingAsDynamicNotTerrainCredit() {
        RendererUpdateLoop.BacklogSnapshot backlog =
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 96, 100, 0L);

        require(
                RendererCore.shouldSubmitRtMeshBackfill(
                        backlog,
                        new RtSceneReadiness(true, 104, 96, 8, 96, 8, 3, true, 24000L, 18000L, 10L, 11L, true)
                ),
                "dynamic pending BLAS work must not count as terrain section coverage for backfill"
        );
        require(
                !RendererCore.shouldSubmitRtMeshBackfill(
                        backlog,
                        new RtSceneReadiness(true, 104, 96, 8, 96, 8, 4, true, 32000L, 18000L, 10L, 11L, true)
                ),
                "section pending builds should still account for terrain coverage gaps"
        );
    }

    private static void presentationGateAcceptsCaughtUpWorldScene() {
        RtScenePresentationGate.Decision decision = RtScenePresentationGate.evaluate(
                solidSnapshot(13L, 4, 4, rgba8(90, 160, 80, 255)),
                readyScene(),
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true,
                0.05F
        );
        require(decision.accepted(), "caught-up RT scene should be eligible for presentation");
        require("ready".equals(decision.reason()), "ready reason mismatch");

        RtScenePresentationGate.Decision diagnostic = RtScenePresentationGate.evaluate(
                sparseSnapshot(14L, 4, 4),
                RtSceneReadiness.unavailable(),
                new RendererUpdateLoop.BacklogSnapshot(8, 0, 4, 0, 4, 4, 4, 4, 4),
                false,
                1.0F
        );
        require(diagnostic.accepted(), "diagnostic bypass should allow inspecting partial RT frames");
        require("diagnosticBypass".equals(diagnostic.reason()), "diagnostic bypass reason mismatch");
    }

    private static void visualOutputGateKeepsRtDiagnosticsSeparateFromMainWorldReplacement() {
        String previous = System.getProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY);
        String previousRenderReplacement =
                System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
        try {
            System.clearProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY);
            System.clearProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
            RtScenePresentationGate.Decision ready = RtScenePresentationGate.evaluate(
                    solidSnapshot(16L, 4, 4, rgba8(90, 160, 80, 255)),
                    readyScene(),
                    RendererUpdateLoop.BacklogSnapshot.empty(),
                    true,
                    0.05F
            );
            RtVisualOutputGate.Decision defaultDecision = RtVisualOutputGate.evaluate("renderReplacement", ready);
            require(ready.accepted(), "caught-up RT scene should still be internally ready");
            require(defaultDecision.accepted(), "default RT replacement must allow ready RT output");
            require("ready".equals(defaultDecision.reason()), "default RT replacement visual gate reason mismatch");

            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "false");
            RtVisualOutputGate.Decision diagnosticDecision = RtVisualOutputGate.evaluate("renderReplacement", ready);
            require(!diagnosticDecision.accepted(), "visual output must be diagnostic-only after explicit opt-out");
            require(
                    "visualOutputExperimentalDisabled".equals(diagnosticDecision.reason()),
                    "diagnostic visual gate reason mismatch"
            );

            System.setProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY, "true");
            RtVisualOutputGate.Decision experimentalDecision =
                    RtVisualOutputGate.evaluate("renderReplacement", ready);
            require(experimentalDecision.accepted(), "explicit visual experiment should allow ready RT output");
            require("ready".equals(experimentalDecision.reason()), "experimental visual gate reason mismatch");

            System.clearProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY);
            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "true");
            RtVisualOutputGate.Decision replacementDecision =
                    RtVisualOutputGate.evaluate("renderReplacement", ready);
            require(
                    replacementDecision.accepted(),
                    "explicit render replacement must enable visible RT output without a second visual flag"
            );
            require("ready".equals(replacementDecision.reason()), "render replacement visual gate reason mismatch");

            RtScenePresentationGate.Decision incomplete = RtScenePresentationGate.evaluate(
                    sparseSnapshot(17L, 4, 4),
                    RtSceneReadiness.unavailable(),
                    RendererUpdateLoop.BacklogSnapshot.empty(),
                    true,
                    0.05F
            );
            RtVisualOutputGate.Decision rejectedIncomplete =
                    RtVisualOutputGate.evaluate("renderReplacement", incomplete);
            require(
                    !rejectedIncomplete.accepted(),
                    "visual experiment must not bypass incomplete scene readiness"
            );
            require(
                    "worldTlasNotReady".equals(rejectedIncomplete.reason()),
                    "incomplete visual gate reason mismatch"
            );
        } finally {
            restoreProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY, previous);
            restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousRenderReplacement);
        }
    }

    private static void renderReplacementRejectsRejectedVisualDecisions() {
        String previous = System.getProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY);
        try {
            System.setProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY, "true");
            RtScenePresentationGate.Decision ready = RtScenePresentationGate.evaluate(
                    solidSnapshot(17L, 4, 4, rgba8(90, 160, 80, 255)),
                    readyScene(),
                    RendererUpdateLoop.BacklogSnapshot.empty(),
                    true,
                    0.05F
            );
            RtVisualOutputGate.Decision acceptedDecision = RtVisualOutputGate.evaluate("renderReplacement", ready);
            require(
                    RendererCore.renderReplacementDecisionAllowsPresentation(acceptedDecision),
                    "accepted visual decisions should be allowed to replace vanilla output"
            );

            RtScenePresentationGate.Decision incomplete = RtScenePresentationGate.evaluate(
                    sparseSnapshot(18L, 4, 4),
                    RtSceneReadiness.unavailable(),
                    RendererUpdateLoop.BacklogSnapshot.empty(),
                    true,
                    0.05F
            );
            RtVisualOutputGate.Decision rejectedDecision = RtVisualOutputGate.evaluate("renderReplacement", incomplete);
            require(
                    !RendererCore.renderReplacementDecisionAllowsPresentation(rejectedDecision),
                    "render replacement must reject incomplete RT frames instead of presenting them"
            );
        } finally {
            restoreProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY, previous);
        }
    }

    private static void renderReplacementAcceptsStableStreamingRtScene() {
        RtScenePresentationGate.Decision streamingScene =
                RtScenePresentationGate.Decision.accepted(
                        RtScenePresentationGate.STREAMING_READY_REASON,
                        0.75F
                );
        RtVisualOutputGate.Decision acceptedStreamingVisual =
                RtVisualOutputGate.Decision.accepted(streamingScene.reason(), streamingScene);
        RendererCore.VisualStabilityTracker.Decision stableStreaming =
                RendererCore.VisualStabilityTracker.Decision.accepted(
                        RtScenePresentationGate.STREAMING_READY_REASON,
                        3,
                        3
                );

        RtVisualOutputGate.Decision streamingDecision = RendererCore.visualDecisionWithStability(
                acceptedStreamingVisual,
                streamingScene,
                stableStreaming
        );

        require(streamingDecision.accepted(), "stable covered streaming RT scene should be presentable");
        require(
                RendererCore.renderReplacementDecisionAllowsPresentation(streamingDecision),
                "render replacement should consume a stable committed streaming RT scene"
        );
        require(
                RtScenePresentationGate.STREAMING_READY_REASON.equals(streamingDecision.reason()),
                "accepted streaming decision should preserve the committed scene reason"
        );

        RtScenePresentationGate.Decision rejectedScene =
                RtScenePresentationGate.Decision.rejected(
                        RtSceneReadiness.WORLD_TLAS_REVISION_NOT_CURRENT_REASON,
                        0.75F
                );
        RtVisualOutputGate.Decision rejectedVisual =
                RtVisualOutputGate.Decision.rejected(rejectedScene.reason(), rejectedScene);
        RtVisualOutputGate.Decision rejectedDecision = RendererCore.visualDecisionWithStability(
                rejectedVisual,
                rejectedScene,
                stableStreaming
        );
        require(
                !RendererCore.renderReplacementDecisionAllowsPresentation(rejectedDecision),
                "render replacement must still fail closed when the scene gate itself rejected the frame"
        );
    }

    private static void renderReplacementDefersOnlyBeforeFirstCommittedFrame() {
        require(
                RendererCore.renderReplacementShouldDeferUntilFirstCommittedFrame(0L, false),
                "render replacement must not fail-closed before the first committed RT frame exists"
        );
        require(
                !RendererCore.renderReplacementShouldDeferUntilFirstCommittedFrame(1L, false),
                "accepted RT replacement frames must disable pre-takeover deferral"
        );
        require(
                !RendererCore.renderReplacementShouldDeferUntilFirstCommittedFrame(0L, true),
                "a committed presentation bridge frame must disable pre-takeover deferral"
        );
        RuntimeException negative = expectFailure(
                () -> RendererCore.renderReplacementShouldDeferUntilFirstCommittedFrame(-1L, false)
        );
        require(negative instanceof IllegalArgumentException, "negative accepted frame counts should be rejected");
    }

    private static void renderReplacementFailClosedModeIsDefault() {
        String previous = System.getProperty(RendererCore.RENDER_REPLACEMENT_FAIL_CLOSED_PROPERTY);
        try {
            System.clearProperty(RendererCore.RENDER_REPLACEMENT_FAIL_CLOSED_PROPERTY);
            require(
                    RendererCore.renderReplacementFailClosedEnabled(),
                    "render replacement must fail closed by default; vanilla fallback is not a success path"
            );

            System.setProperty(RendererCore.RENDER_REPLACEMENT_FAIL_CLOSED_PROPERTY, "false");
            require(
                    RendererCore.renderReplacementFailClosedEnabled(),
                    "legacy explicit false must not re-enable vanilla fallback"
            );

            System.setProperty(RendererCore.RENDER_REPLACEMENT_FAIL_CLOSED_PROPERTY, "true");
            require(
                    RendererCore.renderReplacementFailClosedEnabled(),
                    "explicit true must keep fail-closed clear enabled"
            );
        } finally {
            restoreProperty(RendererCore.RENDER_REPLACEMENT_FAIL_CLOSED_PROPERTY, previous);
        }
    }

    private static void pipelineStatusLogGateRatesInitialPeriodicSlowFramesAndFailures() {
        RendererCore.PipelineStatusLogGate gate = new RendererCore.PipelineStatusLogGate(10L, 4L);

        for (long frame = 1L; frame <= 8L; frame++) {
            RendererCore.PipelineStatusLogGate.Decision decision = gate.evaluate(frame, 0L, 0L);
            require(decision.shouldLog(), "initial pipeline status frames should be logged");
            require(decision.reason().contains("initial"), "initial pipeline status reason missing");
        }
        require(
                !gate.evaluate(8L, 0L, 0L).shouldLog(),
                "duplicate status evaluation for the same frame must not spam logs"
        );
        require(!gate.evaluate(9L, 0L, 0L).shouldLog(), "non-periodic quiet frame should be skipped");

        RendererCore.PipelineStatusLogGate.Decision periodic = gate.evaluate(10L, 0L, 0L);
        require(periodic.shouldLog(), "periodic pipeline status frame should be logged");
        require("periodic".equals(periodic.reason()), "periodic status reason mismatch");

        RendererCore.PipelineStatusLogGate.Decision firstSlow = gate.evaluate(11L, 1L, 0L);
        require(firstSlow.shouldLog(), "first slow-frame milestone should be logged");
        require(firstSlow.reason().contains("slowFrame"), "slow-frame status reason missing");

        RendererCore.PipelineStatusLogGate.Decision eighthSlow = gate.evaluate(12L, 8L, 0L);
        require(eighthSlow.shouldLog(), "initial slow-frame milestones should be logged");
        require(!gate.evaluate(13L, 9L, 0L).shouldLog(), "slow-frame logs must be rate-limited after the initial window");

        RendererCore.PipelineStatusLogGate.Decision twelfthSlow = gate.evaluate(14L, 12L, 0L);
        require(twelfthSlow.shouldLog(), "slow-frame interval milestone should be logged");
        require(twelfthSlow.reason().contains("slowFrame"), "slow-frame interval reason missing");

        RendererCore.PipelineStatusLogGate.Decision failure = gate.evaluate(14L, 12L, 1L);
        require(failure.shouldLog(), "new presentation failure should log even on an already logged frame");
        require(failure.warn(), "presentation failure status should be warning-level");
        require("presentationFailure".equals(failure.reason()), "presentation failure reason mismatch");

        require(
                expectFailure(() -> new RendererCore.PipelineStatusLogGate(0L, 1L)) instanceof IllegalArgumentException,
                "invalid pipeline status frame interval should be rejected"
        );
        require(
                expectFailure(() -> gate.evaluate(0L, 0L, 0L)) instanceof IllegalArgumentException,
                "invalid pipeline status frame count should be rejected"
        );
    }

    private static void frameEndTimingLogGateRateLimitsSlowFrames() {
        RendererCore.FrameEndTimingLogGate gate = new RendererCore.FrameEndTimingLogGate(10L, 4L);

        for (long frame = 1L; frame <= 8L; frame++) {
            RendererCore.FrameEndTimingLogGate.Decision decision = gate.evaluate(frame, false);
            require(decision.shouldLog(), "initial frame-end timing frames should be logged");
            require(decision.reason().contains("initial"), "initial frame-end timing reason missing");
        }
        require(
                !gate.evaluate(8L, false).shouldLog(),
                "duplicate frame-end timing evaluation for one frame must not spam logs"
        );
        require(!gate.evaluate(9L, false).shouldLog(), "quiet non-periodic frame-end timing should be skipped");

        RendererCore.FrameEndTimingLogGate.Decision periodic = gate.evaluate(10L, false);
        require(periodic.shouldLog(), "periodic frame-end timing should be logged");
        require("periodic".equals(periodic.reason()), "periodic frame-end timing reason mismatch");

        RendererCore.FrameEndTimingLogGate.Decision firstSlow = gate.evaluate(11L, true);
        require(firstSlow.shouldLog(), "first frame-end slow sample should be logged");
        require(firstSlow.reason().contains("slowFrame"), "frame-end slow reason missing");

        for (long frame = 12L; frame <= 13L; frame++) {
            require(!gate.evaluate(frame, true).shouldLog(), "frame-end slow logging should be rate-limited");
        }
        RendererCore.FrameEndTimingLogGate.Decision fourthSlow = gate.evaluate(14L, true);
        require(fourthSlow.shouldLog(), "frame-end slow interval milestone should be logged");
        require(fourthSlow.slowFrameSamples() == 4L, "frame-end slow sample count mismatch");

        require(
                expectFailure(() -> new RendererCore.FrameEndTimingLogGate(0L, 1L)) instanceof IllegalArgumentException,
                "invalid frame-end timing frame interval should be rejected"
        );
        require(
                expectFailure(() -> gate.evaluate(0L, false)) instanceof IllegalArgumentException,
                "invalid frame-end timing frame count should be rejected"
        );
    }

    private static void postVanillaPresentationNeverCoversMainWorld() {
        String previous = System.getProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY);
        try {
            System.setProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY, "true");
            RtScenePresentationGate.Decision ready = RtScenePresentationGate.evaluate(
                    solidSnapshot(18L, 4, 4, rgba8(90, 160, 80, 255)),
                    readyScene(),
                    RendererUpdateLoop.BacklogSnapshot.empty(),
                    true,
                    0.05F
            );
            RtVisualOutputGate.Decision visualDecision = RtVisualOutputGate.evaluate("presentation", ready);
            RtVisualOutputGate.Decision postVanillaDecision =
                    RendererCore.postVanillaPresentationDecision(visualDecision);

            require(visualDecision.accepted(), "ready visual experiment should pass the visual gate");
            require(!postVanillaDecision.accepted(), "post-vanilla presentation must not cover the main world");
            require(
                    "postVanillaPresentationDisabled".equals(postVanillaDecision.reason()),
                    "post-vanilla presentation rejection reason mismatch"
            );
            require(
                    postVanillaDecision.sceneDecision() == visualDecision.sceneDecision(),
                    "post-vanilla rejection must preserve the original scene decision for diagnostics"
            );
        } finally {
            restoreProperty(RtVisualOutputGate.VISUAL_EXPERIMENTAL_ENABLED_PROPERTY, previous);
        }
    }

    private static void visualCandidateGateTracksAccountedStreamingWithoutReplacement() {
        String previousStreaming =
                System.getProperty(RtScenePresentationGate.ALLOW_STREAMING_REPLACEMENT_PROPERTY);
        try {
            System.clearProperty(RtScenePresentationGate.ALLOW_STREAMING_REPLACEMENT_PROPERTY);
            RtFrameSnapshot snapshot = solidSnapshot(18L, 4, 4, rgba8(70, 170, 110, 255));
            RtSceneReadiness streamingScene = new RtSceneReadiness(true, 96, 4, 12000L, 240000L, 30L, 41L, true);
            RendererUpdateLoop.BacklogSnapshot emptyBacklog = RendererUpdateLoop.BacklogSnapshot.empty();
            RtScenePresentationGate.Decision strictDecision = RtScenePresentationGate.evaluate(
                    snapshot,
                    streamingScene,
                    emptyBacklog,
                    true,
                    0.05F
            );
            require(!strictDecision.accepted(), "strict presentation gate should keep streaming RT behind vanilla");
            require("worldTlasRevisionNotCurrent".equals(strictDecision.reason()), "strict streaming reason mismatch");

            RtScenePresentationGate.Decision defaultCandidateDecision =
                    RtScenePresentationGate.evaluateVisualOutputCandidate(snapshot, streamingScene, emptyBacklog);
            require(
                    defaultCandidateDecision.accepted(),
                    "diagnostic visual candidate may still track high-coverage streaming output"
            );
            require(
                    RtScenePresentationGate.STREAMING_READY_REASON.equals(defaultCandidateDecision.reason()),
                    "default visual candidate streaming reason mismatch"
            );

            System.setProperty(RtScenePresentationGate.ALLOW_STREAMING_REPLACEMENT_PROPERTY, "true");
            RtScenePresentationGate.Decision explicitStreamingDecision =
                    RtScenePresentationGate.evaluateVisualOutputCandidate(snapshot, streamingScene, emptyBacklog);
            require(
                    explicitStreamingDecision.accepted(),
                    "explicit streaming replacement override should still allow high-coverage diagnostics"
            );
            require(
                    RtScenePresentationGate.STREAMING_READY_REASON.equals(explicitStreamingDecision.reason()),
                    "explicit streaming reason mismatch"
            );

            RendererCore.VisualStabilityTracker tracker = new RendererCore.VisualStabilityTracker(3);
            for (int sequence = 19; sequence <= 21; sequence++) {
                RendererCore.VisualStabilityTracker.Decision decision = tracker.evaluate(
                        solidSnapshot(sequence, 4, 4, rgba8(70, 170, 110, 255)),
                        explicitStreamingDecision,
                        streamingScene,
                        emptyBacklog,
                        true
                );
                boolean shouldAccept = sequence == 21;
                require(
                        decision.accepted() == shouldAccept,
                        "covered streaming candidates should pass only after the stable-frame threshold"
                );
                if (shouldAccept) {
                    require(
                            RtScenePresentationGate.STREAMING_READY_REASON.equals(decision.reason()),
                            "accepted streaming stability reason mismatch"
                    );
                } else {
                    require(
                            decision.reason().endsWith(":streamingReady"),
                            "streaming stability rejection should preserve the candidate scene reason"
                    );
                }
            }
        } finally {
            restoreProperty(RtScenePresentationGate.ALLOW_STREAMING_REPLACEMENT_PROPERTY, previousStreaming);
        }
    }

    private static void visualStabilityGateAcceptsCoveredStreamingFramesAfterStableOutput() {
        RendererCore.VisualStabilityTracker tracker = new RendererCore.VisualStabilityTracker(3);
        RtSceneReadiness ready = readyScene();
        RendererUpdateLoop.BacklogSnapshot emptyBacklog = RendererUpdateLoop.BacklogSnapshot.empty();
        RtScenePresentationGate.Decision readyDecision = RtScenePresentationGate.evaluate(
                solidSnapshot(18L, 4, 4, rgba8(90, 160, 80, 255)),
                ready,
                emptyBacklog,
                true,
                0.05F
        );

        RendererCore.VisualStabilityTracker.Decision first = tracker.evaluate(
                solidSnapshot(18L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(!first.accepted(), "first ready RT frame must not immediately replace vanilla output");
        require(first.stableFrames() == 1, "first ready frame should count as one stable frame");

        RendererCore.VisualStabilityTracker.Decision duplicate = tracker.evaluate(
                solidSnapshot(18L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(!duplicate.accepted(), "reusing one RT readback must not satisfy visual stability");
        require(duplicate.stableFrames() == 1, "duplicate frame must not advance stable-frame count");

        RendererCore.VisualStabilityTracker.Decision second = tracker.evaluate(
                solidSnapshot(19L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(!second.accepted(), "second ready RT frame is still below the stability threshold");
        require(second.stableFrames() == 2, "second unique ready frame should advance stability");

        RendererCore.VisualStabilityTracker.Decision reset = tracker.evaluate(
                solidSnapshot(20L, 4, 4, rgba8(90, 160, 80, 255)),
                RtScenePresentationGate.evaluate(
                        sparseSnapshot(20L, 4, 4),
                        RtSceneReadiness.unavailable(),
                        emptyBacklog,
                        true,
                        0.05F
                ),
                RtSceneReadiness.unavailable(),
                emptyBacklog,
                false
        );
        require(!reset.accepted(), "incomplete RT scene must reset visual stability");
        require(reset.stableFrames() == 0, "visual stability should reset after an incomplete scene");

        RendererCore.VisualStabilityTracker.Decision afterReset = tracker.evaluate(
                solidSnapshot(21L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(!afterReset.accepted(), "stability should restart after a scene regression");
        require(afterReset.stableFrames() == 1, "post-reset ready frame should restart at one");

        RtSceneReadiness transientPendingSection = new RtSceneReadiness(true, 64, 1, 2944L, 8192L, 9L, 9L, false);
        RtScenePresentationGate.Decision transientDecision = RtScenePresentationGate.evaluate(
                solidSnapshot(22L, 4, 4, rgba8(90, 160, 80, 255)),
                transientPendingSection,
                emptyBacklog,
                true,
                0.05F,
                0.60F,
                true
        );
        RendererCore.VisualStabilityTracker.Decision transientGrace = tracker.evaluate(
                solidSnapshot(22L, 4, 4, rgba8(90, 160, 80, 255)),
                transientDecision,
                transientPendingSection,
                emptyBacklog,
                true
        );
        require(!transientGrace.accepted(), "transient RT work before stable output must wait for stability");
        require(transientGrace.stableFrames() == 2, "short transient RT work should preserve stability history");

        tracker.evaluate(solidSnapshot(22L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision, ready, emptyBacklog, true);
        RendererCore.VisualStabilityTracker.Decision third = tracker.evaluate(
                solidSnapshot(23L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(third.accepted(), "third consecutive fresh ready RT frame should pass visual stability");
        require(third.stableFrames() == 3, "accepted stability count mismatch");

        for (long sequence = 24L; sequence <= 25L; sequence++) {
            RendererCore.VisualStabilityTracker.Decision transientHold = tracker.evaluate(
                    solidSnapshot(sequence, 4, 4, rgba8(90, 160, 80, 255)),
                    transientDecision,
                    transientPendingSection,
                    emptyBacklog,
                    true
            );
            require(transientHold.accepted(), "stable covered RT output should continue through bounded scene catch-up");
            require(
                    RtScenePresentationGate.STREAMING_READY_REASON.equals(transientHold.reason()),
                    "transient committed scene should present as streamingReady"
            );
            require(transientHold.stableFrames() >= 3, "streaming committed frames should preserve stability");
        }

        RendererCore.VisualStabilityTracker.Decision continuedTransientCatchup = tracker.evaluate(
                solidSnapshot(26L, 4, 4, rgba8(90, 160, 80, 255)),
                transientDecision,
                transientPendingSection,
                emptyBacklog,
                true
        );
        require(continuedTransientCatchup.accepted(), "bounded covered RT catch-up should stay presentable");
        require(
                RtScenePresentationGate.STREAMING_READY_REASON.equals(continuedTransientCatchup.reason()),
                "covered RT catch-up reason mismatch"
        );
        require(continuedTransientCatchup.stableFrames() >= 3, "covered RT catch-up should not reset stability");

        RendererCore.VisualStabilityTracker.Decision catastrophicRegression = tracker.evaluate(
                solidSnapshot(28L, 4, 4, rgba8(90, 160, 80, 255)),
                RtScenePresentationGate.evaluate(
                        sparseSnapshot(28L, 4, 4),
                        RtSceneReadiness.unavailable(),
                        emptyBacklog,
                        true,
                        0.05F
                ),
                RtSceneReadiness.unavailable(),
                emptyBacklog,
                true
        );
        require(!catastrophicRegression.accepted(), "catastrophic RT scene loss must still fail closed");
        require(catastrophicRegression.stableFrames() == 0, "catastrophic scene loss must reset stability");
    }

    private static void visualStabilityGateAcceptsSharedFrameSequencesWithoutCpuSnapshots() {
        RendererCore.VisualStabilityTracker tracker = new RendererCore.VisualStabilityTracker(3);
        RtSceneReadiness ready = readyScene();
        RendererUpdateLoop.BacklogSnapshot emptyBacklog = RendererUpdateLoop.BacklogSnapshot.empty();
        RtScenePresentationGate.Decision readyDecision =
                RtScenePresentationGate.Decision.accepted(RtSceneReadiness.READY_REASON, 1.0F);

        RendererCore.VisualStabilityTracker.Decision first = tracker.evaluate(
                30L,
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        RendererCore.VisualStabilityTracker.Decision duplicate = tracker.evaluate(
                30L,
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        RendererCore.VisualStabilityTracker.Decision second = tracker.evaluate(
                31L,
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        RendererCore.VisualStabilityTracker.Decision third = tracker.evaluate(
                32L,
                readyDecision,
                ready,
                emptyBacklog,
                true
        );

        require(!first.accepted(), "first shared GPU frame must still wait for stability");
        require(!duplicate.accepted(), "duplicate shared GPU sequence must not advance stability");
        require(!second.accepted(), "second shared GPU frame is still below threshold");
        require(third.accepted(), "third fresh shared GPU frame should pass stability without CPU snapshots");
        require(third.stableFrames() == 3, "shared GPU stability count mismatch");
        require(
                expectFailure(() -> tracker.evaluate(-1L, readyDecision, ready, emptyBacklog, true))
                        instanceof IllegalArgumentException,
                "invalid shared GPU frame sequence should be rejected"
        );
    }

    private static RtFrameSnapshot snapshot(long sequence, int width, int height) {
        return RtFrameSnapshot.capture(rgbaBytes(width, height), width, height, sequence);
    }

    private static RtCore.SharedFrameImage sharedFrame(
            long sequence,
            int width,
            int height,
            long image,
            long memory,
            long allocationSize,
            boolean dedicatedAllocation
    ) {
        return new RtCore.SharedFrameImage(
                sequence,
                width,
                height,
                37,
                0x8058,
                image,
                memory,
                allocationSize,
                1,
                dedicatedAllocation,
                0x3030L,
                0L,
                0
        );
    }

    private static RtFrameSnapshot solidSnapshot(long sequence, int width, int height, int color) {
        byte[] bytes = new byte[width * height * Integer.BYTES];
        for (int index = 0; index < width * height; index++) {
            putRgba8(bytes, index, color);
        }
        return RtFrameSnapshot.capture(bytes, width, height, sequence, rgba8(92, 148, 224, 255));
    }

    private static RtFrameSnapshot sparseSnapshot(long sequence, int width, int height) {
        int background = rgba8(92, 148, 224, 255);
        byte[] bytes = new byte[width * height * Integer.BYTES];
        for (int index = 0; index < width * height; index++) {
            putRgba8(bytes, index, background);
        }
        putRgba8(bytes, 0, rgba8(120, 180, 90, 255));
        return RtFrameSnapshot.capture(bytes, width, height, sequence, background);
    }

    private static RtSceneReadiness readyScene() {
        return new RtSceneReadiness(true, 64, 0, 0L, 8192L, 9L, 9L, false);
    }

    private static byte[] rgbaBytes(int width, int height) {
        byte[] bytes = new byte[width * height * Integer.BYTES];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) index;
        }
        return bytes;
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static void putRgba8(byte[] target, int pixelIndex, int rgba8) {
        int byteOffset = pixelIndex * Integer.BYTES;
        target[byteOffset] = (byte) rgba8;
        target[byteOffset + 1] = (byte) (rgba8 >>> 8);
        target[byteOffset + 2] = (byte) (rgba8 >>> 16);
        target[byteOffset + 3] = (byte) (rgba8 >>> 24);
    }

    private static int readRgba8(ByteBuffer buffer, int pixelIndex) {
        int byteOffset = pixelIndex * Integer.BYTES;
        return Byte.toUnsignedInt(buffer.get(byteOffset))
                | (Byte.toUnsignedInt(buffer.get(byteOffset + 1)) << 8)
                | (Byte.toUnsignedInt(buffer.get(byteOffset + 2)) << 16)
                | (Byte.toUnsignedInt(buffer.get(byteOffset + 3)) << 24);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }
}
