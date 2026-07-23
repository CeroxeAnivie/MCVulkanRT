package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;

import top.ceroxe.mcvulkanrt.renderer.*;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtVisualStabilityTracker;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundSectionEpoch;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.FrameEndTimingLogGate;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.PipelineStatusLogGate;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        sharedFrameImagesRequirePresentableVulkanLayouts();
        completedSharedFramesRetainAtomicScenePublicationProof();
        disabledPresentationDoesNotRequireMinecraftRenderState();
        summarizesInitialPresentationTelemetry();
        rtReplacementDefaultsToGpuSharedPresentation();
        reusesSharedImportsAcrossFrameSequences();
        detectsReusableCachedSharedFrames();
        samplesSharedBlitErrorsOnlyForExplicitDiagnostics();
        detectsSafeHeldSharedFrontBuffers();
        detectsSafeHeldCpuReadbackFrames();
        detectsVisualOnlyHeldFramesWithoutWeakeningFreshness();
        renderReplacementKeepsGpuSharedPresentationOptIn();
        presentationGateRejectsIncompleteWorldScene();
        initialViewSettlementRejectsEarlyFrustumHandoff();
        foregroundEpochRequiresEverySharedSection();
        foregroundEpochPrefersVanillaVisibleSectionsForHandoff();
        foregroundEpochKeepsSealedFirstFrontDuringViewRelevanceChanges();
        bootstrapResidentWorksetSurvivesUncommittedViewRotation();
        foregroundEpochDoesNotSilentlyTruncateVisibleCoverage();
        foregroundEpochIgnoresDistantStreamingGrowth();
        foregroundEpochIgnoresLateLocalStreamingGrowth();
        foregroundEpochDistinguishesSuccessorRevisionFromCurrentFront();
        foregroundEpochUsesMinecraftRenderDistanceAndLocalPendingKeys();
        loadingEpochSuppliesFiniteBootstrapPrioritySet();
        foregroundEpochTracksBridgeBacklogLocally();
        minecraftVisibleFrustumOwnsRtBootstrapBeforeVanillaCompilation();
        packetResidentPrewarmDispatchesWithoutPreemptingPresentation();
        bootstrapGenerationAccumulatesCompletedBatchesWithoutMixingSuccessors();
        provisionalBootstrapGenerationPreservesAuthoritativeVisibleCoverage();
        incompleteVisibleGenerationCannotPresentPartialFirstFront();
        sealedFirstVisibleSnapshotCanTakeOverWhileLaterCoverageBuilds();
        pendingExactSectionCannotEnterProvisionalGeneration();
        lateDrawableSetImmediatelyFreezesCompleteTransaction();
        foregroundEpochRejectsStaleRemovalAndDefersDynamicBuilds();
        completedFrameUsesCommittedCoverageGeneration();
        committedFrontPublishesDynamicEntityColumnCoverage();
        committedFrontDoesNotReenterBootstrapEpoch();
        committedFrontKeepsPresentationOwnershipWhileNativeBuildsSuccessor();
        committedFrontContractsSectionsThatLeftCurrentView();
        explicitRemovalFenceSurvivesHandoffResetsAndAccumulates();
        removalOutsidePresentedFrontCannotPoisonLaterSuccessor();
        terrainReentryCancelsOlderPresentationTombstone();
        committedCoverageProofReusesImmutableGenerationAndInvalidatesExactly();
        successorTopologyUsesSectionDeltaProof();
        productionSuccessorUsesLatencyBoundedNearFieldBatch();
        sourcePreparationLookaheadDoesNotExpandNativeSuccessor();
        successorGenerationsAdvanceInBoundedFrozenBatches();
        staleSuccessorYieldsToNewerAuthority();
        retiredSuccessorNeverFallsBackToCompleteResidentAuthority();
        retiredSuccessorRefillsFromLatestBoundedAuthority();
        slidesBoundedResidentFrontAcrossOversizedAuthority();
        resolvedEmptySuccessorSectionsDoNotBlockAtomicPresentation();
        resolvedEmptySuccessorSectionsAdvanceAndCanBecomeRenderableAgain();
        resolvedEmptyRetirementSurvivesNonCanonicalGenerationHistory();
        topologyOnlySuccessorRetiresWithoutDuplicatePresentation();
        cameraSectionMovementPreservesInFlightSuccessor();
        cameraSectionMovementInvalidatesEmptyAuthorityRevision();
        cameraMovementRetiresResolvedEmptySuccessorWithoutResurrection();
        verifiedForegroundEpochTakesOverWithoutArtificialStabilityDelay();
        sceneReadinessControlsFrameDispatchEligibility();
        backfillSkipsStreamingGapsAlreadyCoveredByPendingRtBuilds();
        backfillTreatsDynamicPendingAsDynamicNotTerrainCredit();
        presentationGateAcceptsCaughtUpWorldScene();
        visualOutputGateKeepsRtDiagnosticsSeparateFromMainWorldReplacement();
        renderReplacementRejectsRejectedVisualDecisions();
        renderReplacementRequiresStrictReadyRtScene();
        renderReplacementRefreshesFreshSharedFrameDuringTransientGate();
        renderReplacementNeverDefersToVanillaBeforeFirstCommittedFrame();
        renderReplacementFailClosedModeIsDefault();
        minecraftFramePacingForcesImmediatePresentOnlyWhenSafe();
        minecraftFramePacingHighFpsModeTracksSmokeLimitOverride();
        minecraftFramePacingRequiresExplicitNativeSurfacePresentBypass();
        minecraftRenderFrameTimingSummaryExposesPresentStages();
        minecraftRenderFrameTimingSamplesWithoutPerFrameDiagnostics();
        overlayDisplayRefreshesFiveTimesPerSecondWithWindowAverageFps();
        pipelineStatusLogGateRatesInitialPeriodicSlowFramesAndFailures();
        frameEndTimingLogGateRateLimitsSlowFrames();
        postVanillaPresentationNeverCoversMainWorld();
        postVanillaPresentationObservesOnlyRasterOwnedFrames();
        visualCandidateGateTracksAccountedStreamingWithoutReplacement();
        visualStabilityGateAcceptsCoveredStreamingFramesAfterStableOutput();
        visualStabilityGateAcceptsSharedFrameSequencesWithoutCpuSnapshots();
        takeoverTelemetryRequiresRtActiveBeforeVanillaLoadingRelease();
        takeoverTelemetryExcludesTheCrossActiveFrameInterval();
        takeoverTelemetryRequiresCorrelatedOuterFrameSnapshots();
        System.out.println("RtPresentationBridgeSelfTest passed");
    }

    private static void completedSharedFramesRetainAtomicScenePublicationProof() {
        SectionKey section = new SectionKey(2, 4, 6);
        SectionRevisionSnapshot revisions = SectionRevisionSnapshot.copyOf(Map.of(section, 9L));
        RtCore.ScenePublicationState proof = new RtCore.ScenePublicationState(
                11L, 7L, 5L, 3L, 13L, 9L, 4L,
                RendererViewState.allResident().revision(),
                1,
                17L,
                "test"
        );
        RtCore.SharedFrameState shared = RtCore.SharedFrameState.trustedFrozen(
                23L,
                revisions.membership(),
                RendererViewState.allResident(),
                revisions,
                RendererFrameCausality.untraced(23L),
                proof
        );
        require(shared.publicationProven() && shared.publicationState().equals(proof),
                "completed shared frame must retain its exact descriptor-visible publication proof");

        RtCore.ScenePublicationState mismatchedCoverage = new RtCore.ScenePublicationState(
                12L, 8L, 6L, 4L, 14L, 10L, 5L,
                RendererViewState.allResident().revision(),
                2,
                18L,
                "testMismatch"
        );
        require(expectFailure(() -> RtCore.SharedFrameState.trustedFrozen(
                24L,
                revisions.membership(),
                RendererViewState.allResident(),
                revisions,
                RendererFrameCausality.untraced(24L),
                mismatchedCoverage
        )) instanceof IllegalArgumentException,
                "mixed coverage/publication generations must be rejected before presentation");
    }

    private static void sharedFrameImagesRequirePresentableVulkanLayouts() {
        RtCore.SharedFrameImage transferSource = new RtCore.SharedFrameImage(
                31L,
                RendererFrameCausality.untraced(31L),
                64,
                64,
                37,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                0x1010L,
                0x2020L,
                16_384L,
                1,
                false,
                0x3030L,
                0L,
                0
        );
        require(transferSource.vulkanImageLayout()
                        == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                "shared frame API must preserve the renderer-owned output layout");
        require(expectFailure(() -> new RtCore.SharedFrameImage(
                        32L,
                        RendererFrameCausality.untraced(32L),
                        64,
                        64,
                        37,
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                        0x1011L,
                        0x2021L,
                        16_384L,
                        1,
                        false,
                        0x3031L,
                        0L,
                        0
                )) instanceof IllegalArgumentException,
                "completed shared frames must reject an undefined Vulkan image layout");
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
        require(summary.sameDeviceVulkanCopies() == 0L,
                "initial same-device Vulkan copy count should be zero");
        require(summary.asLogFragment().contains("sameDeviceVulkanCopies=0"),
                "presentation summary should expose same-device Vulkan copies for smoke logs");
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
        require(
                RtPresentationBridge.sharedFramePresentable(44L, 400L, true),
                "a foreground-epoch-compatible GPU front buffer must not be rejected by unrelated CPU frame lag"
        );
        require(
                !RtPresentationBridge.sharedFramePresentable(401L, 400L, true),
                "foreground epoch compatibility must not admit an impossible future GPU frame"
        );
    }

    private static void samplesSharedBlitErrorsOnlyForExplicitDiagnostics() {
        String previous = System.getProperty(RtPresentationBridge.SHARED_BLIT_ERROR_CHECKS_ENABLED_PROPERTY);
        try {
            System.clearProperty(RtPresentationBridge.SHARED_BLIT_ERROR_CHECKS_ENABLED_PROPERTY);
            require(!RtPresentationBridge.shouldCheckSharedBlitError(1L),
                    "shipping shared presentation must not synchronize the GL driver after every blit");
            System.setProperty(RtPresentationBridge.SHARED_BLIT_ERROR_CHECKS_ENABLED_PROPERTY, "true");
            require(RtPresentationBridge.shouldCheckSharedBlitError(1L),
                    "explicit GL diagnostics must validate initial shared blits");
            require(!RtPresentationBridge.shouldCheckSharedBlitError(5L),
                    "explicit GL diagnostics must not validate every high-FPS shared blit");
            require(RtPresentationBridge.shouldCheckSharedBlitError(128L),
                    "explicit GL diagnostics must retain periodic shared blit validation");
        } finally {
            restoreProperty(RtPresentationBridge.SHARED_BLIT_ERROR_CHECKS_ENABLED_PROPERTY, previous);
        }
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
        require(
                !RtPresentationBridge.visualHoldExpired(44L, 56L),
                "a committed front buffer at the bounded renderer revision lag must remain valid"
        );
        require(
                RtPresentationBridge.visualHoldExpired(44L, 57L),
                "a committed front buffer must become stale beyond the bounded renderer revision lag"
        );
        require(
                !RtPresentationBridge.visualHoldExpired(44L, 45L),
                "a slow one-revision GPU handoff must not become stale because of wall-clock frame duration"
        );
        require(
                RtPresentationBridge.visualHoldExpired(401L, 400L),
                "future front buffers must remain invalid regardless of renderer throughput"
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

        RtSceneReadiness partialWorldTlas =
                new RtSceneReadiness(true, 4150, 4150, 0, 66, 0, 24, false, 27926L, 5567246L, 96L, 10325L, true);
        RendererUpdateLoop.BacklogSnapshot partialWorldBacklog =
                new RendererUpdateLoop.BacklogSnapshot(656, 0, 0, 32, 32, 32, 32, 512, 384, 4162, 4162, 0L);
        RtScenePresentationGate.Decision partialWorldCandidate =
                RtScenePresentationGate.evaluateVisualOutputCandidate(
                        snapshot,
                        partialWorldTlas,
                        partialWorldBacklog
                );
        require(
                !partialWorldCandidate.accepted(),
                "visual candidate must reject partial world TLAS coverage instead of showing floating terrain islands"
        );
        require(
                "rtSceneCoverageGap".equals(partialWorldCandidate.reason()),
                "partial world TLAS candidate reason mismatch"
        );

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
        RendererUpdateLoop.BacklogSnapshot growingStreamingBacklog =
                new RendererUpdateLoop.BacklogSnapshot(32, 0, 0, 16, 4, 4, 4, 64, 64, 8, 128, 0L);
        require(
                new RtSceneReadiness(true, 8, 4, 4096L, 8000L, 10L, 11L, true)
                        .isFrameProductionEligible(growingStreamingBacklog),
                "streaming TLAS production must not stop while renderer backlog grows during MC world warmup"
        );
        RendererUpdateLoop.BacklogSnapshot coveredEpochBacklog =
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 64, 64, 5140, 5140, 0L);
        RtSceneReadiness coveredStreamingScene = new RtSceneReadiness(
                true,
                5140,
                5140,
                0,
                5039,
                0,
                1,
                false,
                4682L,
                6979656L,
                12606L,
                12708L,
                true
        );
        require(
                RendererCore.sharedSectionCoverage(coveredStreamingScene, coveredEpochBacklog) > 0.98F,
                "structured TLAS section coverage diagnostic must preserve its exact ratio"
        );
        require(
                !coveredStreamingScene.isFrameDispatchEligible(coveredEpochBacklog),
                "global percentage coverage must never replace dispatch-time foreground key proof"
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

    private static void foregroundEpochRequiresEverySharedSection() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(31L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey neighborSection = new SectionKey(1, 4, 0);
        RtScenePresentationGate.Decision incomplete = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection, neighborSection),
                Set.of(cameraSection),
                streamingSceneReadiness(false)
        );
        require(!incomplete.accepted(), "foreground epoch must reject a shared frame missing one camera-neighborhood key");
        require(
                RtForegroundSectionEpoch.MISSING_SHARED_SECTIONS_REASON.equals(incomplete.reason()),
                "missing foreground section reason mismatch"
        );
        require(incomplete.foregroundCoverage() == 0.5F, "foreground epoch must report exact key coverage");

        RtScenePresentationGate.Decision complete = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection, neighborSection),
                Set.of(cameraSection, neighborSection),
                streamingSceneReadiness(false)
        );
        require(complete.accepted(), "foreground epoch must accept after every frozen key reaches the shared frame");
        require(RtForegroundSectionEpoch.READY_REASON.equals(complete.reason()), "foreground epoch ready reason mismatch");
    }

    private static void initialViewSettlementRejectsEarlyFrustumHandoff() {
        require(!RtForegroundSectionEpoch.initialViewQuiescent(0L, Long.MAX_VALUE),
                "an initial RT handoff must not treat an unseen frustum as settled");
        require(!RtForegroundSectionEpoch.initialViewQuiescent(100L, 99L),
                "monotonic clock regressions must not settle an initial RT frustum");
        require(!RtForegroundSectionEpoch.initialViewQuiescent(1L, 2L),
                "an immediately changing frustum must remain fail-closed");
        require(RtForegroundSectionEpoch.initialViewQuiescent(1L, Long.MAX_VALUE),
                "a sufficiently quiescent authoritative frustum must become eligible for first-front sealing");
        require(
                RtForegroundSectionEpoch.initialViewReadyForSealing(true, false, true),
                "a stable non-empty loading view must seal for RT prewarm"
        );
        require(
                RtForegroundSectionEpoch.initialViewReadyForSealing(false, false, false),
                "loading-screen closure must seal a bounded candidate without another quiescence delay"
        );
        require(
                !RtForegroundSectionEpoch.initialViewReadyForSealing(true, true, true)
                        && !RtForegroundSectionEpoch.initialViewReadyForSealing(true, false, false),
                "empty or changing views must remain ineligible for first-front sealing"
        );
        require(
                RtForegroundSectionEpoch.initialSettlementNeedsReset(21, 64)
                        && RtForegroundSectionEpoch.initialSettlementNeedsReset(512, 768),
                "sparse or materially expanding initial frusta must restart first-front settlement"
        );
        require(
                !RtForegroundSectionEpoch.initialSettlementNeedsReset(2_314, 2_396),
                "small same-camera frustum deltas must not starve dynamic-view takeover"
        );

        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(310L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(Map.of(cameraSection, singleFaceMesh(cameraSection)), Set.of(), false);
        epoch.requireInitialViewSettlement();
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());
        epoch.observeVisibleSections(frameState, List.of(cameraSection), List.of(cameraSection));
        require(
                !epoch.refreshLoadingForegroundTransaction(frameState, meshCache),
                "the obsolete visible callback must not bypass initial-view settlement"
        );
        require(epoch.frozenSectionKeys().isEmpty(),
                "an unsettled authoritative view must not seal a sparse first RT front");
    }

    private static void foregroundEpochPrefersVanillaVisibleSectionsForHandoff() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(311L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey visibleNeighbor = new SectionKey(1, 4, 0);
        SectionKey hiddenStreamingSection = new SectionKey(-8, 4, 8);
        epoch.observeVisibleSections(frameState, List.of(cameraSection, visibleNeighbor));

        RtScenePresentationGate.Decision decision = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection, visibleNeighbor, hiddenStreamingSection),
                Set.of(cameraSection, visibleNeighbor),
                streamingSceneReadiness(false)
        );
        require(decision.accepted(), "visible vanilla sections must define the initial RT handoff epoch");
        require(
                epoch.frozenSectionKeys().equals(Set.of(cameraSection, visibleNeighbor)),
                "off-camera streaming sections must not delay the initial RT handoff"
        );
    }

    private static void foregroundEpochKeepsSealedFirstFrontDuringViewRelevanceChanges() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(313L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey leftView = new SectionKey(-1, 4, 0);
        SectionKey rightView = new SectionKey(1, 4, 0);
        Set<SectionKey> renderable = Set.of(cameraSection, leftView, rightView);

        epoch.observeVisibleSections(frameState, List.of(cameraSection, leftView));
        require(
                epoch.evaluateForTest(
                        frameState,
                        renderable,
                        Set.of(cameraSection, leftView),
                        streamingSceneReadiness(false)
                ).accepted(),
                "the initial authoritative view should establish a complete foreground epoch"
        );

        epoch.observeVisibleSections(frameState, List.of(cameraSection, rightView));
        RtScenePresentationGate.Decision staleView = epoch.evaluateForTest(
                frameState,
                renderable,
                Set.of(cameraSection, leftView),
                streamingSceneReadiness(false)
        );
        require(staleView.accepted(), "a frustum rotation must not replace an in-flight first front");
        require(
                epoch.frozenSectionKeys().equals(Set.of(cameraSection, leftView)),
                "the initial RT transaction must remain immutable while persistent bootstrap slots absorb rotation"
        );
        require(
                epoch.bootstrapResidentSectionKeys().equals(renderable),
                "view rotation must retain both old and new section work in persistent resident slots"
        );
        require(
                epoch.bootstrapPrioritySectionKeys(true).equals(Set.of(cameraSection, leftView)),
                "first-front CPU scheduling must still prioritize only the sealed visual coverage"
        );
    }

    private static void bootstrapResidentWorksetSurvivesUncommittedViewRotation() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(314L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey north = new SectionKey(0, 4, -1);
        SectionKey south = new SectionKey(0, 4, 1);

        epoch.observeVisibleSections(frameState, 10L, List.of(cameraSection, north), List.of(cameraSection));
        epoch.observeVisibleSections(frameState, 11L, List.of(cameraSection, south), List.of(cameraSection));

        require(
                epoch.frozenSectionKeys().equals(Set.of(cameraSection, north)),
                "the visual epoch must remain sealed while the uncommitted bootstrap scene absorbs rotation"
        );
        require(
                epoch.bootstrapResidentSectionKeys().equals(Set.of(cameraSection, north, south)),
                "camera rotation must preserve already admitted bootstrap work in persistent resident ownership"
        );
        require(
                epoch.bootstrapPrioritySectionKeys(true).equals(Set.of(cameraSection, north)),
                "camera rotation must not demote the sealed first visual generation behind later resident work"
        );
        RendererViewState nativeView = epoch.nativeBuildGenerationView(
                RendererViewState.host(11L, frameState, List.of(cameraSection, south)),
                frameState,
                true
        );
        require(
                nativeView.authoritative()
                        && Set.copyOf(nativeView.visibleSectionKeys()).equals(Set.of(cameraSection, north)),
                "bootstrap native view must carry the sealed presentation epoch so native BLAS priority cannot fall back to arrival order"
        );
    }

    private static void foregroundEpochDoesNotSilentlyTruncateVisibleCoverage() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(312L, 8.0D, 72.0D, 8.0D);
        java.util.ArrayList<SectionKey> visibleSections = new java.util.ArrayList<>();
        for (int sectionY = -80; sectionY < 80; sectionY++) {
            visibleSections.add(new SectionKey(0, sectionY, 0));
        }
        epoch.observeVisibleSections(frameState, visibleSections);
        Set<SectionKey> renderable = Set.copyOf(visibleSections);
        Set<SectionKey> truncatedSharedFrame = Set.copyOf(visibleSections.subList(0, 128));

        RtScenePresentationGate.Decision truncated = epoch.evaluateForTest(
                frameState,
                renderable,
                truncatedSharedFrame,
                streamingSceneReadiness(false)
        );
        require(!truncated.accepted(),
                "foreground handoff must not accept a historical 128-section prefix of a larger visible set");
        require(epoch.frozenSectionKeys().size() == visibleSections.size(),
                "foreground epoch must preserve every renderable vanilla-visible section");

        RtScenePresentationGate.Decision complete = epoch.evaluateForTest(
                frameState,
                renderable,
                renderable,
                streamingSceneReadiness(false)
        );
        require(complete.accepted(), "full visible RT coverage must complete the foreground handoff");
    }

    private static void foregroundEpochIgnoresDistantStreamingGrowth() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(32L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey neighborSection = new SectionKey(1, 4, 0);
        Set<SectionKey> foreground = Set.of(cameraSection, neighborSection);
        require(
                epoch.evaluateForTest(frameState, foreground, foreground, streamingSceneReadiness(false)).accepted(),
                "initial foreground epoch should be complete"
        );

        SectionKey distantStreamingSection = new SectionKey(64, 4, 64);
        RtScenePresentationGate.Decision afterDistantGrowth = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection, neighborSection, distantStreamingSection),
                foreground,
                streamingSceneReadiness(false)
        );
        require(afterDistantGrowth.accepted(), "distant streaming must not enlarge an already-frozen foreground epoch");
        require(
                !epoch.frozenSectionKeys().contains(distantStreamingSection),
                "distant streaming section must stay outside the active foreground epoch"
        );
    }

    private static void foregroundEpochIgnoresLateLocalStreamingGrowth() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(320L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        require(
                epoch.evaluateForTest(
                        frameState,
                        Set.of(cameraSection),
                        Set.of(),
                        Set.of(cameraSection),
                        streamingSceneReadiness(false),
                        12
                ).accepted(),
                "initial foreground handoff should freeze the camera section"
        );

        SectionKey lateStreamingNeighbor = new SectionKey(1, 4, 0);
        RtScenePresentationGate.Decision lateStreaming = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection, lateStreamingNeighbor),
                Set.of(lateStreamingNeighbor),
                Set.of(cameraSection),
                streamingSceneReadiness(false),
                12
        );
        require(lateStreaming.accepted(), "late local streaming must not enlarge the frozen handoff epoch");
        require(
                !epoch.frozenSectionKeys().contains(lateStreamingNeighbor),
                "late local streaming section must remain outside the frozen handoff epoch"
        );

        RtScenePresentationGate.Decision frozenSectionRefresh = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection, lateStreamingNeighbor),
                Set.of(cameraSection),
                Set.of(cameraSection),
                streamingSceneReadiness(false),
                12
        );
        require(!frozenSectionRefresh.accepted(), "updates to a frozen foreground section must still block takeover");
    }

    private static void foregroundEpochDistinguishesSuccessorRevisionFromCurrentFront() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(321L, 8.0D, 72.0D, 8.0D);
        SectionKey frontSection = new SectionKey(0, 4, 0);
        SectionKey successorStreamingSection = new SectionKey(1, 4, 0);
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(
                java.util.Map.of(frontSection, singleFaceMesh(frontSection)),
                Set.of(),
                false
        );
        RtCore.SharedFrameState currentFront = new RtCore.SharedFrameState(
                71L,
                Set.of(frontSection),
                RendererViewState.host(71L, frameState, List.of(frontSection)),
                Map.of(frontSection, 5L)
        );
        require(
                epoch.evaluate(
                        frameState,
                        meshCache,
                        Set.of(),
                        Map.of(),
                        currentFront.sectionKeys(),
                        currentFront.sectionContentRevisions(),
                        streamingSceneReadiness(false)
                ).accepted(),
                "initial current-generation shared frame must establish the frozen foreground"
        );

        RtScenePresentationGate.Decision successorStreaming = epoch.evaluate(
                frameState,
                meshCache,
                Set.of(successorStreamingSection),
                Map.of(successorStreamingSection, 6L),
                currentFront.sectionKeys(),
                currentFront.sectionContentRevisions(),
                streamingSceneReadiness(false)
        );
        require(
                successorStreaming.accepted(),
                "pending successor streaming outside the frozen front must not starve current-generation dispatch"
        );

        RtScenePresentationGate.Decision neighborSuccessor = epoch.evaluate(
                frameState,
                meshCache,
                Set.of(frontSection),
                Map.of(frontSection, 6L),
                Map.of(
                        frontSection,
                        SceneUpdateBatch.SOURCE_CHUNK_STREAMING
                                | SceneUpdateBatch.SOURCE_NEIGHBOR_DEPENDENCY
                ),
                currentFront.sectionKeys(),
                currentFront.sectionContentRevisions(),
                streamingSceneReadiness(false)
        );
        require(
                neighborSuccessor.accepted(),
                "a pure neighbor successor must not starve the complete current front"
        );

        RtScenePresentationGate.Decision staleFront = epoch.evaluate(
                frameState,
                meshCache,
                Set.of(frontSection),
                Map.of(frontSection, 6L),
                currentFront.sectionKeys(),
                currentFront.sectionContentRevisions(),
                streamingSceneReadiness(false)
        );
        require(!staleFront.accepted(), "newer pending content for a frozen section must reject an older shared frame");
        require(
                RtForegroundSectionEpoch.PENDING_FOREGROUND_SECTIONS_REASON.equals(staleFront.reason()),
                "stale frozen revision must retain the strict pending-front rejection reason"
        );
    }

    private static void foregroundEpochRejectsStaleRemovalAndDefersDynamicBuilds() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(33L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey removedNeighbor = new SectionKey(1, 4, 0);
        Set<SectionKey> original = Set.of(cameraSection, removedNeighbor);
        require(
                epoch.evaluateForTest(frameState, original, original, streamingSceneReadiness(false)).accepted(),
                "original foreground epoch should be complete"
        );

        RtScenePresentationGate.Decision asynchronousCacheMiss = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection),
                original,
                streamingSceneReadiness(false)
        );
        require(
                asynchronousCacheMiss.accepted(),
                "an asynchronous mesh-cache miss must not impersonate a Minecraft section removal"
        );
        epoch.observeExplicitWorldRemovalsForTest(Set.of(removedNeighbor), Set.of());

        RtScenePresentationGate.Decision staleRemoval = epoch.evaluateForTest(
                frameState,
                original,
                original,
                streamingSceneReadiness(false)
        );
        require(!staleRemoval.accepted(), "shared frame retaining removed foreground geometry must be rejected");

        RtScenePresentationGate.Decision removalCompleted = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection),
                Set.of(cameraSection),
                streamingSceneReadiness(false)
        );
        require(removalCompleted.accepted(), "new shared frame without removed geometry should complete the new epoch");

        RtScenePresentationGate.Decision dynamicPending = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection),
                Set.of(cameraSection),
                streamingSceneReadiness(true)
        );
        require(dynamicPending.accepted(),
                "pending successor dynamic BLAS must not block a complete frozen terrain front from takeover");
    }

    private static void completedFrameUsesCommittedCoverageGeneration() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(330L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey committedNeighbor = new SectionKey(1, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(cameraSection, committedNeighbor);
        RendererViewState lowView = RendererViewState.host(
                36L,
                frameState,
                List.copyOf(committedCoverage)
        );
        RtCore.SharedFrameState lowFrame = new RtCore.SharedFrameState(36L, committedCoverage, lowView);
        require(
                epoch.evaluateForTest(
                        frameState,
                        committedCoverage,
                        committedCoverage,
                        streamingSceneReadiness(false)
                ).accepted(),
                "initial shared frame must satisfy the handoff epoch"
        );
        epoch.commitPresentedFrameGenerationForTest(frameState, committedCoverage, lowFrame);

        RtScenePresentationGate.Decision pendingNextDynamicGeneration = epoch.evaluateCompletedFrameForTest(
                frameState,
                committedCoverage,
                committedCoverage,
                streamingSceneReadiness(true)
        );
        require(
                pendingNextDynamicGeneration.accepted(),
                "pending next dynamic generation must not invalidate an already committed RT front"
        );

        RtForegroundSectionEpoch initialEpoch = new RtForegroundSectionEpoch();
        SectionKey laterVisible = new SectionKey(2, 4, 0);
        initialEpoch.observeVisibleSections(
                frameState,
                36L,
                List.copyOf(committedCoverage),
                List.copyOf(committedCoverage)
        );
        initialEpoch.observeVisibleSections(
                frameState,
                37L,
                List.of(cameraSection, committedNeighbor, laterVisible),
                List.of(cameraSection, committedNeighbor, laterVisible)
        );
        require(
                initialEpoch.frozenSectionKeys().equals(committedCoverage),
                "the initial visual epoch must remain sealed while the later frustum enters resident successor work"
        );
        require(
                initialEpoch.evaluateForTest(
                        frameState,
                        Set.of(cameraSection, committedNeighbor, laterVisible),
                        committedCoverage,
                        streamingSceneReadiness(false)
                ).accepted(),
                "the sealed complete first frame must remain eligible while the later view builds"
        );
        RendererViewState widerNativeView = RendererViewState.host(
                36L,
                frameState,
                List.copyOf(committedCoverage)
        );
        RtCore.SharedFrameState frozenCompleteFrame = new RtCore.SharedFrameState(
                36L,
                committedCoverage,
                widerNativeView
        );
        require(
                initialEpoch.evaluateForTest(
                        frameState,
                        committedCoverage,
                        frozenCompleteFrame.sectionKeys(),
                        streamingSceneReadiness(false)
                ).accepted(),
                "the complete sealed visual generation must become eligible for first presentation"
        );
        initialEpoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                frozenCompleteFrame
        );
        require(initialEpoch.committedFrontSectionKeys().equals(committedCoverage),
                "initial commit must retain the complete generation that authorized takeover");

        RtScenePresentationGate.Decision pendingExpandedGeneration =
                initialEpoch.evaluateCompletedFrameGenerationForTest(
                        frameState,
                        Set.of(cameraSection, committedNeighbor, laterVisible),
                        frozenCompleteFrame,
                        streamingSceneReadiness(true)
                );
        require(
                pendingExpandedGeneration.accepted(),
                "a complete committed front must refresh while the next dynamic generation builds"
        );

        SectionKey futureStreamingSection = new SectionKey(0, 5, 0);
        Set<SectionKey> expandedRenderable = Set.of(cameraSection, committedNeighbor, futureStreamingSection);
        RtScenePresentationGate.Decision completedBeforeFutureStreaming = epoch.evaluateCompletedFrameForTest(
                frameState,
                expandedRenderable,
                committedCoverage,
                streamingSceneReadiness(false)
        );
        require(
                completedBeforeFutureStreaming.accepted(),
                "future streaming growth must not retroactively reject a completed shared frame"
        );

        RtScenePresentationGate.Decision droppedCommittedSection = epoch.evaluateCompletedFrameForTest(
                frameState,
                expandedRenderable,
                Set.of(cameraSection, futureStreamingSection),
                streamingSceneReadiness(false)
        );
        require(
                !droppedCommittedSection.accepted(),
                "a completed frame must not drop section coverage retained by the committed front"
        );

        Set<SectionKey> afterRemoval = Set.of(cameraSection, futureStreamingSection);
        epoch.observeExplicitWorldRemovalsForTest(Set.of(committedNeighbor), Set.of());
        RtScenePresentationGate.Decision staleRemoval = epoch.evaluateCompletedFrameForTest(
                frameState,
                afterRemoval,
                committedCoverage,
                streamingSceneReadiness(false)
        );
        require(
                !staleRemoval.accepted(),
                "a completed frame retaining removed committed geometry must remain blocked"
        );

        RtScenePresentationGate.Decision removalCompleted = epoch.evaluateCompletedFrameForTest(
                frameState,
                afterRemoval,
                afterRemoval,
                streamingSceneReadiness(false)
        );
        require(removalCompleted.accepted(), "a completed removal generation must be presentable");
        epoch.commitPresentedFrameForTest(frameState, afterRemoval, afterRemoval);
        require(
                epoch.committedFrontSectionKeys().equals(Set.of(cameraSection)),
                "an explicit removal may only retain surviving committed coverage until an authoritative successor is complete"
        );

        RendererFrameState highFrameState = foregroundFrameState(350L, 8.0D, 200.0D, 8.0D);
        SectionKey highCameraSection = new SectionKey(0, 12, 0);
        SectionKey highNeighbor = new SectionKey(1, 12, 0);
        Set<SectionKey> highViewCoverage = Set.of(highCameraSection, highNeighbor);
        Set<SectionKey> migratedRenderable = Set.of(cameraSection, highCameraSection, highNeighbor);
        RendererViewState highView = RendererViewState.host(
                50L,
                highFrameState,
                List.copyOf(highViewCoverage)
        );
        RtCore.SharedFrameState incompleteHighFrame = new RtCore.SharedFrameState(
                50L,
                Set.of(highCameraSection),
                highView
        );
        require(
                !epoch.evaluateCompletedFrameGenerationForTest(
                        highFrameState,
                        migratedRenderable,
                        incompleteHighFrame,
                        streamingSceneReadiness(false)
                ).accepted(),
                "a newer authoritative view must not present a sparse non-empty subset"
        );

        RtCore.SharedFrameState completeHighFrame = new RtCore.SharedFrameState(50L, highViewCoverage, highView);
        require(
                epoch.evaluateCompletedFrameGenerationForTest(
                        highFrameState,
                        migratedRenderable,
                        completeHighFrame,
                        streamingSceneReadiness(false)
                ).accepted(),
                "a complete newer view generation must atomically replace obsolete low-altitude coverage"
        );
        epoch.commitPresentedFrameGenerationForTest(highFrameState, migratedRenderable, completeHighFrame);
        require(
                epoch.committedFrontSectionKeys().equals(highViewCoverage),
                "the committed front must equal the complete renderable authoritative view"
        );
        require(
                !epoch.evaluateCompletedFrameGenerationForTest(
                        highFrameState,
                        migratedRenderable,
                        lowFrame,
                        streamingSceneReadiness(false)
                ).accepted(),
                "presentation must never regress to an older authoritative view generation"
        );
    }

    private static void committedFrontPublishesDynamicEntityColumnCoverage() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(331L, 8.0D, 72.0D, 8.0D);
        SectionKey terrainSection = new SectionKey(3, 2, -5);
        Set<SectionKey> committedCoverage = Set.of(terrainSection);
        RendererViewState view = RendererViewState.host(37L, frameState, List.copyOf(committedCoverage));
        RtCore.SharedFrameState sharedFrame = new RtCore.SharedFrameState(37L, committedCoverage, view);

        require(!epoch.committedFrontContainsChunk(3, -5),
                "uncommitted terrain columns must not admit dynamic world entities");
        epoch.observeVisibleSections(
                frameState,
                37L,
                List.copyOf(committedCoverage),
                List.copyOf(committedCoverage)
        );
        require(epoch.evaluateForTest(
                frameState,
                committedCoverage,
                committedCoverage,
                streamingSceneReadiness(false)
        ).accepted(), "complete terrain generation must be presentable before publishing entity coverage");
        epoch.commitPresentedFrameGenerationForTest(frameState, committedCoverage, sharedFrame);

        require(epoch.committedFrontContainsChunk(3, -5),
                "a committed RT column must admit entities even when their air section has no BLAS");
        require(!epoch.committedFrontContainsChunk(4, -5),
                "adjacent uncommitted columns must remain outside dynamic entity coverage");
    }

    private static void committedFrontDoesNotReenterBootstrapEpoch() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(360L, 8.0D, 72.0D, 8.0D);
        SectionKey committedSection = new SectionKey(0, 4, 0);
        SectionKey pendingNextSection = new SectionKey(1, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committedSection);
        RendererViewState committedView = RendererViewState.host(
                60L,
                frameState,
                List.copyOf(committedCoverage)
        );
        RtCore.SharedFrameState committedFrame = new RtCore.SharedFrameState(
                60L,
                committedCoverage,
                committedView
        );
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(
                java.util.Map.of(committedSection, singleFaceMesh(committedSection)),
                Set.of(),
                false
        );
        require(
                epoch.evaluateForTest(
                        frameState,
                        committedCoverage,
                        committedCoverage,
                        streamingSceneReadiness(false)
                ).accepted(),
                "initial complete frame must authorize the bootstrap epoch"
        );
        epoch.commitPresentedFrameGenerationForTest(frameState, committedCoverage, committedFrame);

        epoch.observeVisibleSections(
                frameState,
                List.of(committedSection, pendingNextSection),
                List.of(committedSection, pendingNextSection)
        );
        RtScenePresentationGate.Decision decision = epoch.evaluatePresentationFrame(
                frameState,
                meshCache,
                Set.of(pendingNextSection),
                committedFrame,
                streamingSceneReadiness(false)
        );
        require(decision.accepted(),
                "a pending next authoritative generation must preserve the committed front");
        require(epoch.committedFrontSectionKeys().equals(committedCoverage),
                "bootstrap reconciliation must not rewrite committed-front ownership");
        require(epoch.frozenSectionKeys().equals(committedCoverage),
                "successor authoritative streaming must not rewrite the active front before its own complete frame exists");

        RendererViewState partialSuccessorView = RendererViewState.host(
                61L,
                frameState,
                List.of(committedSection, pendingNextSection)
        );
        RtCore.SharedFrameState partialSuccessorFrame = new RtCore.SharedFrameState(
                61L,
                Set.of(committedSection),
                partialSuccessorView,
                Map.of(committedSection, 1L)
        );
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                Set.of(committedSection, pendingNextSection),
                partialSuccessorFrame
        );
        require(epoch.committedFrontSectionKeys().equals(committedCoverage),
                "a partial successor shared frame must not expand the committed front through overlap alone");
    }

    private static void committedFrontKeepsPresentationOwnershipWhileNativeBuildsSuccessor() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(361L, 8.0D, 72.0D, 8.0D);
        SectionKey currentA = new SectionKey(0, 4, 0);
        SectionKey currentB = new SectionKey(1, 4, 0);
        SectionKey successorA = new SectionKey(2, 4, 0);
        SectionKey successorB = new SectionKey(3, 4, 0);
        Set<SectionKey> committed = Set.of(currentA, currentB);
        RendererViewState committedView = RendererViewState.host(70L, frameState, List.copyOf(committed));
        RtCore.SharedFrameState committedFrame = new RtCore.SharedFrameState(70L, committed, committedView);

        require(epoch.evaluateForTest(frameState, committed, committed, streamingSceneReadiness(false)).accepted(),
                "complete initial generation must be eligible for commit");
        epoch.commitPresentedFrameGenerationForTest(frameState, committed, committedFrame);
        epoch.observeVisibleSections(
                frameState,
                List.of(currentA, currentB, successorA, successorB),
                List.of(currentA, currentB, successorA, successorB)
        );

        require(epoch.nativeFrontSectionKeys().equals(committed),
                "a partial successor must not replace the committed presentation front");
        require(epoch.bootstrapPrioritySectionKeys(true).equals(committed),
                "first-front warmup must retain its finite frozen target while the MC visible set keeps growing");

        RendererViewState successorView = RendererViewState.host(
                71L,
                frameState,
                List.of(currentA, currentB, successorA, successorB)
        );
        require(epoch.captureSuccessorGeneration(successorView),
                "post-takeover authority must be frozen into a successor before native publication");
        RendererViewState nativeView = RendererCore.nativeBuildView(
                successorView,
                frameState,
                epoch.bootstrapPrioritySectionKeys(false)
        );
        require(Set.copyOf(nativeView.visibleSectionKeys()).equals(Set.of(currentA, currentB, successorA, successorB)),
                "RendererCore must admit the complete frozen successor generation to native construction");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(currentA, currentB, successorA, successorB)),
                "the CPU build queue must prioritize every section in the frozen successor transaction");
    }

    private static void successorGenerationsAdvanceInBoundedFrozenBatches() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(362L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey nearA = new SectionKey(1, 4, 0);
        SectionKey nearB = new SectionKey(2, 4, 0);
        SectionKey farA = new SectionKey(8, 4, 0);
        SectionKey farB = new SectionKey(9, 4, 0);
        Set<SectionKey> initialCoverage = Set.of(committed);
        RendererViewState initialView = RendererViewState.host(80L, frameState, List.of(committed));
        RtCore.SharedFrameState initialFrame = new RtCore.SharedFrameState(80L, initialCoverage, initialView);

        require(epoch.evaluateForTest(
                frameState, initialCoverage, initialCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for bounded-successor testing");
        epoch.commitPresentedFrameGenerationForTest(frameState, initialCoverage, initialFrame);
        require(!epoch.hasInFlightSuccessorGeneration(),
                "the committed initial front must expose an idle successor boundary");

        RendererViewState desired = RendererViewState.host(
                81L, frameState, List.of(committed, nearA, nearB, farA, farB)
        );
        require(!epoch.successorAuthoritySettled(desired),
                "a larger authority must not be reported settled before its first bounded capture");
        require(epoch.captureSuccessorGenerationForTest(desired, 2),
                "the first post-commit residency authority must create a bounded successor");
        long firstSuccessorGeneration = epoch.successorWorkLedger().successorGeneration();
        require(firstSuccessorGeneration > 0L,
                "the first bounded successor must publish a positive transaction generation");
        require(epoch.hasInFlightSuccessorGeneration(),
                "captured successor membership must suppress repeated authority publication");
        Set<SectionKey> firstBatch = epoch.bootstrapPrioritySectionKeys(false);
        require(firstBatch.equals(Set.of(committed, nearA, nearB)),
                "a bounded successor must retain committed coverage and choose the nearest additions");
        RendererViewState expandedWhilePending = RendererViewState.host(
                82L, frameState, List.of(committed, nearA, nearB, farA, farB, new SectionKey(3, 4, 0))
        );
        require(!epoch.captureSuccessorGenerationForTest(expandedWhilePending, 2),
                "a newer residency revision must not replace an in-flight bounded successor");
        require(epoch.successorWorkLedger().successorGeneration() == firstSuccessorGeneration,
                "an in-flight successor must retain one stable transaction generation");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(firstBatch),
                "the in-flight successor membership must remain immutable until presentation commits it");

        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(1L, firstBatch, firstBatch)
                ),
                "an entirely renderable workset must freeze its presentation membership");
        RendererViewState firstBatchView = RendererViewState.host(81L, frameState, List.copyOf(firstBatch));
        RtCore.SharedFrameState firstBatchFrame = new RtCore.SharedFrameState(81L, firstBatch, firstBatchView);
        epoch.commitPresentedFrameGenerationForTest(frameState, firstBatch, firstBatchFrame);
        require(epoch.committedFrontSectionKeys().equals(firstBatch),
                "a complete bounded successor must atomically expand the committed front");
        require(!epoch.captureSuccessorGenerationForTest(firstBatchView, 2),
                "an authority equal to the committed front must not create an empty successor");
        require(epoch.successorAuthoritySettled(firstBatchView),
                "a converged authority/front pair must suppress repeated full-membership evaluation");

        require(epoch.captureSuccessorGenerationForTest(expandedWhilePending, 2),
                "after commit, the latest residency authority must be able to create the next bounded batch");
        require(epoch.successorWorkLedger().successorGeneration() == firstSuccessorGeneration + 1L,
                "each newly captured successor transaction must advance its generation exactly once");
        Set<SectionKey> secondBatch = epoch.bootstrapPrioritySectionKeys(false);
        require(secondBatch.containsAll(firstBatch)
                        && secondBatch.contains(new SectionKey(3, 4, 0))
                        && secondBatch.contains(farA)
                        && secondBatch.size() == firstBatch.size() + 2,
                "the next batch must preserve the committed front and continue with the nearest remaining additions");
    }

    private static void staleSuccessorYieldsToNewerAuthority() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch(4);
        RendererFrameState frameState = foregroundFrameState(363L, 8.0D, 72.0D, 8.0D);
        SectionKey committedA = new SectionKey(0, 4, 0);
        SectionKey committedB = new SectionKey(1, 4, 0);
        Set<SectionKey> committed = Set.of(committedA, committedB);
        RendererViewState committedView = RendererViewState.host(
                90L, frameState, List.copyOf(committed)
        );
        require(epoch.evaluateForTest(
                frameState, committed, committed, streamingSceneReadiness(false)
        ).accepted(), "the complete initial generation must establish the committed owner");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committed,
                new RtCore.SharedFrameState(90L, committed, committedView)
        );

        SectionKey staleAddition = new SectionKey(2, 4, 0);
        RendererViewState staleView = RendererViewState.host(
                91L, frameState, List.of(committedA, committedB, staleAddition)
        );
        require(epoch.captureSuccessorGenerationForTest(staleView, 1),
                "the first authority must capture its bounded successor");

        SectionKey replacement = new SectionKey(-1, 4, 0);
        RendererViewState replacementView = RendererViewState.host(
                92L, frameState, List.of(committedA, committedB, replacement)
        );
        require(!epoch.captureSuccessorGenerationForTest(replacementView, 1),
                "view omission must not supersede an immutable in-flight successor");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(committedA, committedB, staleAddition)),
                "the in-flight successor must remain the only logical build publication");
        require(epoch.activeBuildGenerationViewRevision(false) == 91L,
                "the in-flight successor must preserve its transaction revision until commit");
    }

    private static void retiredSuccessorNeverFallsBackToCompleteResidentAuthority() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch(8);
        RendererFrameState frameState = foregroundFrameState(364L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        Set<SectionKey> initialFront = Set.of(committed);
        RendererViewState initialView = RendererViewState.host(
                100L,
                frameState,
                List.of(committed)
        );
        require(epoch.evaluateForTest(
                frameState,
                initialFront,
                initialFront,
                streamingSceneReadiness(false)
        ).accepted(), "the retirement regression requires one committed seed section");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                initialFront,
                new RtCore.SharedFrameState(100L, initialFront, initialView)
        );

        java.util.ArrayList<SectionKey> authorityKeys = new java.util.ArrayList<>();
        authorityKeys.add(committed);
        for (int sectionX = 1; sectionX <= 32; sectionX++) {
            authorityKeys.add(new SectionKey(sectionX, 4, 0));
        }
        RendererViewState authority = RendererViewState.host(101L, frameState, authorityKeys);
        require(epoch.captureSuccessorGenerationForTest(authority, 2),
                "the oversized resident authority must first become one bounded successor");
        Set<SectionKey> retiredTransaction = Set.copyOf(epoch.bootstrapPrioritySectionKeys(false));
        require(retiredTransaction.size() == 3,
                "the test successor must contain the committed seed plus two bounded additions");

        epoch.observeExplicitWorldRemovalsForTest(retiredTransaction, Set.of());
        require(epoch.bootstrapPrioritySectionKeys(false).isEmpty(),
                "retiring the active successor must retain an empty contraction, not publish all resident sections");
        RendererViewState contractedNativeView = epoch.nativeBuildGenerationView(
                authority,
                frameState,
                false
        );
        require(contractedNativeView.authoritative() && contractedNativeView.visibleSectionKeys().isEmpty(),
                "post-takeover empty contraction must remain explicit at the core boundary");

        require(epoch.replaceSuccessorGenerationAfterRetirementForTest(authority, 2),
                "retirement must leave the state machine able to capture the next bounded transaction");
        Set<SectionKey> recaptured = epoch.bootstrapPrioritySectionKeys(false);
        require(recaptured.size() == 2 && authority.visibleSectionKeySet().containsAll(recaptured),
                "the replacement transaction must remain bounded and selected from current authority");
        require(java.util.Collections.disjoint(recaptured, retiredTransaction),
                "retired successor members must not be resurrected by stale resident authority");
    }

    private static void retiredSuccessorRefillsFromLatestBoundedAuthority() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch(8);
        RendererFrameState frameState = foregroundFrameState(365L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        RendererViewState initialView = RendererViewState.host(110L, frameState, List.of(committed));
        require(epoch.evaluateForTest(
                frameState,
                Set.of(committed),
                Set.of(committed),
                streamingSceneReadiness(false)
        ).accepted(), "the refill regression requires one committed seed section");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                Set.of(committed),
                new RtCore.SharedFrameState(110L, Set.of(committed), initialView)
        );

        SectionKey retiredA = new SectionKey(1, 4, 0);
        SectionKey retiredB = new SectionKey(2, 4, 0);
        SectionKey replacementA = new SectionKey(3, 4, 0);
        SectionKey replacementB = new SectionKey(4, 4, 0);
        RendererViewState firstAuthority = RendererViewState.host(
                111L,
                frameState,
                List.of(committed, retiredA, retiredB)
        );
        require(epoch.captureSuccessorGenerationForTest(firstAuthority, 2),
                "the moving-window regression requires an in-flight successor");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(committed, retiredA, retiredB)),
                "the first bounded successor must include both original additions");

        epoch.observeExplicitWorldRemovalsForTest(Set.of(retiredA, retiredB), Set.of());
        RendererViewState movedAuthority = RendererViewState.host(
                112L,
                frameState,
                List.of(committed, replacementA, replacementB)
        );
        require(epoch.replaceSuccessorGenerationAfterRetirementForTest(movedAuthority, 2),
                "authoritative retirement must version and refill a partially surviving successor");
        Set<SectionKey> replacement = epoch.bootstrapPrioritySectionKeys(false);
        require(replacement.equals(Set.of(committed, replacementA, replacementB)),
                "replacement generation must be refilled from the latest bounded authority");
        require(java.util.Collections.disjoint(replacement, Set.of(retiredA, retiredB)),
                "a replacement generation must never resurrect retired lifetime members");
    }

    private static void slidesBoundedResidentFrontAcrossOversizedAuthority() {
        final int residentLimit = 4_096;
        final int authoritySize = 32_768;
        final int slideSections = 64;
        java.util.ArrayList<SectionKey> authorityKeys = new java.util.ArrayList<>(authoritySize);
        for (int sectionX = 0; sectionX < authoritySize; sectionX++) {
            authorityKeys.add(new SectionKey(sectionX, 4, 0));
        }
        PackedSectionMembership authority = PackedSectionMembership.canonicalDistinct(authorityKeys);
        PackedSectionMembership initialFront = PackedSectionMembership.canonicalDistinct(
                authorityKeys.subList(0, residentLimit)
        );
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch(residentLimit);
        RendererFrameState initialFrame = foregroundFrameState(
                376L,
                2_047.0D * 16.0D + 8.0D,
                72.0D,
                8.0D
        );
        RendererViewState initialView = RendererViewState.host(
                200L,
                initialFrame,
                initialFront.orderedKeys()
        );
        RtCore.SharedFrameState initialShared = new RtCore.SharedFrameState(
                200L,
                initialFront,
                initialView
        );

        epoch.observeVisibleSections(
                initialFrame,
                200L,
                initialFront.orderedKeys(),
                initialFront,
                initialFront.orderedKeys()
        );
        require(epoch.evaluateForTest(
                initialFrame,
                initialFront,
                initialFront,
                streamingSceneReadiness(false)
        ).accepted(), "a complete 4096-section seed front must be eligible for bounded residency testing");
        epoch.commitPresentedFrameGenerationForTest(initialFrame, initialFront, initialShared);
        require(epoch.committedFrontSectionKeys().size() == residentLimit,
                "the seed front must fill but never exceed the configured resident limit");

        PackedSectionMembership predecessor = initialFront;
        for (int generation = 1; generation <= 2; generation++) {
            int cameraSectionX = 2_047 + generation * slideSections;
            long authorityRevision = 200L + generation;
            RendererFrameState movedFrame = foregroundFrameState(
                    376L + generation,
                    cameraSectionX * 16.0D + 8.0D,
                    72.0D,
                    8.0D
            );
            RendererViewState movedAuthority = RendererViewState.host(
                    authorityRevision,
                    movedFrame,
                    authority.orderedKeys()
            );

            require(epoch.captureSuccessorGenerationForTest(movedAuthority, slideSections),
                    "crossing a residency boundary must capture one bounded successor transaction");
            PackedSectionMembership successor = PackedSectionMembership.copyOf(
                    epoch.bootstrapPrioritySectionKeys(false)
            );
            require(successor.size() == residentLimit,
                    "an oversized authority must never expand the resident successor beyond 4096 sections");
            require(successor.size() == Set.copyOf(successor).size(),
                    "the bounded successor must retain unique physical section ownership");
            require(authority.containsAll(successor),
                    "the resident window must remain a strict selection of the current authority");

            java.util.HashSet<SectionKey> entered = new java.util.HashSet<>(successor);
            entered.removeAll(predecessor);
            java.util.HashSet<SectionKey> exited = new java.util.HashSet<>(predecessor);
            exited.removeAll(successor);
            require(!entered.isEmpty() && entered.size() <= slideSections,
                    "one camera slide must admit a non-empty bounded addition batch");
            require(entered.size() == exited.size(),
                    "a full resident window must retire one old owner for every newly admitted owner");

            /* Equal-distance boundary sections retain their stable predecessor slot. */
            int expectedFirstResidentX = generation * slideSections - 1;
            int expectedLastResidentX = expectedFirstResidentX + residentLimit - 1;
            require(successor.contains(new SectionKey(expectedLastResidentX, 4, 0)),
                    "the camera-near edge must enter the bounded successor window");
            require(!successor.contains(new SectionKey(expectedFirstResidentX - 1, 4, 0)),
                    "the far edge must retire when the bounded window advances");
            require(epoch.activeBuildGenerationViewRevision(false) == authorityRevision,
                    "the successor must publish the revision of the authority that selected its membership");
            require(predecessor.contains(new SectionKey(expectedFirstResidentX - 1, 4, 0)),
                    "copy-on-write successor capture must not mutate the committed predecessor generation");

            require(epoch.refreshSuccessorTopologyForTest(
                            new SectionMeshCache.RenderableSectionsSnapshot(
                                    generation,
                                    successor,
                                    successor
                            )
                    ), "the complete bounded successor must freeze one renderable topology generation");
            RendererViewState successorView = RendererViewState.host(
                    authorityRevision,
                    movedFrame,
                    successor.orderedKeys()
            );
            epoch.commitPresentedFrameGenerationForTest(
                    movedFrame,
                    successor,
                    new RtCore.SharedFrameState(authorityRevision, successor, successorView)
            );
            require(epoch.committedFrontSectionKeys().equals(successor),
                    "a complete bounded successor must commit atomically before the next window slide");
            predecessor = successor;
        }
    }

    private static void productionSuccessorUsesLatencyBoundedNearFieldBatch() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(366L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                110L, frameState, List.of(committed)
        );
        require(epoch.evaluateForTest(
                frameState, committedCoverage, committedCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for production batch testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(110L, committedCoverage, committedView)
        );

        java.util.ArrayList<SectionKey> desired = new java.util.ArrayList<>();
        desired.add(committed);
        for (int index = 1; index <= 128; index++) {
            desired.add(new SectionKey(index, 4, 0));
        }
        require(epoch.captureSuccessorGeneration(
                RendererViewState.host(111L, frameState, desired)
        ), "production successor must capture the nearest pending additions");
        require(epoch.bootstrapPrioritySectionKeys(false).size() == 129,
                "a non-full resident window must admit the bounded 256-section growth lane");
        require(RtForegroundSectionEpoch.productionSuccessorAdditionLimit(1, 4_096) == 256,
                "free persistent slots must use the source-preparation-sized growth batch");
        require(RtForegroundSectionEpoch.productionSuccessorAdditionLimit(4_096, 4_096) == 64,
                "a full persistent window must retain the latency-bounded transition batch");
    }

    private static void committedFrontContractsSectionsThatLeftCurrentView() {
        RtForegroundSectionEpoch contractingEpoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(367L, 8.0D, 72.0D, 8.0D);
        SectionKey staleCommitted = new SectionKey(0, 4, 0);
        SectionKey retainedCommitted = new SectionKey(1, 4, 0);
        SectionKey pendingSuccessor = new SectionKey(2, 4, 0);
        Set<SectionKey> initialFront = Set.of(staleCommitted, retainedCommitted);
        RendererViewState initialView = RendererViewState.host(
                100L, frameState, List.copyOf(initialFront)
        );
        RtCore.SharedFrameState initialShared = new RtCore.SharedFrameState(
                100L, initialFront, initialView
        );

        require(contractingEpoch.evaluateCompletedFrameGenerationForTest(
                frameState, initialFront, initialShared, streamingSceneReadiness(false)
        ).accepted(), "complete initial committed front should be presentable");
        contractingEpoch.commitPresentedFrameGenerationForTest(
                frameState, initialFront, initialShared
        );

        RendererViewState successorWithoutStaleSection = RendererViewState.host(
                101L, frameState, List.of(retainedCommitted, pendingSuccessor)
        );
        contractingEpoch.observeVisibleSections(
                frameState,
                101L,
                successorWithoutStaleSection.visibleSectionKeys(),
                successorWithoutStaleSection.visibleSectionKeySet(),
                successorWithoutStaleSection.visibleSectionKeys()
        );
        Set<SectionKey> partialShared = Set.of(retainedCommitted);
        Set<SectionKey> renderable = Set.of(
                staleCommitted, retainedCommitted, pendingSuccessor
        );
        RtCore.SharedFrameState partialSharedFrame = new RtCore.SharedFrameState(
                101L, partialShared, successorWithoutStaleSection
        );

        RtScenePresentationGate.Decision contracted =
                contractingEpoch.evaluateCompletedFrameGenerationForTest(
                        frameState,
                        renderable,
                        partialSharedFrame,
                        streamingSceneReadiness(false)
                );
        require(contracted.accepted(),
                "a stale committed section that left the current authoritative view must not freeze presentation");
        contractingEpoch.commitPresentedFrameGenerationForTest(
                frameState, renderable, partialSharedFrame
        );
        require(contractingEpoch.committedFrontSectionKeys().equals(partialShared),
                "presentation ownership must contract to the surviving shared committed front");

        RtForegroundSectionEpoch visibleHoleEpoch = new RtForegroundSectionEpoch();
        require(visibleHoleEpoch.evaluateCompletedFrameGenerationForTest(
                frameState, initialFront, initialShared, streamingSceneReadiness(false)
        ).accepted(), "negative coverage scenario requires the same complete initial front");
        visibleHoleEpoch.commitPresentedFrameGenerationForTest(
                frameState, initialFront, initialShared
        );
        RendererViewState successorStillReferencingStaleSection = RendererViewState.host(
                101L, frameState, List.of(staleCommitted, retainedCommitted, pendingSuccessor)
        );
        visibleHoleEpoch.observeVisibleSections(
                frameState,
                101L,
                successorStillReferencingStaleSection.visibleSectionKeys(),
                successorStillReferencingStaleSection.visibleSectionKeySet(),
                successorStillReferencingStaleSection.visibleSectionKeys()
        );
        RtCore.SharedFrameState missingVisibleCommittedSection = new RtCore.SharedFrameState(
                101L,
                Set.of(retainedCommitted, pendingSuccessor),
                successorStillReferencingStaleSection
        );
        RtScenePresentationGate.Decision visibleHole =
                visibleHoleEpoch.evaluateCompletedFrameGenerationForTest(
                        frameState,
                        renderable,
                        missingVisibleCommittedSection,
                        streamingSceneReadiness(false)
                );
        require(!visibleHole.accepted()
                        && RtForegroundSectionEpoch.MISSING_SHARED_SECTIONS_REASON.equals(
                        visibleHole.reason()
                ),
                "a missing committed section that remains visible must stay fail-closed");
    }

    private static void committedCoverageProofReusesImmutableGenerationAndInvalidatesExactly() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(367L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey pendingSuccessor = new SectionKey(1, 4, 0);
        Set<SectionKey> initialSections = Set.of(committed);
        RendererViewState initialView = RendererViewState.host(
                200L, frameState, List.of(committed)
        );
        require(epoch.evaluateForTest(
                frameState, initialSections, initialSections, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for validation-publication testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                initialSections,
                new RtCore.SharedFrameState(200L, initialSections, initialView)
        );

        java.util.HashSet<SectionKey> stableRenderable = new java.util.HashSet<>(initialSections);
        RendererViewState successorView = RendererViewState.host(
                201L, frameState, List.of(committed, pendingSuccessor)
        );
        SectionRevisionSnapshot stableSharedRevisions = SectionRevisionSnapshot.constant(
                initialSections, 0L
        );
        RtCore.SharedFrameState stableSharedFrame = RtCore.SharedFrameState.trustedFrozen(
                201L, initialSections, successorView, stableSharedRevisions
        );
        long beforeValidation = epoch.candidateValidationBuildCountForTest();
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState, stableRenderable, stableSharedFrame, streamingSceneReadiness(false)
        ).accepted(), "an incomplete successor must keep the complete committed front eligible");
        long afterFirstValidation = epoch.candidateValidationBuildCountForTest();
        require(afterFirstValidation == beforeValidation + 1L,
                "the first immutable candidate generation must build exactly one coverage proof");
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState, stableRenderable, stableSharedFrame, streamingSceneReadiness(false)
        ).accepted(), "a stable candidate generation must preserve the committed front decision");
        require(epoch.candidateValidationBuildCountForTest() == afterFirstValidation,
                "stable candidate/renderable/shared identities must reuse coverage in O(1)");

        RtCore.SharedFrameState advancedSequenceFrame = RtCore.SharedFrameState.trustedFrozen(
                202L, initialSections, successorView, stableSharedRevisions
        );
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState, stableRenderable, advancedSequenceFrame, streamingSceneReadiness(false)
        ).accepted(), "a fresh dispatch over the same immutable generation must preserve coverage");
        require(epoch.candidateValidationBuildCountForTest() == afterFirstValidation,
                "dispatch sequence advancement alone must not rebuild immutable membership proof");

        java.util.HashSet<SectionKey> rebuiltRenderable = new java.util.HashSet<>(initialSections);
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState, rebuiltRenderable, advancedSequenceFrame, streamingSceneReadiness(false)
        ).accepted(), "an equal-but-new renderable publication must remain semantically valid");
        require(epoch.candidateValidationBuildCountForTest() == afterFirstValidation + 1L,
                "an equal-but-new renderable identity must be revalidated instead of trusted by hash");

        epoch.observeExplicitWorldRemovalsForTest(Set.of(committed), Set.of());
        RtScenePresentationGate.Decision retired = epoch.evaluateCompletedFrameGenerationForTest(
                frameState, rebuiltRenderable, advancedSequenceFrame, streamingSceneReadiness(false)
        );
        require(!retired.accepted()
                        && RtForegroundSectionEpoch.MISSING_SHARED_SECTIONS_REASON.equals(retired.reason()),
                "a retired committed section still present in an old shared frame must fail closed");
        require(epoch.candidateValidationBuildCountForTest() == afterFirstValidation + 2L,
                "retirement must invalidate the prior proof even when all producer identities are unchanged");
    }

    private static void explicitRemovalFenceSurvivesHandoffResetsAndAccumulates() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState initialFrame = foregroundFrameState(368L, 8.0D, 72.0D, 8.0D);
        RendererFrameState movedFrame = foregroundFrameState(369L, 24.0D, 72.0D, 8.0D);
        SectionKey firstRetired = new SectionKey(0, 4, 0);
        SectionKey secondRetired = new SectionKey(1, 4, 0);
        SectionKey survivor = new SectionKey(2, 4, 0);
        SectionKey pendingAddition = new SectionKey(3, 4, 0);
        Set<SectionKey> initialFront = Set.of(firstRetired, secondRetired, survivor);
        RendererViewState initialView = RendererViewState.host(
                400L,
                initialFrame,
                List.copyOf(initialFront)
        );
        RtCore.SharedFrameState initialShared = new RtCore.SharedFrameState(
                400L,
                initialFront,
                initialView
        );
        require(epoch.evaluateCompletedFrameGenerationForTest(
                initialFrame,
                initialFront,
                initialShared,
                streamingSceneReadiness(false)
        ).accepted(), "the removal-fence regression requires a complete initial committed front");
        epoch.commitPresentedFrameGenerationForTest(initialFrame, initialFront, initialShared);

        epoch.observeExplicitWorldRemovalsForTest(Set.of(firstRetired), Set.of());
        /*
         * Production performs these view/handoff transitions between removal batches while the
         * player crosses a section boundary. Neither transition owns renderer-world lifetime and
         * therefore neither may clear the first tombstone.
         */
        epoch.observeBridgeTerrainBacklog(movedFrame, 32, Set.of(), Set.of());
        epoch.observeVisibleSections(
                movedFrame,
                402L,
                List.of(survivor, pendingAddition),
                List.of(survivor, pendingAddition)
        );
        epoch.observeExplicitWorldRemovalsForTest(Set.of(secondRetired), Set.of());

        RendererViewState olderIncompleteCandidate = RendererViewState.host(
                401L,
                movedFrame,
                List.of(survivor, pendingAddition)
        );
        RtCore.SharedFrameState contractedShared = new RtCore.SharedFrameState(
                401L,
                Set.of(survivor),
                olderIncompleteCandidate
        );
        RtScenePresentationGate.Decision contraction =
                epoch.evaluateCompletedFrameGenerationForTest(
                        movedFrame,
                        Set.of(survivor),
                        contractedShared,
                        streamingSceneReadiness(false)
                );
        require(contraction.accepted(),
                "all removal batches must leave required coverage even when the shared candidate trails view authority");
        epoch.commitPresentedFrameGenerationForTest(
                movedFrame,
                Set.of(survivor),
                contractedShared
        );
        require(epoch.committedFrontSectionKeys().equals(Set.of(survivor)),
                "a successful contraction must atomically retire every accumulated removed key");
    }

    private static void removalOutsidePresentedFrontCannotPoisonLaterSuccessor() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(370L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey neverPresentedRetirement = new SectionKey(1, 4, 0);
        RendererViewState initialView = RendererViewState.host(500L, frameState, List.of(committed));
        RtCore.SharedFrameState initialShared = new RtCore.SharedFrameState(
                500L,
                Set.of(committed),
                initialView
        );
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState,
                Set.of(committed),
                initialShared,
                streamingSceneReadiness(false)
        ).accepted(), "the unrelated-retirement regression requires an initial committed front");
        epoch.commitPresentedFrameGenerationForTest(frameState, Set.of(committed), initialShared);

        epoch.observeExplicitWorldRemovalsForTest(Set.of(neverPresentedRetirement), Set.of());
        Set<SectionKey> expanded = Set.of(committed, neverPresentedRetirement);
        RendererViewState expandedView = RendererViewState.host(
                501L,
                frameState,
                List.copyOf(expanded)
        );
        RtCore.SharedFrameState expandedShared = new RtCore.SharedFrameState(
                501L,
                expanded,
                expandedView
        );
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState,
                expanded,
                expandedShared,
                streamingSceneReadiness(false)
        ).accepted(), "a complete later successor may legitimately introduce a coordinate never presented before");
        epoch.commitPresentedFrameGenerationForTest(frameState, expanded, expandedShared);
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState,
                expanded,
                expandedShared,
                streamingSceneReadiness(false)
        ).accepted(),
                "a non-presented historical retirement must not become a tombstone after the key joins a later front");
    }

    private static void terrainReentryCancelsOlderPresentationTombstone() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(371L, 8.0D, 72.0D, 8.0D);
        SectionKey section = new SectionKey(0, 4, 0);
        ChunkKey chunk = section.chunkKey();
        RendererViewState view = RendererViewState.host(600L, frameState, List.of(section));
        RtCore.SharedFrameState shared = new RtCore.SharedFrameState(600L, Set.of(section), view);
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState,
                Set.of(section),
                shared,
                streamingSceneReadiness(false)
        ).accepted(), "the reentry regression requires an initial committed section");
        epoch.commitPresentedFrameGenerationForTest(frameState, Set.of(section), shared);

        SceneDatabase.RemovalProvenance provenance =
                new SceneDatabase.RemovalProvenance(0L, 0L, 0L, 0L, 0L, 0L);
        TerrainResidencySnapshot retired = new TerrainResidencySnapshot(
                1L,
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(chunk),
                Set.of(),
                Set.of(section)
        );
        require(epoch.observeTerrainResidency(retired, provenance),
                "retiring a committed terrain section must establish a presentation fence");
        require(!epoch.evaluateCompletedFrameGenerationForTest(
                frameState,
                Set.of(section),
                shared,
                streamingSceneReadiness(false)
        ).accepted(), "the old shared frame must remain rejected while the section lifetime is retired");

        TerrainResidencySnapshot reentered = new TerrainResidencySnapshot(
                2L,
                Set.of(chunk),
                Set.of(section),
                Set.of(chunk),
                Set.of(),
                Set.of(section),
                Set.of()
        );
        require(!epoch.observeTerrainResidency(reentered, provenance),
                "a pure reentry has no removal work but must still restore presentation ownership");
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState,
                Set.of(section),
                shared,
                streamingSceneReadiness(false)
        ).accepted(),
                "a newer authoritative entered delta must cancel the older key-only tombstone");
    }

    private static void successorTopologyUsesSectionDeltaProof() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch(8);
        RendererFrameState frameState = foregroundFrameState(369L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey successor = new SectionKey(1, 4, 0);
        SectionKey unrelated = new SectionKey(40, 4, 40);
        PackedSectionMembership committedGeneration = PackedSectionMembership.canonicalDistinct(
                List.of(committed)
        );
        RendererViewState committedView = RendererViewState.host(
                300L,
                frameState,
                committedGeneration
        );
        require(epoch.evaluateForTest(
                frameState,
                committedGeneration,
                committedGeneration,
                streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for topology-delta testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedGeneration,
                new RtCore.SharedFrameState(300L, committedGeneration, committedView)
        );
        Set<SectionKey> committedIdentity = epoch.committedFrontSectionKeys();

        PackedSectionMembership successorGeneration = PackedSectionMembership.canonicalDistinct(
                List.of(committed, successor)
        );
        RendererViewState successorView = RendererViewState.host(
                301L,
                frameState,
                successorGeneration
        );
        require(epoch.captureSuccessorGenerationForTest(successorView, 1),
                "a changed authority must capture one bounded successor transaction");
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                1L,
                                successorGeneration,
                                successorGeneration
                        )
                ), "the first topology publication must resolve the successor");
        long initialBuilds = epoch.successorTopologyBuildCountForTest();
        require(initialBuilds == 1L,
                "the first successor topology publication must build exactly one membership");

        PackedSectionMembership unrelatedSceneGrowth = PackedSectionMembership.canonicalDistinct(
                List.of(committed, successor, unrelated)
        );
        epoch.observeSuccessorTopologyChanges(Set.of(unrelated));
        require(!epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                2L,
                                unrelatedSceneGrowth,
                                unrelatedSceneGrowth
                        )
                ), "an unrelated scene topology revision must not rebuild the bounded successor");
        require(epoch.successorTopologyBuildCountForTest() == initialBuilds,
                "unrelated mesh publication must remain O(1) at the successor owner");

        epoch.observeSuccessorTopologyChanges(Set.of(successor));
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                3L,
                                committedGeneration,
                                successorGeneration
                        )
                ), "a successor block mutation that becomes empty must update presentation membership");
        require(epoch.successorTopologyBuildCountForTest() == initialBuilds + 1L,
                "a transaction-local topology delta must rebuild exactly once");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(committedGeneration),
                "resolved empty successor geometry must leave the native presentation generation");

        RtCore.SharedFrameState incompleteSuccessorFrame = new RtCore.SharedFrameState(
                302L,
                committedGeneration,
                successorView
        );
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState,
                committedGeneration,
                incompleteSuccessorFrame,
                streamingSceneReadiness(false)
        ).accepted(), "an incomplete successor must preserve the complete committed front");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedGeneration,
                incompleteSuccessorFrame
        );
        require(epoch.committedFrontSectionKeys() == committedIdentity,
                "stable committed coverage must preserve immutable publication identity across view revisions");
    }

    private static void sourcePreparationLookaheadDoesNotExpandNativeSuccessor() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(369L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                120L, frameState, List.of(committed)
        );
        require(epoch.evaluateForTest(
                frameState, committedCoverage, committedCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for source-lookahead testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(120L, committedCoverage, committedView)
        );

        java.util.ArrayList<SectionKey> desiredKeys = new java.util.ArrayList<>();
        desiredKeys.add(committed);
        for (int index = 1; index <= 1_000; index++) {
            desiredKeys.add(new SectionKey(index, 4, 0));
        }
        PackedSectionMembership desiredMembership = PackedSectionMembership.canonicalDistinct(desiredKeys);
        RendererViewState desired = RendererViewState.host(121L, frameState, desiredMembership);
        require(epoch.captureSuccessorGeneration(desired),
                "the production successor must capture its finite native transaction");

        Set<SectionKey> nativeTransaction = epoch.bootstrapPrioritySectionKeys(false);
        Set<SectionKey> sourcePreparation = epoch.sourcePreparationSectionKeys(desired, false);
        require(nativeTransaction.size() == 257,
                "source preparation must not enlarge the 256-addition native growth successor");
        require(sourcePreparation.size() == 513,
                "source preparation must add exactly 256 bounded lookahead sections");
        require(sourcePreparation.containsAll(nativeTransaction)
                        && sourcePreparation.contains(new SectionKey(512, 4, 0))
                        && !sourcePreparation.contains(new SectionKey(513, 4, 0)),
                "source lookahead must extend the current successor in camera-distance order");
        require(epoch.sourcePreparationSectionKeys(desired, false) == sourcePreparation,
                "an unchanged authority and generation must reuse the immutable source ticket by identity");
        RendererViewState revisionOnly = RendererViewState.host(
                122L,
                frameState,
                desiredMembership
        );
        require(epoch.sourcePreparationSectionKeys(revisionOnly, false) == sourcePreparation,
                "view revision churn over the same packed authority and camera must stay O(1)");
        require(sourcePreparation instanceof PackedSectionMembership,
                "source preparation must publish one packed generation-owned membership");

        SectionKey enteredNearCamera = new SectionKey(-1, 4, 0);
        java.util.ArrayList<SectionKey> enteredDesiredKeys = new java.util.ArrayList<>(desiredKeys);
        enteredDesiredKeys.add(enteredNearCamera);
        RendererViewState enteredDesired = RendererViewState.host(123L, frameState, enteredDesiredKeys);
        Set<SectionKey> enteredPreparation = epoch.sourcePreparationSectionKeys(enteredDesired, false);
        require(enteredPreparation != sourcePreparation
                        && enteredPreparation.contains(enteredNearCamera)
                        && !enteredPreparation.contains(new SectionKey(512, 4, 0)),
                "a newly entered near candidate must displace the farthest lookahead member");

        java.util.ArrayList<SectionKey> changedDesiredKeys = new java.util.ArrayList<>(desiredKeys);
        changedDesiredKeys.remove(new SectionKey(512, 4, 0));
        RendererViewState changedDesired = RendererViewState.host(124L, frameState, changedDesiredKeys);
        Set<SectionKey> changedPreparation = epoch.sourcePreparationSectionKeys(changedDesired, false);
        require(changedPreparation != enteredPreparation
                        && !changedPreparation.contains(enteredNearCamera)
                        && !changedPreparation.contains(new SectionKey(512, 4, 0))
                        && changedPreparation.contains(new SectionKey(513, 4, 0)),
                "entered and exited authority members must update the bounded frontier exactly");

        java.util.ArrayList<SectionKey> reverseDesiredKeys = new java.util.ArrayList<>(changedDesiredKeys);
        java.util.Collections.reverse(reverseDesiredKeys);
        RendererViewState reorderedDesired = RendererViewState.host(
                125L,
                frameState,
                reverseDesiredKeys
        );
        require(epoch.sourcePreparationSectionKeys(reorderedDesired, false) == changedPreparation,
                "equivalent authority input order must reuse the canonical packed publication");

        RendererFrameState movedFrameState = foregroundFrameState(
                370L,
                800 * 16.0D + 8.0D,
                72.0D,
                8.0D
        );
        PackedSectionMembership changedMembership = reorderedDesired.visibleSectionMembership();
        RendererViewState movedView = RendererViewState.host(
                126L,
                movedFrameState,
                changedMembership
        );
        Set<SectionKey> movedPreparation = epoch.sourcePreparationSectionKeys(movedView, false);
        require(movedPreparation != changedPreparation
                        && movedPreparation.contains(new SectionKey(800, 4, 0))
                        && !movedPreparation.contains(new SectionKey(257, 4, 0)),
                "camera movement must reprioritize the exact near-field frontier without changing the transaction");
        RendererViewState movedRevisionOnly = RendererViewState.host(
                127L,
                movedFrameState,
                changedMembership
        );
        require(epoch.sourcePreparationSectionKeys(movedRevisionOnly, false) == movedPreparation,
                "a stable moved-camera frontier must reuse its publication across view revisions");
        require(epoch.bootstrapPrioritySectionKeys(false) == nativeTransaction,
                "querying source preparation must not mutate native successor ownership");

        java.util.ArrayList<SectionKey> disjointSparseKeys = new java.util.ArrayList<>(nativeTransaction);
        for (int index = 0; index < 300; index++) {
            disjointSparseKeys.add(new SectionKey(10_000 + index, 4, 10_000));
        }
        RendererViewState disjointSparseView = RendererViewState.host(
                1271L,
                frameState,
                disjointSparseKeys
        );
        Set<SectionKey> disjointSparsePreparation = epoch.sourcePreparationSectionKeys(
                disjointSparseView,
                false
        );
        require(disjointSparsePreparation.size() == nativeTransaction.size() + 256
                        && disjointSparsePreparation.contains(new SectionKey(10_255, 4, 10_000))
                        && !disjointSparsePreparation.contains(new SectionKey(10_256, 4, 10_000)),
                "camera-disjoint sparse authority must use bounded fallback with exact priority order");

        SectionKey retiredLookahead = new SectionKey(800, 4, 0);
        epoch.observeExplicitWorldRemovalsForTest(Set.of(retiredLookahead), Set.of());
        Set<SectionKey> retiredPreparation = epoch.sourcePreparationSectionKeys(movedRevisionOnly, false);
        require(retiredPreparation != movedPreparation
                        && !retiredPreparation.contains(retiredLookahead),
                "an explicitly retired section must leave the source frontier immediately");

        RendererViewState emptyAuthority = RendererViewState.host(
                128L,
                movedFrameState,
                PackedSectionMembership.empty()
        );
        require(epoch.sourcePreparationSectionKeys(emptyAuthority, false).equals(nativeTransaction),
                "an empty authority must terminate with only the immutable native transaction");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(nativeTransaction),
                "lookahead retirement must preserve native successor membership");
    }

    private static void resolvedEmptySuccessorSectionsDoNotBlockAtomicPresentation() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(365L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey renderableAddition = new SectionKey(1, 4, 0);
        SectionKey emptyAddition = new SectionKey(2, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                100L, frameState, List.of(committed)
        );

        require(epoch.evaluateForTest(
                frameState, committedCoverage, committedCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for empty-topology testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(100L, committedCoverage, committedView)
        );

        RendererViewState desired = RendererViewState.host(
                101L, frameState, List.of(committed, renderableAddition, emptyAddition)
        );
        require(epoch.captureSuccessorGenerationForTest(desired, 2),
                "the mixed-topology successor must be captured as one immutable workset");
        Set<SectionKey> workset = Set.of(committed, renderableAddition, emptyAddition);
        require(epoch.bootstrapPrioritySectionKeys(false).equals(workset),
                "CPU topology resolution must initially target the complete successor workset");

        Set<SectionKey> renderable = Set.of(committed, renderableAddition);
        require(!epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(1L, renderable, renderable)
                ),
                "an unresolved empty candidate must keep the successor in topology resolution");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(workset),
                "unresolved workset members must remain in CPU build priority");

        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(2L, renderable, workset)
                ),
                "a confirmed zero-triangle mesh must resolve successor topology");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(renderable),
                "resolved empty sections must be omitted from native build membership");

        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(3L, committedCoverage, workset)
                ),
                "a pre-commit renderable-to-empty mutation must refresh presentation membership");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(committedCoverage),
                "a section dug empty before commit must be removed from the pending native view");
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(4L, renderable, workset)
                ),
                "a later topology rebuild must be able to restore renderable membership");

        RendererViewState presentationView = epoch.nativeBuildGenerationView(desired, frameState, false);
        require(Set.copyOf(presentationView.visibleSectionKeys()).equals(renderable),
                "the native build successor must contain only renderable topology");
        RtCore.SharedFrameState completeFrame = new RtCore.SharedFrameState(
                101L, renderable, desired
        );
        require(epoch.evaluateCompletedFrameGenerationForTest(
                frameState, renderable, completeFrame, streamingSceneReadiness(false)
        ).accepted(), "complete shared coverage of the renderable successor must pass the strict gate");

        epoch.commitPresentedFrameGenerationForTest(frameState, renderable, completeFrame);
        require(epoch.committedFrontSectionKeys().equals(renderable),
                "atomic commit must retain renderable additions without inventing a TLAS instance for empty topology");
    }

    private static void resolvedEmptySuccessorSectionsAdvanceAndCanBecomeRenderableAgain() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(368L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey firstEmpty = new SectionKey(1, 4, 0);
        SectionKey secondEmpty = new SectionKey(2, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                200L, frameState, List.of(committed)
        );
        require(epoch.evaluateForTest(
                frameState, committedCoverage, committedCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for empty-progress testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(200L, committedCoverage, committedView)
        );

        RendererViewState desired = RendererViewState.host(
                201L, frameState, List.of(committed, firstEmpty, secondEmpty)
        );
        require(epoch.captureSuccessorGenerationForTest(desired, 1),
                "the first empty authority member must enter a bounded successor");
        Set<SectionKey> firstWorkset = Set.of(committed, firstEmpty);
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                1L, committedCoverage, firstWorkset
                        )
                ),
                "the first empty member must resolve successor topology");
        RendererViewState firstPresentationView = epoch.nativeBuildGenerationView(desired, frameState, false);
        require(firstPresentationView.visibleSectionKeys().equals(List.of(committed)),
                "the native build view must exclude a resolved empty section");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(201L, committedCoverage, firstPresentationView)
        );
        require(epoch.resolvedEmptySuccessorSectionKeysForTest().equals(Set.of(firstEmpty)),
                "an empty topology result must remain recorded as authority progress");

        require(epoch.captureSuccessorGenerationForTest(desired, 1),
                "the same authority must continue with its next unresolved member");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(committed, secondEmpty)),
                "the next bounded successor must not replay the first resolved empty member");
        Set<SectionKey> secondWorkset = Set.of(committed, secondEmpty);
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                2L, committedCoverage, secondWorkset
                        )
                ),
                "the second empty member must resolve successor topology");
        RendererViewState secondPresentationView = epoch.nativeBuildGenerationView(desired, frameState, false);
        require(secondPresentationView.visibleSectionKeys().equals(List.of(committed)),
                "the native build view must continue to exclude resolved empty sections");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(202L, committedCoverage, secondPresentationView)
        );
        require(epoch.resolvedEmptySuccessorSectionKeysForTest().equals(Set.of(firstEmpty, secondEmpty)),
                "each completed empty batch must advance authority progress");
        require(!epoch.captureSuccessorGenerationForTest(desired, 1),
                "a fully processed authority must settle without another empty replay");

        epoch.observeSuccessorTopologyChanges(Set.of(new SectionKey(20, 4, 0)));
        require(epoch.resolvedEmptySuccessorSectionKeysForTest().equals(Set.of(firstEmpty, secondEmpty)),
                "an unrelated mesh rebuild must not invalidate empty authority progress");
        require(!epoch.captureSuccessorGenerationForTest(desired, 1),
                "an unrelated mesh rebuild must preserve the settled authority fast path");

        epoch.observeSuccessorTopologyChanges(Set.of(firstEmpty));
        require(epoch.resolvedEmptySuccessorSectionKeysForTest().equals(Set.of(secondEmpty)),
                "a real mesh rebuild must invalidate only the changed empty member");
        require(epoch.captureSuccessorGenerationForTest(desired, 1),
                "an empty section that rebuilt must become eligible for successor admission again");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(committed, firstEmpty)),
                "the rebuilt section must re-enter the bounded transaction without replaying unrelated empties");
    }

    /**
     * Reproduces the real +X residency crash: empty topology is accumulated across successor
     * generations, so generation order need not match canonical section order. A later world
     * retirement must still contract that history through the packed delta path.
     */
    private static void resolvedEmptyRetirementSurvivesNonCanonicalGenerationHistory() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(368L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey firstEmpty = new SectionKey(-2, 4, 0);
        SectionKey secondEmpty = new SectionKey(2, 4, 0);
        PackedSectionMembership committedCoverage = PackedSectionMembership.canonicalDistinct(
                List.of(committed)
        );
        RendererViewState committedView = RendererViewState.host(
                220L,
                frameState,
                committedCoverage
        );
        require(epoch.evaluateForTest(
                frameState,
                committedCoverage,
                committedCoverage,
                streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for empty-history testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(220L, committedCoverage, committedView)
        );

        RendererViewState firstView = RendererViewState.host(
                221L,
                frameState,
                PackedSectionMembership.canonicalDistinct(List.of(committed, firstEmpty))
        );
        require(epoch.captureSuccessorGenerationForTest(firstView, 1),
                "the first empty generation must enter successor ownership");
        require(epoch.refreshSuccessorTopologyForTest(
                new SectionMeshCache.RenderableSectionsSnapshot(
                        1L,
                        committedCoverage,
                        firstView.visibleSectionMembership()
                )
        ), "the first empty generation must resolve topology");
        RendererViewState firstPresentation = epoch.nativeBuildGenerationView(firstView, frameState, false);
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(221L, committedCoverage, firstPresentation)
        );

        RendererViewState secondView = RendererViewState.host(
                222L,
                frameState,
                PackedSectionMembership.canonicalDistinct(List.of(committed, firstEmpty, secondEmpty))
        );
        require(epoch.captureSuccessorGenerationForTest(secondView, 1),
                "the later empty generation must enter after the earlier coordinate settled");
        PackedSectionMembership secondWorkset = PackedSectionMembership.canonicalDistinct(
                List.of(committed, secondEmpty)
        );
        require(epoch.refreshSuccessorTopologyForTest(
                new SectionMeshCache.RenderableSectionsSnapshot(
                        2L,
                        committedCoverage,
                        secondWorkset
                )
        ), "the later empty generation must resolve topology");
        RendererViewState secondPresentation = epoch.nativeBuildGenerationView(secondView, frameState, false);
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(222L, committedCoverage, secondPresentation)
        );
        require(epoch.resolvedEmptySuccessorSectionKeysForTest().equals(Set.of(firstEmpty, secondEmpty)),
                "both cross-generation empty facts must remain authoritative before retirement");

        epoch.observeExplicitWorldRemovalsForTest(Set.of(secondEmpty), Set.of());
        require(epoch.resolvedEmptySuccessorSectionKeysForTest().equals(Set.of(firstEmpty)),
                "world retirement must contract an empty history regardless of generation order");
    }

    private static void topologyOnlySuccessorRetiresWithoutDuplicatePresentation() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(369L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey emptyAddition = new SectionKey(1, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                210L, frameState, List.of(committed)
        );
        require(epoch.evaluateForTest(
                frameState, committedCoverage, committedCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete front must be eligible for topology-only successor testing");
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(210L, committedCoverage, committedView)
        );

        RendererViewState desired = RendererViewState.host(
                211L, frameState, List.of(committed, emptyAddition)
        );
        require(epoch.captureSuccessorGenerationForTest(desired, 1),
                "an empty successor member must still enter the immutable transaction");
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                1L, committedCoverage, Set.of(committed, emptyAddition)
                        )
                ), "the empty successor topology must become resolved");
        require(epoch.hasInFlightSuccessorGeneration(),
                "topology resolution alone must not retire a transaction that can still change before present");
        RendererViewState unchangedPresentation = epoch.nativeBuildGenerationView(desired, frameState, false);
        epoch.commitPresentedFrameGenerationForTest(
                frameState,
                committedCoverage,
                new RtCore.SharedFrameState(211L, committedCoverage, unchangedPresentation)
        );
        require(!epoch.hasInFlightSuccessorGeneration(),
                "a topology-only successor must retire at presentation even when membership identity is unchanged");
        require(epoch.resolvedEmptySuccessorSectionKeysForTest().equals(Set.of(emptyAddition)),
                "topology-only retirement must preserve empty authority progress");
        require(!epoch.captureSuccessorGenerationForTest(desired, 1),
                "the settled authority must not replay a resolved empty successor");
    }

    private static void cameraSectionMovementPreservesInFlightSuccessor() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState initialFrame = foregroundFrameState(363L, 8.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey successorA = new SectionKey(1, 4, 0);
        SectionKey successorB = new SectionKey(2, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                90L, initialFrame, List.of(committed)
        );

        require(epoch.evaluateForTest(
                initialFrame, committedCoverage, committedCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for camera-motion testing");
        epoch.commitPresentedFrameGenerationForTest(
                initialFrame,
                committedCoverage,
                new RtCore.SharedFrameState(90L, committedCoverage, committedView)
        );

        RendererViewState successorView = RendererViewState.host(
                91L, initialFrame, List.of(committed, successorA, successorB)
        );
        require(epoch.captureSuccessorGenerationForTest(successorView, 2),
                "post-commit authority must capture an in-flight successor");
        Set<SectionKey> inFlight = epoch.bootstrapPrioritySectionKeys(false);

        RendererFrameState movedFrame = foregroundFrameState(364L, 24.0D, 72.0D, 8.0D);
        epoch.observeVisibleSections(
                movedFrame,
                92L,
                List.of(committed, successorA, successorB),
                List.of(committed, successorA, successorB)
        );

        require(epoch.bootstrapPrioritySectionKeys(false).equals(inFlight),
                "crossing a camera-section boundary must not discard an immutable in-flight successor");
        require(epoch.activeBuildGenerationViewRevision(false) == 91L,
                "camera movement must retain the successor revision until that transaction commits");

        RendererViewState movedAuthority = RendererViewState.host(
                92L, movedFrame, List.of(committed, successorA, successorB)
        );
        require(!epoch.captureSuccessorGenerationForTest(movedAuthority, 2),
                "a newer camera authority must not supersede an immutable in-flight successor");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(inFlight),
                "camera movement must preserve the exact successor membership until commit");
        require(epoch.activeBuildGenerationViewRevision(false) == 91L,
                "camera movement must preserve the transaction revision consumed by the shared frame");
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(4L, inFlight, inFlight)
                ), "the preserved successor must remain topology-completable after camera movement");
        RendererViewState completedView = RendererViewState.host(
                91L, movedFrame, List.copyOf(inFlight)
        );
        epoch.commitPresentedFrameGenerationForTest(
                movedFrame,
                inFlight,
                new RtCore.SharedFrameState(91L, inFlight, completedView)
        );
        require(epoch.committedFrontSectionKeys().equals(inFlight),
                "the complete pre-move successor must publish before newer camera authority is scheduled");
    }

    private static void cameraSectionMovementInvalidatesEmptyAuthorityRevision() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState initialFrame = foregroundFrameState(370L, 8.0D, 72.0D, 8.0D);
        RendererFrameState movedFrame = foregroundFrameState(371L, 24.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey firstAddition = new SectionKey(1, 4, 0);
        SectionKey secondAddition = new SectionKey(2, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                130L, initialFrame, List.of(committed)
        );
        epoch.observeBridgeTerrainBacklog(initialFrame, 32, Set.of(), Set.of());
        require(epoch.evaluateForTest(
                initialFrame,
                committedCoverage,
                Set.of(),
                committedCoverage,
                streamingSceneReadiness(false),
                32
        ).accepted(), "complete initial generation must be eligible for authority-reset testing");
        epoch.commitPresentedFrameGenerationForTest(
                initialFrame,
                committedCoverage,
                new RtCore.SharedFrameState(130L, committedCoverage, committedView)
        );
        List<SectionKey> desiredSections = List.of(committed, firstAddition, secondAddition);
        epoch.observeVisibleSections(
                initialFrame,
                131L,
                desiredSections,
                desiredSections
        );
        RendererViewState initialAuthority = RendererViewState.host(
                131L, initialFrame, desiredSections
        );
        require(epoch.captureSuccessorGenerationForTest(initialAuthority, 1),
                "the published authority must create its first bounded successor");
        Set<SectionKey> firstBatch = Set.of(committed, firstAddition);
        require(epoch.bootstrapPrioritySectionKeys(false).equals(firstBatch),
                "the first bounded successor must choose the nearest addition");

        epoch.observeBridgeTerrainBacklog(movedFrame, 32, Set.of(), Set.of());
        require(epoch.bootstrapPrioritySectionKeys(false).equals(firstBatch),
                "camera movement before visible publication must preserve the in-flight transaction");
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(3L, firstBatch, firstBatch)
                ),
                "the preserved successor must remain topology-completable after camera movement");
        RendererViewState firstBatchView = RendererViewState.host(
                131L, movedFrame, List.copyOf(firstBatch)
        );
        epoch.commitPresentedFrameGenerationForTest(
                movedFrame,
                firstBatch,
                new RtCore.SharedFrameState(131L, firstBatch, firstBatchView)
        );

        RendererViewState movedAuthority = RendererViewState.host(
                131L, movedFrame, desiredSections
        );
        require(epoch.captureSuccessorGenerationForTest(movedAuthority, 1),
                "an invalidated camera-local authority must fall back to the current view instead of matching empty membership");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(committed, firstAddition, secondAddition)),
                "the completed batch must immediately advance instead of falling back to the frozen initial front");
    }

    private static void cameraMovementRetiresResolvedEmptySuccessorWithoutResurrection() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState initialFrame = foregroundFrameState(372L, 8.0D, 72.0D, 8.0D);
        RendererFrameState movedFrame = foregroundFrameState(373L, 24.0D, 72.0D, 8.0D);
        SectionKey committed = new SectionKey(0, 4, 0);
        SectionKey renderableAddition = new SectionKey(1, 4, 0);
        SectionKey emptyAddition = new SectionKey(2, 4, 0);
        Set<SectionKey> committedCoverage = Set.of(committed);
        RendererViewState committedView = RendererViewState.host(
                140L, initialFrame, List.of(committed)
        );
        require(epoch.evaluateForTest(
                initialFrame, committedCoverage, committedCoverage, streamingSceneReadiness(false)
        ).accepted(), "complete initial generation must be eligible for successor-retire testing");
        epoch.commitPresentedFrameGenerationForTest(
                initialFrame,
                committedCoverage,
                new RtCore.SharedFrameState(140L, committedCoverage, committedView)
        );

        RendererViewState successorView = RendererViewState.host(
                141L, initialFrame, List.of(committed, renderableAddition, emptyAddition)
        );
        require(epoch.captureSuccessorGenerationForTest(successorView, 2),
                "the mixed successor must be captured before camera movement");
        Set<SectionKey> successorWorkset = Set.of(committed, renderableAddition, emptyAddition);
        epoch.observeVisibleSections(
                movedFrame,
                142L,
                List.of(committed, renderableAddition, emptyAddition),
                List.of(committed, renderableAddition, emptyAddition)
        );
        require(epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                5L,
                                Set.of(committed, renderableAddition),
                                successorWorkset
                        )
                ),
                "a moved camera must still resolve the original immutable successor topology");
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(committed, renderableAddition)),
                "confirmed empty topology must remain excluded from the native successor after camera movement");

        epoch.observeExplicitWorldRemovalsForTest(Set.of(emptyAddition), Set.of());
        require(epoch.bootstrapPrioritySectionKeys(false).equals(Set.of(committed, renderableAddition)),
                "retiring an empty successor member must not restart or expand the remaining transaction");
        require(!epoch.refreshSuccessorTopologyForTest(
                        new SectionMeshCache.RenderableSectionsSnapshot(
                                6L,
                                Set.of(committed, renderableAddition),
                                Set.of(committed, renderableAddition)
                        )
                ),
                "a topology refresh after empty-member retirement must preserve resolved presentation membership");

        RendererViewState presentationView = epoch.nativeBuildGenerationView(successorView, movedFrame, false);
        Set<SectionKey> expectedPresentation = Set.of(committed, renderableAddition);
        require(Set.copyOf(presentationView.visibleSectionKeys()).equals(expectedPresentation),
                "the retired empty member must never re-enter the native build view");
        epoch.commitPresentedFrameGenerationForTest(
                movedFrame,
                expectedPresentation,
                new RtCore.SharedFrameState(141L, expectedPresentation, presentationView)
        );
        require(epoch.committedFrontSectionKeys().equals(expectedPresentation),
                "the committed successor must retain only live renderable membership");
        require(!epoch.committedFrontSectionKeys().contains(emptyAddition)
                        && !epoch.resolvedEmptySuccessorSectionKeysForTest().contains(emptyAddition),
                "an explicitly retired empty section must not survive as presented or empty-progress ownership");
    }

    private static void foregroundEpochUsesMinecraftRenderDistanceAndLocalPendingKeys() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(35L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey renderDistanceEdge = new SectionKey(12, 18, 0);
        SectionKey outsideRenderDistance = new SectionKey(13, 4, 0);
        Set<SectionKey> renderable = Set.of(cameraSection, renderDistanceEdge, outsideRenderDistance);
        Set<SectionKey> shared = Set.of(cameraSection, renderDistanceEdge);

        RtScenePresentationGate.Decision localPending = epoch.evaluateForTest(
                frameState,
                renderable,
                Set.of(renderDistanceEdge),
                shared,
                streamingSceneReadiness(false),
                12
        );
        require(!localPending.accepted(), "pending CPU work at Minecraft's render-distance edge must block takeover");
        require(
                RtForegroundSectionEpoch.PENDING_FOREGROUND_SECTIONS_REASON.equals(localPending.reason()),
                "pending foreground section reason mismatch"
        );

        RtScenePresentationGate.Decision distantPending = epoch.evaluateForTest(
                frameState,
                renderable,
                Set.of(outsideRenderDistance),
                shared,
                streamingSceneReadiness(false),
                12
        );
        require(distantPending.accepted(), "pending terrain outside Minecraft's render distance must not block takeover");
        require(
                epoch.frozenSectionKeys().contains(renderDistanceEdge),
                "all vertical sections at the horizontal render-distance edge must belong to the epoch"
        );
        require(
                !epoch.frozenSectionKeys().contains(outsideRenderDistance),
                "sections beyond Minecraft's render distance must remain outside the foreground epoch"
        );

    }

    private static void foregroundEpochTracksBridgeBacklogLocally() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(36L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        epoch.observeBridgeTerrainBacklog(
                frameState,
                12,
                Set.of(new ChunkKey(4, 4)),
                Set.of(new SectionKey(40, 4, 40))
        );
        RtScenePresentationGate.Decision localBridgePending = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection),
                Set.of(),
                Set.of(cameraSection),
                streamingSceneReadiness(false),
                12
        );
        require(!localBridgePending.accepted(), "pending bridge chunk inside render distance must block takeover");

        epoch.observeBridgeTerrainBacklog(
                frameState,
                12,
                Set.of(new ChunkKey(40, 40)),
                Set.of(new SectionKey(40, 4, 40))
        );
        RtScenePresentationGate.Decision distantBridgePending = epoch.evaluateForTest(
                frameState,
                Set.of(cameraSection),
                Set.of(),
                Set.of(cameraSection),
                streamingSceneReadiness(false),
                12
        );
        require(distantBridgePending.accepted(), "bridge work outside render distance must not block foreground takeover");

        require(
                !RtForegroundSectionEpoch.pendingBridgeSectionsRequireCandidateDeferral(
                        Set.of(cameraSection),
                        Set.of(cameraSection),
                        Set.of(cameraSection)
                ),
                "a bridge ticket already represented by the candidate RT frame must not block takeover"
        );
        require(
                RtForegroundSectionEpoch.pendingBridgeSectionsRequireCandidateDeferral(
                        Set.of(cameraSection),
                        Set.of(cameraSection),
                        Set.of()
                ),
                "a bridge ticket absent from the candidate RT frame must remain fail-closed"
        );
    }

    private static void provisionalBootstrapGenerationPreservesAuthoritativeVisibleCoverage() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(37L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey midLoadingSection = new SectionKey(1, 4, 0);
        SectionKey finalLoadingSection = new SectionKey(2, 4, 0);
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(
                java.util.Map.of(
                        cameraSection, singleFaceMesh(cameraSection),
                        midLoadingSection, singleFaceMesh(midLoadingSection),
                        finalLoadingSection, singleFaceMesh(finalLoadingSection)
                ),
                Set.of(),
                false
        );
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());
        epoch.observeVisibleSections(
                frameState,
                List.of(cameraSection, midLoadingSection, finalLoadingSection),
                List.of(cameraSection, finalLoadingSection)
        );
        require(
                !epoch.observeCompletedBootstrapGeneration(
                        frameState,
                        Set.of(cameraSection, midLoadingSection, finalLoadingSection),
                        Set.of()
                ),
                "a sealed CPU generation must not replace the already-published Minecraft foreground authority"
        );

        RtScenePresentationGate.Decision firstRenderableTransaction = epoch.evaluate(
                frameState,
                meshCache,
                Set.of(),
                Set.of(cameraSection, midLoadingSection, finalLoadingSection),
                streamingSceneReadiness(false)
        );
        require(firstRenderableTransaction.accepted(),
                "authoritative visible coverage contained by the sealed provisional generation must be presentable");
        require(
                epoch.frozenSectionKeys().equals(Set.of(cameraSection, midLoadingSection, finalLoadingSection)),
                "published visible authority must remain complete regardless of vanilla compilation state"
        );
    }

    private static void bootstrapGenerationAccumulatesCompletedBatchesWithoutMixingSuccessors() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(374L, 0.0D, 64.0D, 0.0D);
        SectionKey first = new SectionKey(0, 4, 0);
        SectionKey successor = new SectionKey(1, 4, 0);
        SectionKey last = new SectionKey(2, 4, 0);
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());

        require(
                !epoch.observeCompletedBootstrapGeneration(
                        frameState,
                        Map.of(first, 10L, successor, 20L),
                        Set.of(first, successor),
                        Map.of(successor, 20L)
                ),
                "an equal pending successor revision must block bootstrap publication"
        );
        require(
                epoch.observeCompletedBootstrapGeneration(
                        frameState,
                        Map.of(successor, 21L, last, 30L),
                        Set.of(successor, last),
                        Map.of()
                ),
                "a later clean batch must publish the accumulated completed generation"
        );
        require(
                epoch.prewarmSectionKeys().equals(Set.of(first, successor, last)),
                "later completed prewarm batches must not discard clean sections from earlier batches"
        );

        RtForegroundSectionEpoch removalEpoch = new RtForegroundSectionEpoch();
        removalEpoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());
        require(
                !removalEpoch.observeCompletedBootstrapGeneration(
                        frameState,
                        Map.of(first, 31L, successor, 31L),
                        Set.of(first, successor),
                        Map.of(successor, 31L)
                ),
                "a pending survivor must keep the first cumulative generation unpublished"
        );
        require(
                removalEpoch.observeCompletedBootstrapGeneration(
                        frameState,
                        Map.of(first, 32L, successor, 32L, last, 32L),
                        Set.of(successor, last),
                        Map.of()
                ),
                "a completed empty mesh must remove its prior renderable ownership"
        );
        require(
                removalEpoch.prewarmSectionKeys().equals(Set.of(successor, last)),
                "empty completed geometry must not survive in the cumulative prewarm generation"
        );

        removalEpoch.reset();
        require(
                !removalEpoch.observeCompletedBootstrapGeneration(
                        frameState,
                        Map.of(last, 33L),
                        Set.of(last),
                        Map.of()
                ),
                "reset must clear prior ownership instead of combining it with a singleton batch"
        );
        require(removalEpoch.prewarmSectionKeys().isEmpty(), "reset must clear accumulated prewarm ownership");
    }

    private static void minecraftVisibleFrustumOwnsRtBootstrapBeforeVanillaCompilation() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(370L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey stillUncompiledVisibleNeighbor = new SectionKey(1, 4, 0);
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());

        require(
                !epoch.observeCompletedBootstrapGeneration(frameState, Set.of(cameraSection), Set.of()),
                "a completed CPU singleton must not become the RT front before Minecraft publishes a frustum"
        );
        require(epoch.frozenSectionKeys().isEmpty(),
                "pre-frustum CPU completion must not mutate foreground ownership");

        epoch.observeVisibleSections(
                frameState,
                List.of(cameraSection, stillUncompiledVisibleNeighbor),
                List.of(cameraSection)
        );
        require(
                epoch.bootstrapPrioritySectionKeys(true).equals(
                        Set.of(cameraSection, stillUncompiledVisibleNeighbor)
                ),
                "the complete published view must prewarm uncompiled neighbors before first RT presentation"
        );
        require(
                epoch.frozenSectionKeys().equals(Set.of(cameraSection, stillUncompiledVisibleNeighbor)),
                "RT ownership must include visible chunk data without waiting for vanilla mesh compilation"
        );
    }

    private static void packetResidentPrewarmDispatchesWithoutPreemptingPresentation() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(373L, 8.0D, 72.0D, 8.0D);
        SectionKey first = new SectionKey(0, 4, 0);
        SectionKey second = new SectionKey(1, 4, 0);
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(
                Map.of(first, singleFaceMesh(first), second, singleFaceMesh(second)),
                Set.of(),
                false
        );
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());

        require(
                epoch.observeCompletedBootstrapGeneration(frameState, Set.of(first, second), Set.of()),
                "a completed packet-resident local generation must prewarm native ownership before frustum publication"
        );
        require(
                epoch.nativeFrontSectionKeys().equals(Set.of(first, second)),
                "native dispatch must receive the same immutable packet-resident prewarm generation"
        );
        RtCore.SharedFrameState prewarmFrame = new RtCore.SharedFrameState(
                373L,
                Set.of(first, second),
                RendererViewState.host(373L, frameState, List.of(first, second)),
                Map.of(first, 1L, second, 1L)
        );
        RtScenePresentationGate.Decision beforeFrustum = epoch.evaluatePresentationFrame(
                frameState,
                meshCache,
                Set.of(),
                Map.of(),
                prewarmFrame,
                streamingSceneReadiness(false)
        );
        require(
                !beforeFrustum.accepted() && RtForegroundSectionEpoch.EMPTY_EPOCH_REASON.equals(beforeFrustum.reason()),
                "packet-resident prewarm must not present before Minecraft publishes visible authority"
        );

        epoch.observeVisibleSections(frameState, List.of(first, second), List.of(first, second));
        RtScenePresentationGate.Decision afterFrustum = epoch.evaluatePresentationFrame(
                frameState,
                meshCache,
                Set.of(),
                Map.of(),
                prewarmFrame,
                streamingSceneReadiness(false)
        );
        require(afterFrustum.accepted(), "the same fully covered generation must present once Minecraft publishes it");
    }

    private static void incompleteVisibleGenerationCannotPresentPartialFirstFront() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(371L, 8.0D, 72.0D, 8.0D);
        SectionKey provisional = new SectionKey(0, 4, 0);
        SectionKey missingVisible = new SectionKey(1, 4, 0);
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());
        epoch.observeVisibleSections(
                frameState,
                List.of(provisional, missingVisible),
                List.of(provisional)
        );
        require(
                !epoch.observeCompletedBootstrapGeneration(frameState, Set.of(provisional), Set.of()),
                "a partial completed batch must not replace the published visible foreground"
        );
        epoch.observeVisibleSections(
                frameState,
                List.of(provisional, missingVisible),
                List.of(provisional, missingVisible)
        );
        require(
                epoch.frozenSectionKeys().equals(Set.of(provisional, missingVisible)),
                "the immutable first front must retain every published visible section"
        );
        RtScenePresentationGate.Decision preserved = epoch.evaluateForTest(
                frameState,
                Set.of(provisional, missingVisible),
                Set.of(provisional),
                streamingSceneReadiness(false)
        );
        require(
                !preserved.accepted()
                        && RtForegroundSectionEpoch.MISSING_SHARED_SECTIONS_REASON.equals(preserved.reason()),
                "a shared frame missing any visible section must not present as a complete first front"
        );
    }

    private static void sealedFirstVisibleSnapshotCanTakeOverWhileLaterCoverageBuilds() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(3711L, 8.0D, 72.0D, 8.0D);
        SectionKey prewarm = new SectionKey(0, 4, 0);
        SectionKey firstVisible = new SectionKey(1, 4, 0);
        SectionKey laterVisible = new SectionKey(2, 4, 0);
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(
                Map.of(
                        prewarm, singleFaceMesh(prewarm),
                        firstVisible, singleFaceMesh(firstVisible),
                        laterVisible, singleFaceMesh(laterVisible)
                ),
                Set.of(),
                false
        );
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());
        epoch.observeVisibleSections(frameState, List.of(prewarm), List.of(prewarm));
        require(epoch.frozenSectionKeys().equals(Set.of(prewarm)),
                "first visible publication should seed the unpresented prewarm generation");

        epoch.observeVisibleSections(
                frameState,
                List.of(prewarm, firstVisible, laterVisible),
                List.of(prewarm, firstVisible, laterVisible)
        );
        require(epoch.frozenSectionKeys().equals(Set.of(prewarm)),
                "the first Minecraft-visible snapshot must remain a finite front while later coverage enters persistent slots");
        require(
                epoch.bootstrapPrioritySectionKeys(true).equals(Set.of(prewarm)),
                "first-front CPU work must prioritize the sealed coverage instead of the expanding resident union"
        );

        RtCore.SharedFrameState partialPrewarmFrame = new RtCore.SharedFrameState(
                3711L,
                Set.of(prewarm),
                RendererViewState.host(3711L, frameState, List.of(prewarm)),
                Map.of(prewarm, 1L)
        );
        RtScenePresentationGate.Decision partial = epoch.evaluatePresentationFrame(
                frameState,
                meshCache,
                Set.of(),
                Map.of(),
                partialPrewarmFrame,
                streamingSceneReadiness(false)
        );
        require(partial.accepted(),
                "a complete shared frame for the sealed first visible snapshot must take over while later sections continue building");

        RtCore.SharedFrameState completeFrame = new RtCore.SharedFrameState(
                3712L,
                Set.of(prewarm, firstVisible, laterVisible),
                RendererViewState.host(3712L, frameState, List.of(prewarm, firstVisible, laterVisible)),
                Map.of(prewarm, 1L, firstVisible, 1L, laterVisible, 1L)
        );
        require(epoch.evaluatePresentationFrame(
                frameState,
                meshCache,
                Set.of(),
                Map.of(),
                completeFrame,
                streamingSceneReadiness(false)
        ).accepted(), "a later complete shared frame must remain presentable while successor coverage builds");
    }

    private static void pendingExactSectionCannotEnterProvisionalGeneration() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(372L, 8.0D, 72.0D, 8.0D);
        SectionKey completed = new SectionKey(0, 4, 0);
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());
        require(
                !epoch.observeCompletedBootstrapGeneration(frameState, Set.of(completed), Set.of(completed)),
                "a section with a newer pending renderer generation must not be sealed into provisional coverage"
        );
        require(epoch.frozenSectionKeys().isEmpty(), "rejected pending input must not mutate foreground ownership");
    }

    private static void lateDrawableSetImmediatelyFreezesCompleteTransaction() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(39L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey neighbor = new SectionKey(1, 4, 0);
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(
                java.util.Map.of(
                        cameraSection, singleFaceMesh(cameraSection),
                        neighbor, singleFaceMesh(neighbor)
                ),
                Set.of(),
                false
        );
        epoch.observeBridgeTerrainBacklog(frameState, 32, Set.of(), Set.of());
        epoch.observeLoadingFrame(frameState, meshCache, 32, true, Set.of());
        require(epoch.frozenSectionKeys().isEmpty(),
                "an empty Minecraft visible set must not invent a foreground transaction");

        epoch.observeVisibleSections(
                frameState,
                List.of(cameraSection, neighbor),
                List.of(cameraSection, neighbor)
        );
        require(
                !epoch.refreshLoadingForegroundTransaction(frameState, meshCache),
                "authoritative drawable publication must freeze atomically without a second terrain callback"
        );
        require(
                epoch.frozenSectionKeys().equals(Set.of(cameraSection, neighbor)),
                "late drawable sections must preserve the complete authoritative set without intersecting ready meshes"
        );
        require(
                !epoch.refreshLoadingForegroundTransaction(frameState, meshCache),
                "the first finite loading transaction must remain immutable after it is frozen"
        );
    }

    private static void loadingEpochSuppliesFiniteBootstrapPrioritySet() {
        RtForegroundSectionEpoch epoch = new RtForegroundSectionEpoch();
        RendererFrameState frameState = foregroundFrameState(38L, 8.0D, 72.0D, 8.0D);
        SectionKey cameraSection = new SectionKey(0, 4, 0);
        SectionKey backgroundSection = new SectionKey(24, 4, 24);
        SectionMeshCache meshCache = new SectionMeshCache();
        meshCache.applyPrepared(
                java.util.Map.of(
                        cameraSection, singleFaceMesh(cameraSection),
                        backgroundSection, singleFaceMesh(backgroundSection)
                ),
                Set.of(),
                false
        );
        epoch.observeVisibleSections(frameState, List.of(cameraSection));
        epoch.observeLoadingFrame(frameState, meshCache, 32, true, Set.of());
        epoch.observeLoadingFrame(frameState, meshCache, 32, false, Set.of());

        require(
                epoch.frozenSectionKeys().equals(Set.of(cameraSection)),
                "loading epoch must prioritize vanilla-visible geometry, not the resident-distance background"
        );
    }

    private static void verifiedForegroundEpochTakesOverWithoutArtificialStabilityDelay() {
        RtVisualStabilityTracker tracker = new RtVisualStabilityTracker(3, 2);
        RtScenePresentationGate.Decision verifiedEpoch = RtScenePresentationGate.Decision.accepted(
                RtForegroundSectionEpoch.READY_REASON,
                1.0F
        );
        RtSceneReadiness streamingReadiness = streamingSceneReadiness(false);
        RtVisualStabilityTracker.Decision stability = tracker.evaluate(
                34L,
                verifiedEpoch,
                streamingReadiness,
                RendererUpdateLoop.BacklogSnapshot.empty(),
                true
        );
        require(stability.accepted(), "dispatch-proven foreground epoch must not wait three redundant screen frames");
        require(stability.stableFrames() == 3, "verified foreground epoch should atomically satisfy stability");

        RtVisualOutputGate.Decision visualDecision = RendererCore.visualDecisionWithStability(
                RtVisualOutputGate.Decision.accepted(verifiedEpoch.reason(), verifiedEpoch),
                verifiedEpoch,
                stability
        );
        require(
                RendererCore.renderReplacementDecisionAllowsPresentation(visualDecision),
                "verified foreground epoch must be eligible for immediate main-world replacement"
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
                !RendererCore.shouldSubmitRtMeshBackfill(
                        96,
                        new RendererUpdateLoop.BacklogSnapshot(
                                0, 0, 0, 0, 4, 4, 4, 4, 4, 96, 5_595, 0L
                        ),
                        new RtSceneReadiness(true, 92, 4, 32000L, 8000L, 10L, 11L, true)
                ),
                "far renderable cache entries outside the active RT authority must not keep backfill hot"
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

    private static void renderReplacementRequiresStrictReadyRtScene() {
        RtScenePresentationGate.Decision streamingScene =
                RtScenePresentationGate.Decision.accepted(
                        RtScenePresentationGate.STREAMING_READY_REASON,
                        0.75F
                );
        RtVisualOutputGate.Decision acceptedStreamingVisual =
                RtVisualOutputGate.Decision.accepted(streamingScene.reason(), streamingScene);
        RtVisualStabilityTracker.Decision stableStreaming =
                RtVisualStabilityTracker.Decision.accepted(
                        RtScenePresentationGate.STREAMING_READY_REASON,
                        3,
                        3
                );

        RtVisualOutputGate.Decision streamingDecision = RendererCore.visualDecisionWithStability(
                acceptedStreamingVisual,
                streamingScene,
                stableStreaming
        );

        require(streamingDecision.accepted(), "stable covered streaming RT scene may remain a visual candidate");
        require(
                !RendererCore.renderReplacementDecisionAllowsPresentation(streamingDecision),
                "render replacement must not consume a streaming RT scene before strict world readiness"
        );
        require(
                RtScenePresentationGate.STREAMING_READY_REASON.equals(streamingDecision.reason()),
                "streaming candidate decision should preserve the committed scene reason"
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

    private static void renderReplacementRefreshesFreshSharedFrameDuringTransientGate() {
        RtScenePresentationGate.Decision strictReadyScene =
                RtScenePresentationGate.Decision.accepted(
                        RtSceneReadiness.READY_REASON,
                        1.0F
                );
        RtVisualOutputGate.Decision acceptedStrictReadyCandidate =
                RtVisualOutputGate.Decision.accepted(strictReadyScene.reason(), strictReadyScene);
        RtVisualStabilityTracker.Decision strictFreshnessWait =
                RtVisualStabilityTracker.Decision.rejected(
                        RtVisualStabilityTracker.WAITING_FOR_STABLE_READY_FRAMES_REASON,
                        2,
                        3
                );
        RtVisualOutputGate.Decision strictFreshnessDecision = RendererCore.visualDecisionWithStability(
                acceptedStrictReadyCandidate,
                strictReadyScene,
                strictFreshnessWait
        );
        require(
                RendererCore.renderReplacementAllowsFreshSharedRefresh(strictFreshnessDecision, 100L, 106L, true),
                "committed render replacement may refresh only while a complete ready scene waits for stability"
        );

        RtScenePresentationGate.Decision rejectedScene =
                RtScenePresentationGate.Decision.rejected(
                        RtSceneReadiness.WORLD_TLAS_REVISION_NOT_CURRENT_REASON,
                        0.75F
                );
        RtScenePresentationGate.Decision streamingCandidate =
                RtScenePresentationGate.Decision.accepted(
                        RtScenePresentationGate.STREAMING_READY_REASON,
                        0.75F
                );
        RtVisualOutputGate.Decision acceptedStreamingCandidate =
                RtVisualOutputGate.Decision.accepted(streamingCandidate.reason(), streamingCandidate);
        RtVisualStabilityTracker.Decision transientWait =
                RtVisualStabilityTracker.Decision.rejected(
                        RtVisualStabilityTracker.TRANSIENT_UNREADY_GRACE_REASON
                                + ":"
                                + RtScenePresentationGate.STREAMING_READY_REASON,
                        3,
                        3
                );
        RtVisualOutputGate.Decision transientDecision = RendererCore.visualDecisionWithStability(
                acceptedStreamingCandidate,
                rejectedScene,
                transientWait
        );

        require(
                !RendererCore.renderReplacementDecisionAllowsPresentation(transientDecision),
                "transient scene gate wait should not be treated as a fully accepted visual frame"
        );
        require(
                !RendererCore.renderReplacementAllowsFreshSharedRefresh(transientDecision, 100L, 106L, true),
                "committed render replacement must not refresh the main view from an incomplete streaming scene"
        );
        require(
                RendererCore.renderReplacementAllowsFreshSharedRefresh(
                        transientDecision,
                        100L,
                        106L,
                        true,
                        true
                ),
                "a completed shared frame that independently proves frozen-epoch coverage must replace a stale hold"
        );
        require(
                RendererCore.renderReplacementAllowsFreshSharedRefresh(
                        transientDecision,
                        100L,
                        106L,
                        false,
                        true
                ),
                "a complete frozen-epoch generation must perform first takeover while its successor is pending"
        );
        RtScenePresentationGate.Decision pendingDynamicScene =
                RtScenePresentationGate.Decision.rejected(
                        RtSceneReadiness.RT_DYNAMIC_BUILD_PENDING_REASON,
                        1.0F
                );
        RtVisualOutputGate.Decision pendingDynamicDecision = RendererCore.visualDecisionWithStability(
                acceptedStreamingCandidate,
                pendingDynamicScene,
                transientWait
        );
        require(
                RendererCore.renderReplacementAllowsFreshSharedRefresh(
                        pendingDynamicDecision,
                        100L,
                        106L,
                        true,
                        true
                ),
                "a compatible committed front must keep refreshing while the next dynamic generation builds"
        );
        require(
                !RendererCore.renderReplacementAllowsFreshSharedRefresh(
                        pendingDynamicDecision,
                        100L,
                        106L,
                        true,
                        false
                ),
                "next-generation dynamic work must not bypass committed-front compatibility"
        );
        require(
                !RendererCore.renderReplacementAllowsFreshSharedRefresh(transientDecision, 100L, 113L, true),
                "fresh shared refresh must not hide frames outside the presentation freshness fence"
        );
        require(
                !RendererCore.renderReplacementAllowsFreshSharedRefresh(transientDecision, 100L, 106L, false),
                "a pending candidate without an independently complete generation must not bypass pre-takeover deferral"
        );

        RtVisualStabilityTracker.Decision hardReject =
                RtVisualStabilityTracker.Decision.rejected(
                        RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON,
                        0,
                        3
                );
        RtVisualOutputGate.Decision hardRejectedDecision = RendererCore.visualDecisionWithStability(
                acceptedStreamingCandidate,
                rejectedScene,
                hardReject
        );
        require(
                !RendererCore.renderReplacementAllowsFreshSharedRefresh(hardRejectedDecision, 100L, 106L, true),
                "hard scene gate failures must not be converted into render replacement refreshes"
        );
        require(
                !RendererCore.renderReplacementAllowsFreshSharedRefresh(
                        hardRejectedDecision,
                        100L,
                        106L,
                        true,
                        true
                ),
                "foreground compatibility must never override a missing world TLAS"
        );
    }

    private static void renderReplacementNeverDefersToVanillaBeforeFirstCommittedFrame() {
        require(
                !RendererCore.renderReplacementHasCommittedFrame(0L, false),
                "render replacement must know when no RT-owned frame has been committed yet"
        );
        require(
                RendererCore.renderReplacementHasCommittedFrame(1L, false),
                "accepted RT replacement frames must count as committed RT-owned output"
        );
        require(
                RendererCore.renderReplacementHasCommittedFrame(0L, true),
                "a committed presentation bridge frame must count as RT-owned output"
        );
        require(
                !RendererCore.renderReplacementOwnsWorldTail(false, 1L, true),
                "vanilla world tail ownership must remain intact while replacement is disabled"
        );
        require(
                RendererCore.renderReplacementOwnsWorldTail(true, 1L, false),
                "a committed RT replacement frame must take ownership of the vanilla world tail"
        );
        RuntimeException negative = expectFailure(
                () -> RendererCore.renderReplacementHasCommittedFrame(-1L, false)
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

    private static void minecraftFramePacingForcesImmediatePresentOnlyWhenSafe() {
        String previousReplacement = System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
        String previousForce = System.getProperty(MinecraftFramePacingPolicy.FORCE_IMMEDIATE_PRESENT_PROPERTY);
        try {
            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "true");
            System.clearProperty(MinecraftFramePacingPolicy.FORCE_IMMEDIATE_PRESENT_PROPERTY);
            require(
                    MinecraftFramePacingPolicy.selectPresentMode(
                            java.util.List.of(
                                    com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO,
                                    com.mojang.blaze3d.systems.GpuSurface.PresentMode.IMMEDIATE
                            ),
                            com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO
                    ) == com.mojang.blaze3d.systems.GpuSurface.PresentMode.IMMEDIATE,
                    "RT replacement high-FPS mode must force non-vsync immediate present when the surface supports it"
            );
            require(
                    MinecraftFramePacingPolicy.selectPresentMode(
                            java.util.List.of(com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO),
                            com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO
                    ) == com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO,
                    "frame pacing policy must not select unsupported present modes"
            );

            System.setProperty(MinecraftFramePacingPolicy.FORCE_IMMEDIATE_PRESENT_PROPERTY, "false");
            require(
                    MinecraftFramePacingPolicy.selectPresentMode(
                            java.util.List.of(
                                    com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO,
                                    com.mojang.blaze3d.systems.GpuSurface.PresentMode.IMMEDIATE
                            ),
                            com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO
                    ) == com.mojang.blaze3d.systems.GpuSurface.PresentMode.FIFO,
                    "explicit forceImmediatePresent=false must preserve the vanilla present mode"
            );
        } finally {
            restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousReplacement);
            restoreProperty(MinecraftFramePacingPolicy.FORCE_IMMEDIATE_PRESENT_PROPERTY, previousForce);
        }
    }

    private static void minecraftFramePacingHighFpsModeTracksSmokeLimitOverride() {
        String previousReplacement = System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
        String previousSmokeLimit = System.getProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY);
        String previousRuntimeLimit = System.getProperty(MinecraftFramePacingPolicy.FRAME_LIMIT_OVERRIDE_PROPERTY);
        try {
            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "false");
            System.clearProperty(MinecraftFramePacingPolicy.FRAME_LIMIT_OVERRIDE_PROPERTY);
            System.setProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, "259");
            require(
                    !MinecraftFramePacingPolicy.highFpsModeEnabled(),
                    "smoke frame limit below Minecraft's limiter bypass must not imply high-FPS present ownership"
            );
            System.setProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, "260");
            require(
                    MinecraftFramePacingPolicy.highFpsModeEnabled(),
                    "smoke frame limit at Minecraft's limiter bypass must enable high-FPS present ownership"
            );
            require(
                    MinecraftFramePacingPolicy.summary().contains("smokeFrameLimitOverride=260"),
                    "frame pacing summary must expose the effective smoke FPS override for smoke logs"
            );
        } finally {
            restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousReplacement);
            restoreProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, previousSmokeLimit);
            restoreProperty(MinecraftFramePacingPolicy.FRAME_LIMIT_OVERRIDE_PROPERTY, previousRuntimeLimit);
        }
    }

    private static void minecraftFramePacingRequiresExplicitNativeSurfacePresentBypass() {
        String previousReplacement = System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
        String previousBypass = System.getProperty(MinecraftFramePacingPolicy.BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY);
        String previousSmokeLimit = System.getProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY);
        try {
            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "true");
            System.clearProperty(MinecraftFramePacingPolicy.BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY);
            System.clearProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY);
            require(
                    !MinecraftFramePacingPolicy.bypassNativeSurfacePresentEnabled(),
                    "RT replacement must preserve Minecraft's native surface present unless explicitly overridden"
            );
            require(
                    !MinecraftFramePacingPolicy.shouldBypassNativeSurfacePresent(),
                    "default RT replacement must let GlSurface.present swap the visible window"
            );
            require(
                    MinecraftFramePacingPolicy.summary().contains("nativeSurfacePresentsAllowed="),
                    "frame pacing summary must expose native surface present allow counts"
            );

            System.setProperty(MinecraftFramePacingPolicy.BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY, "true");
            require(
                    MinecraftFramePacingPolicy.bypassNativeSurfacePresentEnabled(),
                    "native surface present bypass must remain available only for explicit benchmark runs"
            );
            require(
                    MinecraftFramePacingPolicy.shouldBypassNativeSurfacePresent(),
                    "explicit native surface bypass must cancel GlSurface.present before glfwSwapBuffers"
            );

            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "false");
            System.clearProperty(MinecraftFramePacingPolicy.BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY);
            System.setProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, "260");
            require(
                    !MinecraftFramePacingPolicy.bypassNativeSurfacePresentEnabled(),
                    "smoke high-FPS limiter bypass must not black-screen the window by skipping native present"
            );

            System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "true");
            System.setProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, "600");
            require(
                    !MinecraftFramePacingPolicy.shouldBypassNativeSurfacePresent(),
                    "500+ FPS benchmark must preserve every native surface present by default"
            );
            require(
                    !MinecraftFramePacingPolicy.shouldBypassNativeSurfacePresent(),
                    "high-FPS mode must not silently bypass a later visible present"
            );
        } finally {
            restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousReplacement);
            restoreProperty(MinecraftFramePacingPolicy.BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY, previousBypass);
            restoreProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, previousSmokeLimit);
        }
    }

    private static void minecraftRenderFrameTimingSummaryExposesPresentStages() {
        String summary = MinecraftRenderFrameTiming.summary();
        require(summary.contains("surfacePresent"), "Minecraft frame timing summary must expose surface present timing");
        require(summary.contains("frameLimiter"), "Minecraft frame timing summary must expose frame limiter timing");
        require(summary.contains("gameRender"), "Minecraft frame timing summary must expose game render timing");
    }

    private static void minecraftRenderFrameTimingSamplesWithoutPerFrameDiagnostics() {
        String previous = System.getProperty(MinecraftRenderFrameTiming.ENABLED_PROPERTY);
        try {
            System.clearProperty(MinecraftRenderFrameTiming.ENABLED_PROPERTY);
            require(MinecraftRenderFrameTiming.shouldSampleFrame(1L, 64L),
                    "outer-frame diagnostics should capture the first frame");
            require(!MinecraftRenderFrameTiming.shouldSampleFrame(2L, 64L),
                    "outer-frame diagnostics must not allocate and update atomics every frame");
            require(MinecraftRenderFrameTiming.shouldSampleFrame(64L, 64L),
                    "outer-frame diagnostics should retain periodic coverage");
            System.setProperty(MinecraftRenderFrameTiming.ENABLED_PROPERTY, "false");
            require(!MinecraftRenderFrameTiming.shouldSampleFrame(64L, 64L),
                    "disabled outer-frame diagnostics must not sample");
        } finally {
            restoreProperty(MinecraftRenderFrameTiming.ENABLED_PROPERTY, previous);
        }
    }

    private static void overlayDisplayRefreshesFiveTimesPerSecondWithWindowAverageFps() {
        require(RtDebugOverlay.shouldRefreshDisplay(1_000_000_000L, 999_999_999L),
                "overlay must refresh after its display deadline");
        require(!RtDebugOverlay.shouldRefreshDisplay(1_100_000_000L, 1_200_000_000L),
                "overlay must retain its visible FPS text inside the 200ms cadence window");
        require(RtDebugOverlay.DISPLAY_REFRESH_NANOS == 200_000_000L,
                "overlay FPS display must update exactly five times per second");
        require("5.0".equals(RendererTelemetry.fpsString(200_000_000L)),
                "a 200ms completed frame must report 5 FPS");
        require("1000.0".equals(RendererTelemetry.fpsString(1_000_000L)),
                "a 1ms frame must report 1000 FPS without averaging");
    }

    private static void pipelineStatusLogGateRatesInitialPeriodicSlowFramesAndFailures() {
        PipelineStatusLogGate gate = new PipelineStatusLogGate(10L, 4L);

        for (long frame = 1L; frame <= 8L; frame++) {
            PipelineStatusLogGate.Decision decision = gate.evaluate(frame, 0L, 0L);
            require(decision.shouldLog(), "initial pipeline status frames should be logged");
            require(decision.reason().contains("initial"), "initial pipeline status reason missing");
        }
        require(
                !gate.evaluate(8L, 0L, 0L).shouldLog(),
                "duplicate status evaluation for the same frame must not spam logs"
        );
        require(!gate.evaluate(9L, 0L, 0L).shouldLog(), "non-periodic quiet frame should be skipped");

        PipelineStatusLogGate.Decision periodic = gate.evaluate(10L, 0L, 0L);
        require(periodic.shouldLog(), "periodic pipeline status frame should be logged");
        require("periodic".equals(periodic.reason()), "periodic status reason mismatch");

        PipelineStatusLogGate.Decision firstSlow = gate.evaluate(11L, 1L, 0L);
        require(firstSlow.shouldLog(), "first slow-frame milestone should be logged");
        require(firstSlow.reason().contains("slowFrame"), "slow-frame status reason missing");

        PipelineStatusLogGate.Decision eighthSlow = gate.evaluate(12L, 8L, 0L);
        require(eighthSlow.shouldLog(), "initial slow-frame milestones should be logged");
        require(!gate.evaluate(13L, 9L, 0L).shouldLog(), "slow-frame logs must be rate-limited after the initial window");

        PipelineStatusLogGate.Decision twelfthSlow = gate.evaluate(14L, 12L, 0L);
        require(twelfthSlow.shouldLog(), "slow-frame interval milestone should be logged");
        require(twelfthSlow.reason().contains("slowFrame"), "slow-frame interval reason missing");

        PipelineStatusLogGate.Decision failure = gate.evaluate(14L, 12L, 1L);
        require(failure.shouldLog(), "new presentation failure should log even on an already logged frame");
        require(failure.warn(), "presentation failure status should be warning-level");
        require("presentationFailure".equals(failure.reason()), "presentation failure reason mismatch");

        require(
                expectFailure(() -> new PipelineStatusLogGate(0L, 1L)) instanceof IllegalArgumentException,
                "invalid pipeline status frame interval should be rejected"
        );
        require(
                expectFailure(() -> gate.evaluate(0L, 0L, 0L)) instanceof IllegalArgumentException,
                "invalid pipeline status frame count should be rejected"
        );
    }

    private static void frameEndTimingLogGateRateLimitsSlowFrames() {
        FrameEndTimingLogGate gate = new FrameEndTimingLogGate(10L, 4L);

        for (long frame = 1L; frame <= 8L; frame++) {
            FrameEndTimingLogGate.Decision decision = gate.evaluate(frame, false);
            require(decision.shouldLog(), "initial frame-end timing frames should be logged");
            require(decision.reason().contains("initial"), "initial frame-end timing reason missing");
        }
        require(
                !gate.evaluate(8L, false).shouldLog(),
                "duplicate frame-end timing evaluation for one frame must not spam logs"
        );
        require(!gate.evaluate(9L, false).shouldLog(), "quiet non-periodic frame-end timing should be skipped");

        FrameEndTimingLogGate.Decision periodic = gate.evaluate(10L, false);
        require(periodic.shouldLog(), "periodic frame-end timing should be logged");
        require("periodic".equals(periodic.reason()), "periodic frame-end timing reason mismatch");

        FrameEndTimingLogGate.Decision firstSlow = gate.evaluate(11L, true);
        require(firstSlow.shouldLog(), "first frame-end slow sample should be logged");
        require(firstSlow.reason().contains("slowFrame"), "frame-end slow reason missing");

        for (long frame = 12L; frame <= 13L; frame++) {
            require(!gate.evaluate(frame, true).shouldLog(), "frame-end slow logging should be rate-limited");
        }
        FrameEndTimingLogGate.Decision fourthSlow = gate.evaluate(14L, true);
        require(fourthSlow.shouldLog(), "frame-end slow interval milestone should be logged");
        require(fourthSlow.slowFrameSamples() == 4L, "frame-end slow sample count mismatch");

        require(
                expectFailure(() -> new FrameEndTimingLogGate(0L, 1L)) instanceof IllegalArgumentException,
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

    private static void postVanillaPresentationObservesOnlyRasterOwnedFrames() {
        require(
                RendererCore.shouldObservePostVanillaPresentation(true, true),
                "post-vanilla diagnostic must remain enabled after the vanilla world frame graph"
        );
        require(
                !RendererCore.shouldObservePostVanillaPresentation(true, false),
                "RT-owned world frames must not be misclassified as post-vanilla presentation"
        );
        require(
                !RendererCore.shouldObservePostVanillaPresentation(false, true),
                "post-vanilla diagnostic must remain disabled without a presentation bridge"
        );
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

            RtVisualStabilityTracker tracker = new RtVisualStabilityTracker(3, 2);
            for (int sequence = 19; sequence <= 21; sequence++) {
                RtVisualStabilityTracker.Decision decision = tracker.evaluate(
                        solidSnapshot(sequence, 4, 4, rgba8(70, 170, 110, 255)),
                        explicitStreamingDecision,
                        streamingScene,
                        emptyBacklog,
                        true
                );
                boolean shouldAccept = sequence == 21;
                require(
                        decision.accepted() == shouldAccept,
                        "covered streaming diagnostics should pass only after the stable-frame threshold"
                );
                if (shouldAccept) {
                    require(
                            RtScenePresentationGate.STREAMING_READY_REASON.equals(decision.reason()),
                            "accepted streaming stability reason mismatch"
                    );
                    RtVisualOutputGate.Decision diagnosticStreamingDecision =
                            RendererCore.visualDecisionWithStability(
                                    RtVisualOutputGate.Decision.accepted(
                                            explicitStreamingDecision.reason(),
                                            explicitStreamingDecision
                                    ),
                                    strictDecision,
                                    decision
                            );
                    require(
                            !RendererCore.renderReplacementDecisionAllowsPresentation(diagnosticStreamingDecision),
                            "main-world replacement must not consume stable streaming diagnostics"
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
        RtVisualStabilityTracker tracker = new RtVisualStabilityTracker(3, 2);
        RtSceneReadiness ready = readyScene();
        RendererUpdateLoop.BacklogSnapshot emptyBacklog = RendererUpdateLoop.BacklogSnapshot.empty();
        RtScenePresentationGate.Decision readyDecision = RtScenePresentationGate.evaluate(
                solidSnapshot(18L, 4, 4, rgba8(90, 160, 80, 255)),
                ready,
                emptyBacklog,
                true,
                0.05F
        );

        RtVisualStabilityTracker.Decision first = tracker.evaluate(
                solidSnapshot(18L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(!first.accepted(), "first ready RT frame must not immediately replace vanilla output");
        require(first.stableFrames() == 1, "first ready frame should count as one stable frame");

        RtVisualStabilityTracker.Decision duplicate = tracker.evaluate(
                solidSnapshot(18L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(!duplicate.accepted(), "reusing one RT readback must not satisfy visual stability");
        require(duplicate.stableFrames() == 1, "duplicate frame must not advance stable-frame count");

        RtVisualStabilityTracker.Decision second = tracker.evaluate(
                solidSnapshot(19L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(!second.accepted(), "second ready RT frame is still below the stability threshold");
        require(second.stableFrames() == 2, "second unique ready frame should advance stability");

        RtVisualStabilityTracker.Decision reset = tracker.evaluate(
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

        RtVisualStabilityTracker.Decision afterReset = tracker.evaluate(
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
        RtVisualStabilityTracker.Decision transientGrace = tracker.evaluate(
                solidSnapshot(22L, 4, 4, rgba8(90, 160, 80, 255)),
                transientDecision,
                transientPendingSection,
                emptyBacklog,
                true
        );
        require(!transientGrace.accepted(), "transient RT work before stable output must wait for stability");
        require(transientGrace.stableFrames() == 2, "short transient RT work should preserve stability history");

        RtVisualStabilityTracker.Decision duplicateReady = tracker.evaluate(
                solidSnapshot(22L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision, ready, emptyBacklog, true);
        require(!duplicateReady.accepted(), "duplicate ready frame must not complete stability after transient work");
        RtVisualStabilityTracker.Decision third = tracker.evaluate(
                solidSnapshot(23L, 4, 4, rgba8(90, 160, 80, 255)),
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        require(third.accepted(), "third consecutive fresh ready RT frame should pass visual stability");
        require(third.stableFrames() == 3, "accepted stability count mismatch");

        for (long sequence = 24L; sequence <= 25L; sequence++) {
            RtVisualStabilityTracker.Decision transientHold = tracker.evaluate(
                    solidSnapshot(sequence, 4, 4, rgba8(90, 160, 80, 255)),
                    transientDecision,
                    transientPendingSection,
                    emptyBacklog,
                true
            );
            require(
                    RtScenePresentationGate.STREAMING_READY_REASON.equals(transientHold.reason()),
                    "diagnostic streaming candidate may become stable without being consumed by replacement"
            );
            require(transientHold.stableFrames() >= 3, "streaming committed frames should preserve stability");
            RtVisualOutputGate.Decision diagnosticStreamingDecision = RendererCore.visualDecisionWithStability(
                    RtVisualOutputGate.Decision.accepted(transientDecision.reason(), transientDecision),
                    RtScenePresentationGate.Decision.rejected(
                            RtSceneReadiness.WORLD_TLAS_REVISION_NOT_CURRENT_REASON,
                            0.75F
                    ),
                    transientHold
            );
            require(
                    !RendererCore.renderReplacementDecisionAllowsPresentation(diagnosticStreamingDecision),
                    "main-world replacement must keep vanilla visible while streaming diagnostics are stable"
            );
        }

        RtVisualStabilityTracker.Decision continuedTransientCatchup = tracker.evaluate(
                solidSnapshot(26L, 4, 4, rgba8(90, 160, 80, 255)),
                transientDecision,
                transientPendingSection,
                emptyBacklog,
                true
        );
        require(
                RtScenePresentationGate.STREAMING_READY_REASON.equals(continuedTransientCatchup.reason()),
                "diagnostic streaming catch-up may remain stable without strict replacement readiness"
        );
        RtVisualOutputGate.Decision continuedDiagnosticStreamingDecision = RendererCore.visualDecisionWithStability(
                RtVisualOutputGate.Decision.accepted(transientDecision.reason(), transientDecision),
                RtScenePresentationGate.Decision.rejected(
                        RtSceneReadiness.WORLD_TLAS_REVISION_NOT_CURRENT_REASON,
                        0.75F
                ),
                continuedTransientCatchup
        );
        require(
                !RendererCore.renderReplacementDecisionAllowsPresentation(continuedDiagnosticStreamingDecision),
                "main-world replacement must continue rejecting stable streaming diagnostics"
        );

        RtVisualStabilityTracker.Decision catastrophicRegression = tracker.evaluate(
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
        RtVisualStabilityTracker tracker = new RtVisualStabilityTracker(3, 2);
        RtSceneReadiness ready = readyScene();
        RendererUpdateLoop.BacklogSnapshot emptyBacklog = RendererUpdateLoop.BacklogSnapshot.empty();
        RtScenePresentationGate.Decision readyDecision =
                RtScenePresentationGate.Decision.accepted(RtSceneReadiness.READY_REASON, 1.0F);

        RtVisualStabilityTracker.Decision first = tracker.evaluate(
                30L,
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        RtVisualStabilityTracker.Decision duplicate = tracker.evaluate(
                30L,
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        RtVisualStabilityTracker.Decision second = tracker.evaluate(
                31L,
                readyDecision,
                ready,
                emptyBacklog,
                true
        );
        RtVisualStabilityTracker.Decision third = tracker.evaluate(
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

    private static SectionTriangleMesh singleFaceMesh(SectionKey key) {
        return new SectionTriangleMesh(
                key,
                new short[]{0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0},
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{1},
                new byte[]{0},
                new byte[]{0}
        );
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
                RendererFrameCausality.untraced(sequence),
                width,
                height,
                37,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL,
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

    private static RtSceneReadiness streamingSceneReadiness(boolean pendingDynamicBuild) {
        return new RtSceneReadiness(
                true,
                2,
                2,
                0,
                2,
                0,
                4,
                pendingDynamicBuild,
                4096L,
                8192L,
                10L,
                11L,
                true
        );
    }

    private static RendererFrameState foregroundFrameState(
            long sequence,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        return new RendererFrameState(
                sequence,
                true,
                2560,
                1440,
                cameraX,
                cameraY,
                cameraZ,
                15.0F,
                180.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                true,
                true
        );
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

    private static void takeoverTelemetryRequiresRtActiveBeforeVanillaLoadingRelease() {
        RtTakeoverTelemetry.Snapshot readyBeforeRelease = new RtTakeoverTelemetry.Snapshot(
                850L,
                120L,
                820L,
                810L,
                820L
        );
        require(readyBeforeRelease.loadingReleaseContractReason().isEmpty(),
                "a complete presented RT front must satisfy the vanilla loading-release contract");

        RtTakeoverTelemetry.Snapshot activeAfterRelease = new RtTakeoverTelemetry.Snapshot(
                850L,
                120L,
                820L,
                810L,
                851L
        );
        require("rtActiveAfterLoadingHidden".equals(activeAfterRelease.loadingReleaseContractReason()),
                "RT ACTIVE after vanilla loading release must fail the handoff contract");

        RtTakeoverTelemetry.Snapshot incompleteAfterRelease = new RtTakeoverTelemetry.Snapshot(
                850L,
                120L,
                851L,
                851L,
                851L
        );
        require("firstPresentAfterLoadingHidden".equals(incompleteAfterRelease.loadingReleaseContractReason()),
                "a first visible RT frame after loading release must fail before it can be presented");

        RtTakeoverTelemetry.Snapshot missingCompleteFrame = new RtTakeoverTelemetry.Snapshot(
                850L,
                120L,
                820L,
                -1L,
                820L
        );
        require("missingFirstCompleteRtFrame".equals(missingCompleteFrame.loadingReleaseContractReason()),
                "a present marker without a completed RT frame must never satisfy handoff");

        RtTakeoverTelemetry.Snapshot stablePerformance = new RtTakeoverTelemetry.Snapshot(
                850L, 120L, 820L, 810L, 820L, 860L, 10.1D, 8
        );
        require(stablePerformance.stableLowFpsContractReason().isEmpty(),
                "the post-active low-FPS sample must accept values strictly above ten FPS");

        RtTakeoverTelemetry.Snapshot slowPerformance = new RtTakeoverTelemetry.Snapshot(
                850L, 120L, 820L, 810L, 820L, 860L, 10.0D, 8
        );
        require("stableLowFpsAtOrBelow10".equals(slowPerformance.stableLowFpsContractReason()),
                "the post-active low-FPS sample must reject ten FPS and below");

        RtTakeoverTelemetry.Snapshot shortPerformanceWindow = new RtTakeoverTelemetry.Snapshot(
                850L, 120L, 820L, 810L, 820L, 860L, 60.0D, 7
        );
        require("stableLowFpsWindowTooShort".equals(shortPerformanceWindow.stableLowFpsContractReason()),
                "a transient FPS spike must not replace the eight-frame stable window");
    }

    private static void takeoverTelemetryExcludesTheCrossActiveFrameInterval() {
        RtTakeoverTelemetry telemetry = new RtTakeoverTelemetry();
        telemetry.beginWorld(0L);
        telemetry.observePresentedAndActive();

        // This interval began before the frame that first presented RT ACTIVE.
        telemetry.observeStableActiveFrame(2.7D, 370L);
        require(telemetry.snapshot().stableLowFpsWindowFrames() == 0,
                "the interval crossing RT ACTIVE must not be measured as an active RT frame");

        for (int sample = 0; sample < 8; sample++) {
            telemetry.observeStableActiveFrame(11.1D, 90L);
        }
        RtTakeoverTelemetry.Snapshot snapshot = telemetry.snapshot();
        require(snapshot.stableLowFpsWindowFrames() == 8,
                "the low-FPS gate must require eight complete post-active frame intervals");
        require(snapshot.discardedActiveBoundaryIntervals() == 1,
                "exactly the one cross-active interval must be discarded");
        require(snapshot.stableActiveFrameSamples().size() == 8,
                "the takeover report must retain every measured post-active interval");
        require(snapshot.stableLowFpsContractReason().isEmpty(),
                "pre-active loading work must not poison the post-active low-FPS contract");
    }

    private static void takeoverTelemetryRequiresCorrelatedOuterFrameSnapshots() {
        MinecraftRenderFrameTiming.FrameSummary minecraftFrame = new MinecraftRenderFrameTiming.FrameSummary(
                192L,
                16_000_000L,
                16_000_000L,
                null,
                true
        );
        RtTakeoverBridgeTelemetry.Snapshot uninitializedBridge = new RtTakeoverBridgeTelemetry.Snapshot(
                0L, 0L, 0L, 0L, 0L, 0L, 0L, 0, 0, 0, 0, 0, 0
        );
        RtTakeoverBridgeTelemetry.Snapshot correlatedBridge = new RtTakeoverBridgeTelemetry.Snapshot(
                192L, 0L, 0L, 0L, 0L, 0L, 0L, 0, 0, 0, 0, 0, 0
        );
        require(
                !RtTakeoverTelemetry.correlatedFrameTelemetryAvailable(minecraftFrame, uninitializedBridge),
                "an uninitialized bridge frame must not create a false takeover correlation"
        );
        require(
                RtTakeoverTelemetry.correlatedFrameTelemetryAvailable(minecraftFrame, correlatedBridge),
                "matching completed MC and bridge frame sequences must be measurable"
        );
        require(
                RtTakeoverTelemetry.correlatedFrameTelemetryAvailable(null, null),
                "state-machine-only tests must remain independent from renderer telemetry construction"
        );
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
