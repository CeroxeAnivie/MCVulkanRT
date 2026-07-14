package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VK10;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.FastInverseSqrt;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionEncodedSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.VanillaQuadLighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class RtCoreSelfTest {
    private static final int VK_SUCCESS = 0;
    private static final int VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU = 1;
    private static final int VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU = 2;
    private static final int VK_API_VERSION_1_2 = makeApiVersion(1, 2, 0);
    private static final int TEST_INTS_PER_SECTION_RECORD = 4;
    private static final int TEST_INTS_PER_FACE_RECORD = 12;
    private static final int NVIDIA_VENDOR_ID = 0x10DE;
    private static final int AMD_VENDOR_ID = 0x1002;
    private static final int INTEL_VENDOR_ID = 0x8086;

    private RtCoreSelfTest() {
    }

    public static void main(String[] args) {
        ignoresUpdatesBeforeCapabilityGate();
        acceptsUpdatesAfterCapabilityGate();
        acceptsRtMeshBackfillUpdatesAfterCapabilityGate();
        acceptsDynamicOnlyUpdatesAfterCapabilityGate();
        acceptsDynamicClearUpdatesAfterCapabilityGate();
        deduplicatesAuthoritativeRendererView();
        partitionsBaseAndFarFieldSectionAdmission();
        cachesAdmissionOnlyAcrossExplicitStableMembership();
        keepsAdmissionCachesIndependentAcrossAvailabilityConsumers();
        keepsResidentTlasStableAcrossPureViewRotation();
        keepsResidentTlasStableAcrossLegacyCapacityCliff();
        keepsCompletedPersistentBlasesStableDuringPartialWarmup();
        reportsFarFieldAdmissionPressureWithoutSilentDrops();
        preservesFarFieldCoverageWhenBaseBlasIsUnavailable();
        growsPersistentFarFieldCoverageForThirtyTwoChunkResidency();
        growsExactBaseCapacityToAuthoritativeViewHighWater();
        growsPersistentBlasCapacityForAuthoritativeVisibility();
        usesConfiguredBlasBatchForIncompleteForegroundCoverage();
        countsOnlyAuthoritativeViewCoverageAsUncovered();
        preservesAllResidentAdmissionForNativeDiagnostics();
        buildsBoundedFarFieldProxyFromAuthoritativeFaces();
        preservesFarFieldCutoutAndCoverageContracts();
        forwardsViewObservedBeforeBackendInitialization();
        rejectsInvalidDynamicRenderSceneInputs();
        disablesUnsupportedCapability();
        disablesWhenNativeBackendFails();
        closesRetainedNativeBackendResources();
        disablesWhenNativeBackendUpdateFailsAndClosesResources();
        pumpsReadyBackendOnEmptyFrames();
        throttlesBackendSummaryOnEmptyFramePumps();
        throttlesBackendSummaryOnChangedFramePumps();
        forwardsFrameStateToReadyBackendOnEmptyFrames();
        forwardsLatestFrameSnapshotFromReadyBackend();
        forwardsLatestSharedFrameSequenceFromReadyBackend();
        forwardsSharedFramePresentationAcknowledgement();
        forwardsRuntimeActivityFromReadyBackend();
        forwardsSceneReadinessFromReadyBackend();
        prefersNvidiaDiscreteRtDevice();
        rejectsIntegratedRtDeviceForProduction();
        queuesSectionBlasBuildsWithBackpressure();
        keepsOneSectionBlasBuildOwnerAcrossViewRevisions();
        treatsEquivalentRemeshAsSameSourceGeneration();
        preservesFirstCompletedBlasAcrossPureNeighborSuccessor();
        growsPendingSectionCapacityToResidentSourceHighWater();
        evictsOldPendingSectionBlasBuildsWhenQueueBudgetIsExceeded();
        adaptsSectionBlasBuildBudgetToFrameCost();
        boundsForegroundSectionBlasSubmissionLatency();
        keepsBackgroundRecordingsBehindInitialForegroundGeneration();
        requiresCompleteAuthoritativeFrontBeforeSteadyStatePacing();
        prioritizesInitialWorldFrontBeforeFullResolutionDispatch();
        keepsAsyncSectionBlasLatencyOutOfSubmissionBudget();
        keepsDefaultStreamingBudgetsAlignedWithRtWorldLoading();
        boundsFrameRecordingsAndGpuSubmissionsTogether();
        packsSectionMaterialRecordsForClosestHitLookup();
        keepsSplitAlphaCutoutMaterialRecordsAlignedWithGeometrySegments();
        keepsShaderFaceLookupLocalToSplitGeometrySegments();
        keepsEmissiveFluidsOutOfWaterTintFallback();
        keepsTranslucentLiquidClosestHitDataDriven();
        keepsShaderTextureSamplingInSpriteLocalHalfOpenDomain();
        keepsRenderReplacementOutsideVanillaLoadingReleasePath();
        keepsMaskedEmittersOutOfFullWhiteEmissivePath();
        bakesVanillaLightmapLutFromOriginalShaderFormula();
        keepsClosestHitShaderOnVanillaLightmapOnly();
        appliesCameraFluidMediumInRaygen();
        intersectsWeatherColumnsAsCameraFacingBillboards();
        boundsDynamicShaderLoopsByUploadedCounts();
        tracksMaterialSnapshotSignatureWithoutRetainingUploadedPayload();
        uploadsAnimatedTextureRevisionWithoutTerrainMaterialChurn();
        exposesStreamingSectionMaterialsWithoutPackedRecordRoundTrip();
        separatesMaterialUploadSignatureFromTlasInstanceLayout();
        keepsStableMaterialSlotsIncrementalAcrossSparseUpdates();
        keepsComposedMaterialSlotsIncrementalAcrossBaseAndFarFieldUpdates();
        keepsDynamicMaterialSnapshotsIncrementalAcrossTransformOnlyFrames();
        dirtiesSameSlotFirstMaskedFaceTextureReplacement();
        materializesSparseFaceRecordsAtTheirAllocatedOffsets();
        growsMaterialSlotsWithSlackForMcDynamicFaceChurn();
        meetsThousandFpsMcDynamicMaterialSlotChurnStressGate();
        meetsThousandFpsMaterialStreamingStressGate();
        meetsThousandFpsVanillaLightmapParityStressGate();
        meetsThousandFpsVanillaQuadLightingParityStressGate();
        meetsThousandFpsRtClosestHitVanillaLightingParityStressGate();
        rejectsMismatchedTlasMaterialSnapshots();
        packsDynamicSceneWithStableLayout();
        buildsConservativeParticleTileIndex();
        mergesDynamicSceneUploadRangesWithoutCrossingAbiGaps();
        dynamicSceneDirtyRangesInitializeThenSkipIdenticalRecords();
        splitsDynamicModelPrimitivesFromAnalyticFastPath();
        packsFrameUniformsWithStableLayout();
        packsFrameUniformsFromCapturedCameraBasis();
        derivesCameraRaysFromCapturedProjectionForPlayerMotion();
        simulatesPlayerCameraMotionWithRtRayLogic();
        fallsBackWhenModelViewTermsReachRayScaleMath();
        toleratesTransientNonFiniteProjectionTerms();
        fastInverseSqrtStaysAccurateForCameraNormalization();
        enablesReadbackWhenPresentationNeedsCpuFrames();
        followsRenderTargetForVisibleRtOutput();
        throttlesDiagnosticFrameDispatchAndReadback();
        boundsFrameResourceRingSizeForGpuToGpuOutput();
        keepsDescriptorGenerationProgressIndependentFromFrameBacklog();
        forcesImmutableMaterialBuffersWhileFramesAreInFlight();
        gatesStableFrameReadinessBeforeBuildingActiveSceneView();
        keepsBoundDisplayGenerationLiveUntilConvergenceCadence();
        gatesPreBuildReadinessToRemovalSafetyChecks();
        separatesActiveViewMaterialRefreshFromTopologyRebuild();
        auditsEveryPersistentTlasInputCacheMissCause();
        invalidatesSectionContentRevisionSnapshotOnEveryOwnershipChange();
        canonicalizesRendererViewSectionsWithoutRepeatedSorting();
        promotesReusableMaterialBufferPoolTowardCapacityHighWater();
        declaresEveryPersistentMaterialBufferCopyRole();
        appliesStableFrameBackpressureOnlyAtSubmissionCapacity();
        gatesPresentationReadbackWithoutDisablingDiagnostics();
        keepsSharedFrameAvailableDuringBackBufferDispatch();
        enforcesFrameSlotOwnershipTransitions();
        retainsExportedSharedSlotsUntilPresentationAcknowledgement();
        snapshotsDispatchSectionKeysBeforeAsyncCompletion();
        requiresExternalMemoryAndSemaphoreForSharedPresentation();
        tracksSharedFrameSyncHandleType();
        disablesPerFrameExternalSemaphoresByDefault();
        resolvesFrameOutputExtentForPresentation();
        summarizesRtFrameForegroundCoverage();
        defersSparseInitialWorldTlas();
        defersBackloggedStreamingWorldTlasWhenStreamingBuildsAreDisabled();
        coalescesBackloggedStreamingWorldTlasByDefault();
        doesNotCoalesceStableWorldTlasAcrossSectionMaterialRevision();
        predictsWorldTlasPresentationBlockBeforeSubmission();
        separatesStreamingTerrainFromInteractiveWorldTlasUrgency();
        separatesDynamicSsboUpdatesFromWorldTlasUrgency();
        keepsBoundDynamicGenerationDispatchingDuringNextGenerationBuild();
        preservesCurrentWorldTlasForAcceptedInteractiveTerrainUpdate();
        dispatchesForegroundFramesBeforeStreamingConvergenceWhenCoverageIsSafe();
        keepsBackgroundConvergenceRunningUntilWorldTlasIsCurrent();
        keepsWorldTlasConvergenceOutOfForegroundBudgetStarvation();
        doesNotResubmitUrgentWorldSceneWhileMaterialUploadIsPending();
        clearsInteractiveUrgencyAfterMaterialOnlyConvergence();
        submitsMaterialOnlyUploadForStableWorldTlasMaterialChanges();
        rejectsMaterialSnapshotBeforeAllocatingMismatchedTlasInputs();
        blocksStableFrameFastPathWhenTextureCatalogAdvances();
        defersStreamingWorldSceneMaterialUpload();
        bindsCompletedStreamingWorldTlasSnapshotsForDispatch();
        protectsBoundForegroundCoverageAcrossStreamingTlasUpdates();
        defersWorldTlasDescriptorMutationWhileFrameIsPending();
        preservesLiveWorldTlasAcrossTransientEmptyInput();
        protectsOnlyLiveWorldTlasSectionRevisions();
        keepsRetiredSectionBlasesBehindResourceRevisionBarrier();
        keepsInactiveFarFieldBlasesBehindSceneAndResourceBarriers();
        selectsExternalMemoryTypeFromCompatibleDeviceLocalHeap();
        computesShaderBindingTableLayoutWithBaseAlignment();
        closesResourcesInReverseOrder();
        closesAllResourcesWhenSomeCloseFails();
        rejectsRetainAfterClose();
        System.out.println("RtCoreSelfTest passed");
    }

    private static void preservesFirstCompletedBlasAcrossPureNeighborSuccessor() {
        int neighborSuccessor = SceneUpdateBatch.SOURCE_CHUNK_STREAMING
                | SceneUpdateBatch.SOURCE_NEIGHBOR_DEPENDENCY;
        require(
                RtSectionBlasCache.shouldInstallInvalidatedResultAsCurrent(
                        true,
                        true,
                        false,
                        neighborSuccessor
                ),
                "a pure neighbor successor must not discard the only completed BLAS generation"
        );
        require(
                !RtSectionBlasCache.shouldInstallInvalidatedResultAsCurrent(
                        true,
                        true,
                        false,
                        neighborSuccessor | SceneUpdateBatch.SOURCE_DIRECT_CONTENT
                ),
                "direct content must never publish an invalidated BLAS generation"
        );
        require(
                !RtSectionBlasCache.shouldInstallInvalidatedResultAsCurrent(
                        true,
                        true,
                        true,
                        neighborSuccessor
                ),
                "an existing active BLAS must remain current while its successor builds"
        );
    }

    private static void growsPersistentBlasCapacityForAuthoritativeVisibility() {
        require(
                RtSectionBlasCache.grownPersistentSectionCapacity(1024, 3148) == 3148,
                "32-distance authoritative visibility must grow beyond the legacy 1024-section cliff"
        );
        require(
                RtSectionBlasCache.grownPersistentSectionCapacity(4096, 512) == 4096,
                "persistent BLAS capacity must retain its observed high-water mark"
        );
        boolean rejectedNegativeVisibility = false;
        try {
            RtSectionBlasCache.grownPersistentSectionCapacity(1024, -1);
        } catch (IllegalArgumentException expected) {
            rejectedNegativeVisibility = true;
        }
        require(rejectedNegativeVisibility, "invalid authoritative visibility counts must be rejected");
    }

    private static void usesConfiguredBlasBatchForIncompleteForegroundCoverage() {
        RtSectionBlasCache.AdaptiveBuildBudget.Limits adaptive =
                new RtSectionBlasCache.AdaptiveBuildBudget.Limits(20, 480_000L);
        require(
                RtSectionBlasCache.foregroundBootstrapLimits(adaptive, 128, 3_072_000L, true)
                        .equals(new RtSectionBlasCache.AdaptiveBuildBudget.Limits(128, 3_072_000L)),
                "initial authoritative coverage must build at the configured batch limit instead of shrinking on recorder latency"
        );
        require(
                RtSectionBlasCache.foregroundBootstrapLimits(adaptive, 128, 3_072_000L, false).equals(adaptive),
                "steady-state BLAS work must return to the adaptive frame budget"
        );
    }

    private static void ignoresUpdatesBeforeCapabilityGate() {
        GuardedRtCore rtCore = new GuardedRtCore();
        rtCore.acceptFrameUpdate(buildFrameUpdate(new SectionKey(1, 2, 3), 77));

        require(rtCore.state() == RtCore.State.WAITING_FOR_CAPABILITY, "rt core should wait for capability");
        require(rtCore.summary().acceptedFrameUpdates() == 0L, "rt core must ignore updates before capability");
    }

    private static void acceptsUpdatesAfterCapabilityGate() {
        GuardedRtCore rtCore = new GuardedRtCore();
        rtCore.acceptCapability(capability(true));
        RendererFrameUpdate update = buildFrameUpdate(new SectionKey(4, 5, 6), 88);
        rtCore.acceptFrameUpdate(update);

        RtCore.Summary summary = rtCore.summary();
        require(rtCore.state() == RtCore.State.READY_FOR_SCENE_UPDATES, "rt core should accept capable hardware");
        require(summary.acceptedCapabilities() == 1L, "capability count mismatch");
        require(summary.acceptedFrameUpdates() == 1L, "frame update count mismatch");
        require(summary.observedMeshSections() == update.meshResult().builtInBatch(), "mesh section count mismatch");
        require(summary.lastMeshBatchBytes() == update.meshResult().estimatedBytesInBatch(), "mesh byte count mismatch");
    }

    private static void acceptsRtMeshBackfillUpdatesAfterCapabilityGate() {
        SectionKey key = new SectionKey(4, 6, 7);
        SectionTriangleMesh mesh = singleFaceMesh(key, 321);
        SectionMeshCache cache = new SectionMeshCache();
        cache.applyPrepared(Map.of(key, mesh), Set.of(), false);
        RendererFrameUpdate backfillUpdate = RendererFrameUpdate.rtMeshBackfill(
                cache.snapshotRenderableBackfill(Set.of(), 16, 1024L * 1024L),
                frameState(92L),
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 1, 1, 0L)
        );

        require(backfillUpdate.hasChanges(), "RT mesh backfill must be a changed frame update");
        require(backfillUpdate.batch().dirtySections().contains(key), "RT mesh backfill should mark section dirty");
        require(backfillUpdate.batch().dirtyChunks().contains(key.chunkKey()), "RT mesh backfill should mark chunk dirty");
        require(backfillUpdate.batch().sectionSnapshots().isEmpty(),
                "RT mesh backfill must not pretend to carry fresh MC snapshots");
        require(backfillUpdate.materialResult().encodedSections().isEmpty(),
                "RT mesh backfill should not mutate material cache state");
        require(backfillUpdate.geometryResult().geometrySections().isEmpty(),
                "RT mesh backfill should not mutate geometry cache state");
        require(backfillUpdate.meshResult().builtMeshes().get(key).equals(mesh),
                "RT mesh backfill must expose the retained CPU mesh as RT payload");
        require(backfillUpdate.meshResult().estimatedBytesInBatch() == mesh.estimatedBytes(),
                "RT mesh backfill byte estimate mismatch");

        GuardedRtCore rtCore = new GuardedRtCore();
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(backfillUpdate);

        RtCore.Summary summary = rtCore.summary();
        require(summary.acceptedFrameUpdates() == 1L, "RTCore should count mesh backfill as a real frame update");
        require(summary.observedMeshSections() == 1L, "RTCore should observe one backfilled mesh section");
        require(summary.lastMeshBatchBytes() == mesh.estimatedBytes(), "RTCore should record backfilled mesh bytes");
    }

    private static void acceptsDynamicOnlyUpdatesAfterCapabilityGate() {
        DynamicRenderScene scene = representativeDynamicScene(41L);
        RendererFrameState frameState = frameState(410L);
        RendererUpdateLoop.BacklogSnapshot backlog = RendererUpdateLoop.BacklogSnapshot.empty();
        RendererFrameUpdate update = RendererFrameUpdate.dynamicOnly(emptyBatch(), frameState, backlog, scene);
        int[] backendUpdates = {0};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate forwarded) {
                require(forwarded.hasChanges(), "dynamic-only update must be visible to the backend");
                require(!forwarded.hasTerrainChanges(), "dynamic-only update must not claim terrain changes");
                require(forwarded.hasDynamicContent(), "dynamic-only update should carry dynamic content");
                require(forwarded.meshResult() == null, "dynamic-only update must not require terrain mesh results");
                require(forwarded.dynamicScene().equals(scene), "dynamic scene should be forwarded unchanged");
                backendUpdates[0]++;
            }

            @Override
            public String summary() {
                return "nativeBackend=dynamicProbe";
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(update);

        RtCore.Summary summary = rtCore.summary();
        require(backendUpdates[0] == 1, "ready backend should receive one dynamic-only update");
        require(summary.acceptedFrameUpdates() == 1L, "dynamic-only update should count as an accepted frame update");
        require(summary.observedMeshSections() == 0L, "dynamic-only update must not inflate mesh section telemetry");
        require(summary.observedRemovedSections() == 0L, "dynamic-only update must not inflate removed section telemetry");
        require(summary.observedDynamicFrames() == 1L, "dynamic frame count mismatch");
        require(summary.observedDynamicElements() == scene.totalElements(), "dynamic element count mismatch");
        require(summary.asLogFragment().contains("rtDynamicElements=" + scene.totalElements()),
                "summary should expose dynamic element telemetry");
    }

    private static void acceptsDynamicClearUpdatesAfterCapabilityGate() {
        DynamicRenderScene scene = new DynamicRenderScene(
                42L,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
        RendererFrameUpdate update = RendererFrameUpdate.dynamicOnly(
                emptyBatch(),
                frameState(411L),
                RendererUpdateLoop.BacklogSnapshot.empty(),
                scene
        );
        int[] backendUpdates = {0};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate forwarded) {
                require(forwarded.hasChanges(), "dynamic clear must still be a backend-visible update");
                require(forwarded.hasDynamicSceneUpdate(), "dynamic clear should carry a scene revision");
                require(!forwarded.hasDynamicContent(), "dynamic clear should not claim renderable dynamic elements");
                require(forwarded.dynamicScene().equals(scene), "dynamic clear scene should be forwarded unchanged");
                backendUpdates[0]++;
            }

            @Override
            public String summary() {
                return "nativeBackend=dynamicClearProbe";
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(update);

        RtCore.Summary summary = rtCore.summary();
        require(backendUpdates[0] == 1, "ready backend should receive one dynamic clear update");
        require(summary.observedDynamicFrames() == 1L, "dynamic clear frame count mismatch");
        require(summary.observedDynamicElements() == 0L, "dynamic clear should not add element telemetry");
    }

    private static void rejectsInvalidDynamicRenderSceneInputs() {
        RuntimeException emptyDynamicUpdate = expectFailure(() -> RendererFrameUpdate.dynamicOnly(
                emptyBatch(),
                frameState(411L),
                RendererUpdateLoop.BacklogSnapshot.empty(),
                DynamicRenderScene.empty()
        ));
        require(emptyDynamicUpdate instanceof IllegalArgumentException,
                "dynamic-only update should reject empty dynamic scenes");

        RuntimeException terrainBatch = expectFailure(() -> RendererFrameUpdate.dynamicOnly(
                buildFrameUpdate(new SectionKey(21, 22, 23), 404).batch(),
                frameState(412L),
                RendererUpdateLoop.BacklogSnapshot.empty(),
                representativeDynamicScene(42L)
        ));
        require(terrainBatch instanceof IllegalArgumentException,
                "dynamic-only update should reject terrain changes");

        RuntimeException zeroRevision = expectFailure(() -> new DynamicRenderScene(
                0L,
                List.of(new DynamicRenderScene.DynamicPrimitive(
                        1L,
                        DynamicRenderScene.PrimitiveKind.ENTITY,
                        DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                        1.0D,
                        2.0D,
                        3.0D,
                        0.0F,
                        0.0F,
                        0.0F,
                        0.5F,
                        7,
                        8,
                        0x00F000F0,
                        true,
                        "zombie"
                )),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        ));
        require(zeroRevision instanceof IllegalArgumentException,
                "non-empty dynamic scene should require a positive revision");

        RuntimeException nonFinitePosition = expectFailure(() -> new DynamicRenderScene.BillboardParticle(
                2L,
                DynamicRenderScene.ParticleKind.CUTOUT_BILLBOARD,
                Double.NaN,
                2.0D,
                3.0D,
                0.25F,
                0xFFFFFFFF,
                9,
                0x00F000F0,
                0.5F
        ));
        require(nonFinitePosition instanceof IllegalArgumentException,
                "dynamic particle position should reject non-finite coordinates");

        RuntimeException zeroBeamRadius = expectFailure(() -> new DynamicRenderScene.Beam(
                3L,
                DynamicRenderScene.BeamKind.BEACON,
                0.0D,
                0.0D,
                0.0D,
                0.0D,
                32.0D,
                0.0D,
                0.0F,
                0x80FFFFFF,
                10,
                true
        ));
        require(zeroBeamRadius instanceof IllegalArgumentException,
                "dynamic beam radius should reject zero values");

        RuntimeException badSunDirection = expectFailure(() -> new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.SUN,
                0.5F,
                0.5F,
                0.5F,
                0.03F,
                0xFFFFFFFF,
                11,
                1.0F
        ));
        require(badSunDirection instanceof IllegalArgumentException,
                "celestial direction should be normalized");
    }

    private static void disablesUnsupportedCapability() {
        GuardedRtCore rtCore = new GuardedRtCore();
        rtCore.acceptCapability(capability(false));
        rtCore.acceptFrameUpdate(buildFrameUpdate(new SectionKey(7, 8, 9), 99));

        require(rtCore.state() == RtCore.State.DISABLED_UNSUPPORTED, "unsupported capability should disable rt core");
        require(rtCore.summary().acceptedFrameUpdates() == 0L, "disabled rt core must ignore frame updates");
    }

    private static void deduplicatesAuthoritativeRendererView() {
        SectionKey first = new SectionKey(1, 2, 3);
        SectionKey second = new SectionKey(4, 5, 6);
        RendererViewState view = RendererViewState.minecraft(7L, List.of(second, first, second));

        require(view.authoritative(), "Minecraft view must be authoritative");
        require(view.visibleSectionKeys().equals(List.of(first, second)),
                "Minecraft view must deduplicate and canonicalize section order");
    }

    private static void partitionsBaseAndFarFieldSectionAdmission() {
        List<SectionKey> visibleSections = new java.util.ArrayList<>();
        for (int sectionX = -40; sectionX <= 40; sectionX += 4) {
            visibleSections.add(new SectionKey(sectionX, 4, 0));
        }
        RtSectionInstanceAdmission planner = new RtSectionInstanceAdmission(2, 64, 2);
        RtSectionInstanceAdmission.Admission admission = planner.plan(
                new RendererViewState(1L, true, true, 0, 4, 0, visibleSections),
                visibleSections
        );

        require(admission.baseSections().size() == 2,
                "Base admission must enforce its full-detail section capacity");
        require(admission.uncoveredSections() == 0,
                "sufficient FarField capacity must cover every visible resident section");
        require(admission.coveredSections() == visibleSections.size(),
                "Base and FarField coverage must equal the authoritative visible resident set");
        Set<Integer> farFieldSpans = new HashSet<>();
        Set<SectionKey> covered = new HashSet<>(admission.baseSections());
        for (RtSectionInstanceAdmission.FarFieldCell cell : admission.farFieldCells()) {
            farFieldSpans.add(cell.key().spanSections());
            for (SectionKey sourceSection : cell.sourceSections()) {
                require(covered.add(sourceSection),
                        "a section must never be admitted to both Base and FarField");
            }
        }
        require(farFieldSpans.contains(2), "near FarField sections must use fine proxy cells");
        require(farFieldSpans.contains(4), "mid-distance FarField sections must use medium proxy cells");
        require(farFieldSpans.contains(8), "distant FarField sections must use coarse proxy cells");
    }

    private static void cachesAdmissionOnlyAcrossExplicitStableMembership() {
        List<SectionKey> resident = List.of(
                new SectionKey(-1, 4, 0),
                new SectionKey(0, 4, 0),
                new SectionKey(1, 4, 0)
        );
        RtSectionInstanceAdmission planner = new RtSectionInstanceAdmission(4, 8, 1, true, true);
        RtSectionInstanceAdmission.Admission first = planner.plan(
                new RendererViewState(1L, true, true, 0, 4, 0, resident),
                resident,
                resident,
                11L,
                17L
        );
        RtSectionInstanceAdmission.Admission stableRotation = planner.plan(
                new RendererViewState(2L, true, true, 1, 4, 0, resident),
                resident,
                resident,
                11L,
                17L
        );
        require(first == stableRotation,
                "complete persistent Base membership must reuse its immutable admission across camera movement");
        require(planner.cachedPlanHits() == 1L && planner.cachedPlanMisses() == 1L,
                "stable explicit ownership revisions must produce exactly one admission cache hit");

        List<SectionKey> expandedResident = List.of(
                resident.get(0), resident.get(1), resident.get(2), new SectionKey(2, 4, 0)
        );
        RtSectionInstanceAdmission.Admission sourceChanged = planner.plan(
                new RendererViewState(3L, true, true, 1, 4, 0, expandedResident),
                expandedResident,
                expandedResident,
                12L,
                18L
        );
        require(sourceChanged != first && sourceChanged.baseSections().size() == expandedResident.size(),
                "a resident membership revision must invalidate the cached slot plan");

        Set<SectionKey> partialBase = Set.of(expandedResident.getFirst());
        RtSectionInstanceAdmission.Admission warmupWest = planner.plan(
                new RendererViewState(4L, true, true, -8, 4, 0, expandedResident),
                expandedResident,
                partialBase,
                12L,
                19L
        );
        RtSectionInstanceAdmission.Admission warmupEast = planner.plan(
                new RendererViewState(5L, true, true, 8, 4, 0, expandedResident),
                expandedResident,
                partialBase,
                12L,
                19L
        );
        require(warmupWest != warmupEast,
                "incomplete exact BLAS warm-up must remain camera-sensitive because FarField cells are distance-ranked");
        require(planner.cachedPlanMisses() == 4L,
                "source, base-availability, and camera-sensitive changes must never reuse a stale admission");

        List<SectionKey> yawOnlyRasterList = List.of(
                expandedResident.get(3), expandedResident.get(2), expandedResident.get(1)
        );
        RtSectionInstanceAdmission.Admission yawOnly = planner.plan(
                new RendererViewState(6L, true, true, 8, 4, 0, yawOnlyRasterList),
                expandedResident,
                partialBase,
                12L,
                19L
        );
        require(yawOnly == warmupEast,
                "persistent coverage must not rebuild a FarField plan for a yaw-only raster list change");
        require(planner.cachedPlanHits() == 2L && planner.cachedPlanMisses() == 4L,
                "the yaw-only admission must be a cached plan hit");
        require(planner.cachedMembershipSnapshotHits() == 3L
                        && planner.cachedMembershipSnapshotMisses() == 3L,
                "stable source and BLAS revisions must reuse the immutable membership snapshots");
    }

    private static void keepsAdmissionCachesIndependentAcrossAvailabilityConsumers() {
        List<SectionKey> resident = List.of(
                new SectionKey(-1, 4, 0),
                new SectionKey(0, 4, 0),
                new SectionKey(1, 4, 0)
        );
        RendererViewState view = new RendererViewState(1L, true, true, 0, 4, 0, resident);
        RtSectionInstanceAdmission warmupPlanner = new RtSectionInstanceAdmission(4, 8, 1, true, true);
        RtSectionInstanceAdmission activePlanner = new RtSectionInstanceAdmission(4, 8, 1, true, true);

        RtSectionInstanceAdmission.Admission warmupFirst = warmupPlanner.plan(
                view, resident, resident, 11L, 11L
        );
        RtSectionInstanceAdmission.Admission activeFirst = activePlanner.plan(
                view, resident, resident.subList(0, 2), 11L, 17L
        );
        RtSectionInstanceAdmission.Admission warmupStable = warmupPlanner.plan(
                new RendererViewState(2L, true, true, 1, 4, 0, resident), resident, resident, 11L, 11L
        );
        RtSectionInstanceAdmission.Admission activeStable = activePlanner.plan(
                new RendererViewState(2L, true, true, 0, 4, 0, resident), resident, resident.subList(0, 2), 11L, 17L
        );

        require(warmupFirst == warmupStable,
                "source-availability warm-up plan must retain its immutable snapshot across stable ownership");
        require(activeFirst == activeStable,
                "completed-BLAS active plan must retain its immutable snapshot across stable ownership");
        require(warmupPlanner.cachedPlanHits() == 1L && warmupPlanner.cachedPlanMisses() == 1L,
                "warm-up availability must not be invalidated by active-TLAS availability");
        require(activePlanner.cachedPlanHits() == 1L && activePlanner.cachedPlanMisses() == 1L,
                "active-TLAS availability must not be invalidated by warm-up source availability");
    }

    private static void keepsResidentTlasStableAcrossPureViewRotation() {
        SectionKey left = new SectionKey(-1, 4, 0);
        SectionKey center = new SectionKey(0, 4, 0);
        SectionKey right = new SectionKey(1, 4, 0);
        Set<SectionKey> resident = Set.of(left, center, right);
        RtSectionInstanceAdmission planner = new RtSectionInstanceAdmission(4, 4, 1);

        RtSectionInstanceAdmission.Admission facingLeft = planner.plan(
                new RendererViewState(1L, true, true, 0, 4, 0, List.of(center, left)),
                resident
        );
        RtSectionInstanceAdmission.Admission facingRight = planner.plan(
                new RendererViewState(2L, true, true, 0, 4, 0, List.of(center, right)),
                resident
        );

        require(
                facingLeft.baseSections().equals(facingRight.baseSections()),
                "pure view rotation must not change a fully resident TLAS admission"
        );
        require(
                facingRight.baseSections().equals(List.of(left, center, right)),
                "resident TLAS admission must use canonical section order"
        );
        require(facingRight.uncoveredSections() == 0,
                "resident sections within the Base budget must remain fully covered");
    }

    private static void keepsResidentTlasStableAcrossLegacyCapacityCliff() {
        List<SectionKey> resident = new java.util.ArrayList<>();
        for (int index = 0; index < 262; index++) {
            resident.add(new SectionKey(index % 19, -4 + index / 19, index % 17));
        }
        List<SectionKey> facingNorth = resident.subList(0, 8);
        List<SectionKey> facingSouth = resident.subList(resident.size() - 8, resident.size());
        RtSectionInstanceAdmission planner = new RtSectionInstanceAdmission(
                SceneDatabase.DEFAULT_MAX_RESIDENT_SECTION_SNAPSHOTS,
                256,
                32
        );

        RtSectionInstanceAdmission.Admission north = planner.plan(
                new RendererViewState(1L, true, true, 0, 8, 0, facingNorth),
                resident
        );
        RtSectionInstanceAdmission.Admission south = planner.plan(
                new RendererViewState(2L, true, true, 0, 8, 0, facingSouth),
                resident
        );

        require(north.baseSections().size() == resident.size(),
                "resident source capacity must remain fully representable above the legacy 256-instance cliff");
        require(north.baseSections().equals(south.baseSections()),
                "pure rotation must not exchange TLAS membership when the renderer-owned resident scene fits its budget");
        require(south.uncoveredSections() == 0,
                "capacity-aligned persistent admission must not create visible geometry holes");
    }

    private static void keepsCompletedPersistentBlasesStableDuringPartialWarmup() {
        List<SectionKey> resident = List.of(
                new SectionKey(-2, 4, 0),
                new SectionKey(-1, 4, 0),
                new SectionKey(0, 4, 0),
                new SectionKey(1, 4, 0),
                new SectionKey(2, 4, 0),
                new SectionKey(3, 4, 0)
        );
        Set<SectionKey> completedExactBlases = Set.of(
                resident.get(1),
                resident.get(2),
                resident.get(4)
        );
        RtSectionInstanceAdmission planner = new RtSectionInstanceAdmission(8, 2, 1, true, true);

        RtSectionInstanceAdmission.Admission facingWest = planner.plan(
                new RendererViewState(1L, true, true, 0, 4, 0, resident.subList(0, 3)),
                resident,
                completedExactBlases
        );
        RtSectionInstanceAdmission.Admission facingEast = planner.plan(
                new RendererViewState(2L, true, true, 0, 4, 0, resident.subList(3, 6)),
                resident,
                completedExactBlases
        );

        List<SectionKey> expectedBase = completedExactBlases.stream()
                .sorted(java.util.Comparator.comparingInt(SectionKey::x)
                        .thenComparingInt(SectionKey::y)
                        .thenComparingInt(SectionKey::z))
                .toList();
        require(facingWest.baseSections().equals(expectedBase),
                "every completed exact BLAS must enter the capacity-aligned persistent Base set");
        require(facingEast.baseSections().equals(expectedBase),
                "pure rotation must not demote completed exact BLAS resources to FarField proxies");
        require(facingWest.uncoveredSections() == 0 && facingEast.uncoveredSections() == 0,
                "temporary FarField coverage must preserve not-yet-built resident sections during warmup");
    }

    private static void reportsFarFieldAdmissionPressureWithoutSilentDrops() {
        List<SectionKey> visibleSections = List.of(
                new SectionKey(0, 4, 0),
                new SectionKey(4, 4, 0),
                new SectionKey(8, 4, 0),
                new SectionKey(12, 4, 0)
        );
        RtSectionInstanceAdmission.Admission admission = new RtSectionInstanceAdmission(1, 1, 0).plan(
                new RendererViewState(2L, true, true, 0, 4, 0, visibleSections),
                visibleSections
        );

        require(admission.coveredSections() == 2,
                "one Base section plus one FarField cell should cover two isolated sections");
        require(admission.uncoveredSections() == 2,
                "FarField pressure must be explicit instead of silently truncating visible sections");
    }

    private static void preservesFarFieldCoverageWhenBaseBlasIsUnavailable() {
        List<SectionKey> residentSections = List.of(
                new SectionKey(0, 4, 0),
                new SectionKey(1, 4, 0),
                new SectionKey(2, 4, 0),
                new SectionKey(3, 4, 0)
        );
        Set<SectionKey> availableBaseSections = Set.of(residentSections.getFirst());
        RtSectionInstanceAdmission.Admission admission = new RtSectionInstanceAdmission(4, 4, 0).plan(
                new RendererViewState(3L, true, true, 0, 4, 0, residentSections),
                residentSections,
                availableBaseSections
        );

        require(admission.baseSections().equals(List.of(residentSections.getFirst())),
                "Base admission must only reference completed section BLAS resources");
        require(admission.uncoveredSections() == 0,
                "resident source sections without Base BLAS must remain covered by FarField cells");
        require(admission.coveredSections() == residentSections.size(),
                "Base and FarField must cover the complete authoritative source set");
    }

    private static void growsPersistentFarFieldCoverageForThirtyTwoChunkResidency() {
        List<SectionKey> residentSections = new java.util.ArrayList<>();
        for (int sectionZ = -32; sectionZ <= 32; sectionZ++) {
            for (int sectionX = -32; sectionX <= 32; sectionX++) {
                residentSections.add(new SectionKey(sectionX, 4, sectionZ));
            }
        }
        Set<SectionKey> baseAvailable = new HashSet<>(residentSections);
        RtSectionInstanceAdmission planner = new RtSectionInstanceAdmission(
                32,
                8,
                4,
                true,
                true
        );
        RendererViewState northView = new RendererViewState(
                10L,
                true,
                true,
                0,
                4,
                0,
                residentSections.subList(0, 128)
        );
        RendererViewState southView = new RendererViewState(
                11L,
                true,
                true,
                0,
                4,
                0,
                residentSections.subList(residentSections.size() - 128, residentSections.size())
        );

        RtSectionInstanceAdmission.Admission north = planner.plan(northView, residentSections, baseAvailable);
        RtSectionInstanceAdmission.Admission south = planner.plan(southView, residentSections, baseAvailable);

        require(north.uncoveredSections() == 0 && south.uncoveredSections() == 0,
                "dynamic FarField high-water must cover every resident column in a 32 chunk window");
        require(north.coveredSections() == residentSections.size(),
                "persistent admission must cover the complete 32 chunk resident set");
        require(north.baseSections().size() == 32,
                "persistent Base admission must fill exact-BLAS capacity from the resident GPU scene");
        require(north.baseSections().equals(south.baseSections()),
                "pure camera rotation must not evict completed exact BLAS resources from persistent Base");
        require(north.farFieldCells().stream().map(RtSectionInstanceAdmission.FarFieldCell::key).collect(java.util.stream.Collectors.toSet())
                        .equals(south.farFieldCells().stream().map(RtSectionInstanceAdmission.FarFieldCell::key).collect(java.util.stream.Collectors.toSet())),
                "pure camera rotation must not exchange persistent FarField topology");
    }

    private static void growsExactBaseCapacityToAuthoritativeViewHighWater() {
        List<SectionKey> authoritativeView = new java.util.ArrayList<>();
        for (int index = 0; index < 1712; index++) {
            authoritativeView.add(new SectionKey(index % 64, index / 64, index % 37));
        }
        RtSectionInstanceAdmission planner = new RtSectionInstanceAdmission(
                1024,
                256,
                32,
                true,
                true,
                true
        );
        RendererViewState largeView = new RendererViewState(
                20L,
                true,
                true,
                0,
                4,
                0,
                authoritativeView
        );
        RtSectionInstanceAdmission.Admission largeAdmission = planner.plan(
                largeView,
                authoritativeView,
                Set.copyOf(authoritativeView)
        );
        require(largeAdmission.baseSections().size() == authoritativeView.size(),
                "production exact Base capacity must grow to the authoritative foreground high-water");
        require(largeAdmission.farFieldCells().isEmpty() && largeAdmission.uncoveredSections() == 0,
                "completed authoritative exact BLASes must not be replaced by lower-detail proxies");

        List<SectionKey> smallerView = authoritativeView.subList(0, 128);
        RtSectionInstanceAdmission.Admission retainedHighWater = planner.plan(
                new RendererViewState(21L, true, true, 0, 4, 0, smallerView),
                authoritativeView,
                Set.copyOf(authoritativeView)
        );
        require(retainedHighWater.baseSections().size() == authoritativeView.size(),
                "exact Base high-water must not shrink and churn persistent TLAS slots");
        require(!planner.viewAffectsAdmission(largeView, authoritativeView),
                "when every resident source has an exact Base slot, view publication must not rebuild admission");
        require(!planner.viewAffectsAdmission(
                        new RendererViewState(22L, true, true, 31, 4, -31, smallerView),
                        authoritativeView
                ),
                "camera movement must remain a ray-uniform change while persistent Base covers residency");
    }

    private static void countsOnlyAuthoritativeViewCoverageAsUncovered() {
        Set<SectionKey> residentSections = new HashSet<>();
        for (int sectionX = 0; sectionX < 62; sectionX++) {
            residentSections.add(new SectionKey(sectionX, 4, 0));
        }
        List<SectionKey> visibleSections = List.of(
                new SectionKey(0, 4, 0),
                new SectionKey(1, 4, 0),
                new SectionKey(2, 4, 0),
                new SectionKey(3, 4, 0),
                new SectionKey(4, 4, 0),
                new SectionKey(5, 4, 0)
        );
        RendererViewState viewState = new RendererViewState(
                12L,
                true,
                true,
                0,
                4,
                0,
                visibleSections
        );
        int uncovered = RtSectionBlasCache.uncoveredAuthoritativeViewSections(
                viewState,
                Set.copyOf(visibleSections.subList(0, 5)),
                visibleSections.subList(0, 4)
        );
        require(uncovered == 2,
                "every missing authoritative foreground section must remain a coverage gap even before native source arrival");
    }

    private static void preservesAllResidentAdmissionForNativeDiagnostics() {
        Set<SectionKey> residentSections = Set.of(
                new SectionKey(0, 0, 0),
                new SectionKey(1, 0, 0),
                new SectionKey(2, 0, 0)
        );
        RtSectionInstanceAdmission.Admission admission = new RtSectionInstanceAdmission(1, 1, 0).plan(
                RendererViewState.allResident(),
                residentSections
        );

        require(admission.baseSections().size() == residentSections.size(),
                "non-authoritative native tests must retain their complete resident scene");
        require(admission.farFieldCells().isEmpty(),
                "non-authoritative native tests must not synthesize Minecraft FarField cells");
        require(admission.uncoveredSections() == 0,
                "all-resident diagnostic admission must not lose sections");
    }

    private static void buildsBoundedFarFieldProxyFromAuthoritativeFaces() {
        SectionKey sourceKey = new SectionKey(0, 0, 0);
        SectionTriangleMesh sourceMesh = twoUpwardFaceMesh(sourceKey, 1, 5);
        RtSectionInstanceAdmission.FarFieldCell cell = new RtSectionInstanceAdmission.FarFieldCell(
                new RtSectionInstanceAdmission.FarFieldCellKey(0, 0, 2),
                List.of(sourceKey),
                0L
        );
        RtFarFieldProxyMeshBuilder.ProxyMesh proxy = new RtFarFieldProxyMeshBuilder().build(
                cell,
                Map.of(sourceKey, sourceMesh)
        );

        require(proxy.faceCount() == 1,
                "faces in one directional-depth bucket must collapse to one bounded proxy face");
        require(proxy.triangleCount() == 2,
                "one proxy quad must produce exactly two triangles");
        require(proxy.sourceFaces().get(0).faceIndex() == 1,
                "positive-Y proxy bucket must retain the highest authoritative source face");
        float[] positions = proxy.vertexPositions();
        float minimumX = Float.POSITIVE_INFINITY;
        float maximumX = Float.NEGATIVE_INFINITY;
        float minimumZ = Float.POSITIVE_INFINITY;
        float maximumZ = Float.NEGATIVE_INFINITY;
        for (int offset = 0; offset < positions.length; offset += 3) {
            minimumX = Math.min(minimumX, positions[offset]);
            maximumX = Math.max(maximumX, positions[offset]);
            require(Math.abs(positions[offset + 1] - 5.0F) < 0.001F,
                    "proxy plane must preserve the selected source-face height");
            minimumZ = Math.min(minimumZ, positions[offset + 2]);
            maximumZ = Math.max(maximumZ, positions[offset + 2]);
        }
        require(Math.abs((maximumX - minimumX) - 4.0F) < 0.001F,
                "near FarField proxy must expand to one horizontal depth bucket");
        require(Math.abs((maximumZ - minimumZ) - 4.0F) < 0.001F,
                "near FarField proxy must expand to one horizontal depth bucket");
        require(
                expectFailure(() -> new RtFarFieldProxyMeshBuilder().build(cell, Map.of()))
                        instanceof IllegalStateException,
                "proxy generation must fail closed when an admitted source mesh is missing"
        );
    }

    private static void preservesFarFieldCutoutAndCoverageContracts() {
        SectionKey sourceKey = new SectionKey(0, 0, 0);
        SectionTriangleMesh baseMesh = twoUpwardFaceMesh(sourceKey, 1, 5);
        SectionTriangleMesh sourceMesh = copyMeshWithDirectionsAndCutout(
                baseMesh,
                new byte[]{
                        (byte) FaceDirection.POSITIVE_Y.ordinal(),
                        (byte) FaceDirection.POSITIVE_X.ordinal()
                },
                new byte[]{0, 1}
        );
        RtSectionInstanceAdmission.FarFieldCell cell = new RtSectionInstanceAdmission.FarFieldCell(
                new RtSectionInstanceAdmission.FarFieldCellKey(0, 0, 2),
                List.of(sourceKey),
                0L
        );
        RtFarFieldProxyMeshBuilder.ProxyMesh proxy = new RtFarFieldProxyMeshBuilder().build(
                cell,
                Map.of(sourceKey, sourceMesh)
        );

        require(proxy.faceCount() == 2, "different directional proxy buckets must remain independent");
        require(proxy.secondGeometryFaceOffset() == 1,
                "mixed FarField proxy geometry must place cutout faces after the opaque prefix");
        require(proxy.geometryParts().size() == 2
                        && proxy.geometryParts().get(0).opaque()
                        && !proxy.geometryParts().get(1).opaque(),
                "FarField BLAS geometry parts must preserve opaque and any-hit ownership");
        RtSceneMaterialTable.SectionMaterial material =
                RtSceneMaterialTable.SectionMaterial.fromFarFieldProxy(proxy, Map.of(sourceKey, sourceMesh));
        require(material.secondGeometryFaceOffset() == proxy.secondGeometryFaceOffset(),
                "FarField material geometry offset must match the proxy BLAS partition");
        int[] faceRecords = material.faceRecords();
        require(faceRecords[0] == 1 && faceRecords[TEST_INTS_PER_FACE_RECORD] == 2,
                "FarField material records must copy their authoritative source faces in proxy order");

        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(
                List.of(material),
                1L,
                1
        );
        List<SectionKey> coveredSections = List.of(
                new SectionKey(0, 0, 0),
                new SectionKey(1, 0, 0),
                new SectionKey(0, 1, 0)
        );
        RtSectionBlasCache.TlasBuildInput input = new RtSectionBlasCache.TlasBuildInput(
                1L,
                1L,
                coveredSections,
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                snapshot,
                0,
                0L,
                proxy.triangleCount(),
                0,
                1,
                0
        );
        require(input.sectionKeys().size() == 3 && input.instances().size() == 1,
                "one FarField proxy instance must be allowed to cover multiple source sections");
    }

    private static void forwardsViewObservedBeforeBackendInitialization() {
        RendererViewState[] acceptedView = new RendererViewState[1];
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptViewState(RendererViewState viewState) {
                acceptedView[0] = viewState;
            }

            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public String summary() {
                return "nativeBackend=view-forwarding-test";
            }
        });
        RendererViewState expected = RendererViewState.minecraft(9L, List.of(new SectionKey(8, 9, 10)));

        rtCore.acceptViewState(expected);
        rtCore.acceptCapability(capability(true));

        require(expected.equals(acceptedView[0]),
                "backend initialization must receive the latest renderer view observed before capability setup");
        rtCore.close();
    }

    private static void disablesWhenNativeBackendFails() {
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> {
            throw new IllegalStateException("backend boom");
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(buildFrameUpdate(new SectionKey(10, 11, 12), 100));

        require(rtCore.state() == RtCore.State.DISABLED_BACKEND_FAILURE, "backend init failure should disable rt core");
        require(rtCore.summary().acceptedFrameUpdates() == 0L, "failed backend must not accept frame updates");
    }

    private static void closesRetainedNativeBackendResources() {
        StringBuilder closed = new StringBuilder();
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> {
            scope.retain("test native backend", () -> closed.append("closed"));
            return new GuardedRtCore.NativeBackend() {
                @Override
                public void acceptFrameUpdate(RendererFrameUpdate update) {
                    require(update.hasChanges(), "backend should only receive changed updates");
                }

                @Override
                public String summary() {
                    return "nativeBackend=test";
                }
            };
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(buildFrameUpdate(new SectionKey(13, 14, 15), 101));
        rtCore.close();

        require(rtCore.state() == RtCore.State.CLOSED, "rt core should close");
        require("closed".contentEquals(closed), "rt core should close retained backend resources");
    }

    private static void disablesWhenNativeBackendUpdateFailsAndClosesResources() {
        StringBuilder closed = new StringBuilder();
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> {
            scope.retain("failing update backend", () -> closed.append("closed"));
            return new GuardedRtCore.NativeBackend() {
                @Override
                public void acceptFrameUpdate(RendererFrameUpdate update) {
                    throw new IllegalStateException("update boom");
                }

                @Override
                public String summary() {
                    return "nativeBackend=failingUpdate";
                }
            };
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(buildFrameUpdate(new SectionKey(16, 17, 18), 102));

        require(rtCore.state() == RtCore.State.DISABLED_BACKEND_FAILURE, "backend update failure should disable rt core");
        require(rtCore.summary().acceptedFrameUpdates() == 0L, "failed update must not be counted as accepted");
        require("closed".contentEquals(closed), "backend update failure should close retained resources");
    }

    private static void pumpsReadyBackendOnEmptyFrames() {
        int[] backendPumps = {0};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
                require(!update.hasChanges(), "test backend should receive the empty frame");
                backendPumps[0]++;
            }

            @Override
            public String summary() {
                return "nativeBackend=pumped";
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(emptyFrameUpdate());

        require(backendPumps[0] == 1, "ready backend should be pumped even when the scene has no new changes");
        require(rtCore.summary().acceptedFrameUpdates() == 0L, "empty backend pumps must not inflate accepted update telemetry");
    }

    private static void throttlesBackendSummaryOnEmptyFramePumps() {
        int[] summaryCalls = {0};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
                require(!update.hasChanges(), "test backend should receive only empty frame pumps");
            }

            @Override
            public String summary() {
                summaryCalls[0]++;
                return "nativeBackend=summaryThrottleProbe,calls=" + summaryCalls[0];
            }
        });
        rtCore.acceptCapability(capability(true));

        for (int index = 0; index < 5; index++) {
            rtCore.acceptFrameUpdate(emptyFrameUpdate());
        }

        require(summaryCalls[0] == 5,
                "empty frame pumps should refresh backend summary during warmup, then leave it off the per-frame hot path");
        require(rtCore.summary().backendSummary().contains("calls=5"),
                "cached backend summary should retain the latest throttled refresh");
    }

    private static void throttlesBackendSummaryOnChangedFramePumps() {
        int[] summaryCalls = {0};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
                require(update.hasChanges(), "test backend should receive changed frames");
            }

            @Override
            public String summary() {
                summaryCalls[0]++;
                return "nativeBackend=changedSummaryThrottleProbe,calls=" + summaryCalls[0];
            }
        });
        rtCore.acceptCapability(capability(true));

        for (int index = 0; index < 64; index++) {
            rtCore.acceptFrameUpdate(buildFrameUpdate(new SectionKey(index, 4, 0), index + 1));
        }

        require(summaryCalls[0] == 5,
                "changed frame submissions must not serialize the full backend graph on the hot path");
        rtCore.refreshDiagnosticSummary();
        require(summaryCalls[0] == 6,
                "an explicit diagnostics boundary must refresh the cached backend summary exactly once");
        require(rtCore.summary().backendSummary().contains("calls=6"),
                "explicit diagnostics refresh must publish the latest backend summary");
    }

    private static void forwardsFrameStateToReadyBackendOnEmptyFrames() {
        RendererFrameState expected = frameState(91L);
        RendererFrameState[] observed = {RendererFrameState.unavailable()};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
                observed[0] = update.frameState();
            }

            @Override
            public String summary() {
                return "nativeBackend=frameStateProbe";
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch(), expected));

        require(observed[0].equals(expected), "ready backend should receive frame state on empty frame pumps");
    }

    private static void forwardsLatestFrameSnapshotFromReadyBackend() {
        RtFrameSnapshot expected = RtFrameSnapshot.capture(new byte[]{
                1, 2, 3, 4,
                5, 6, 7, 8,
                9, 10, 11, 12,
                13, 14, 15, 16
        }, 2, 2, 33L);
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public RtFrameSnapshot latestFrameSnapshot() {
                return expected;
            }

            @Override
            public String summary() {
                return "nativeBackend=snapshotProbe";
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch(), frameState(33L)));

        require(rtCore.latestFrameSnapshot().equals(expected), "ready backend latest frame snapshot should be exposed");
        require(rtCore.summary().backendSummary().contains("snapshotProbe"), "backend summary should still update");
    }

    private static void forwardsLatestSharedFrameSequenceFromReadyBackend() {
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public long latestSharedFrameSequence() {
                return 44L;
            }

            @Override
            public String summary() {
                return "nativeBackend=sharedSequenceProbe";
            }
        });
        require(rtCore.latestSharedFrameSequence() == -1L, "not-ready RT core must not expose shared frame sequence");

        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch(), frameState(44L)));

        require(rtCore.latestSharedFrameSequence() == 44L, "ready backend shared frame sequence should be exposed");

        GuardedRtCore failing = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public long latestSharedFrameSequence() {
                throw new IllegalStateException("sequence boom");
            }

            @Override
            public String summary() {
                return "nativeBackend=failingSharedSequenceProbe";
            }
        });
        failing.acceptCapability(capability(true));
        failing.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch(), frameState(45L)));

        require(failing.latestSharedFrameSequence() == -1L, "shared frame sequence failure should be guarded");
        require(
                failing.summary().backendSummary().contains("nativeBackendSharedFrameSequenceFailure"),
                "shared frame sequence failure should update backend summary"
        );
    }

    private static void forwardsSharedFramePresentationAcknowledgement() {
        long[] acknowledged = {-1L, 0L};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public boolean acknowledgeSharedFramePresented(long frameStateSequence, long vulkanImage) {
                acknowledged[0] = frameStateSequence;
                acknowledged[1] = vulkanImage;
                return true;
            }

            @Override
            public String summary() {
                return "nativeBackend=sharedPresentationAckProbe";
            }
        });
        require(
                !rtCore.acknowledgeSharedFramePresented(51L, 0xCAFE_BABEL),
                "not-ready RT core must not acknowledge shared presentation"
        );

        rtCore.acceptCapability(capability(true));
        require(
                rtCore.acknowledgeSharedFramePresented(51L, 0xCAFE_BABEL),
                "ready RT core must forward shared presentation acknowledgement"
        );
        require(acknowledged[0] == 51L, "shared presentation acknowledgement sequence mismatch");
        require(acknowledged[1] == 0xCAFE_BABEL, "shared presentation acknowledgement image mismatch");
        require(
                expectFailure(() -> rtCore.acknowledgeSharedFramePresented(-1L, 1L))
                        instanceof IllegalArgumentException,
                "negative shared presentation sequence must be rejected"
        );
        require(
                expectFailure(() -> rtCore.acknowledgeSharedFramePresented(1L, 0L))
                        instanceof IllegalArgumentException,
                "null shared presentation image must be rejected"
        );
    }

    private static void forwardsRuntimeActivityFromReadyBackend() {
        RtCore.RuntimeActivity expected = new RtCore.RuntimeActivity(7L, 2L, 34L);
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public RtCore.RuntimeActivity runtimeActivity() {
                return expected;
            }

            @Override
            public String summary() {
                return "nativeBackend=activityProbe";
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch(), frameState(35L)));

        require(rtCore.runtimeActivity().equals(expected), "ready backend runtime activity should be exposed");
        require(rtCore.runtimeActivity().hasFrameDispatch(), "runtime activity should report frame dispatches");
        require(
                rtCore.runtimeActivity().asLogFragment().contains("frameDispatches=7"),
                "runtime activity log fragment should include dispatch count"
        );
        require(
                expectFailure(() -> new RtCore.RuntimeActivity(-1L, 0L, -1L)) instanceof IllegalArgumentException,
                "negative dispatch count should be rejected"
        );
        require(
                expectFailure(() -> new RtCore.RuntimeActivity(1L, 0L, 1L)) instanceof IllegalArgumentException,
                "readback sequence without readbacks should be rejected"
        );
    }

    private static void forwardsSceneReadinessFromReadyBackend() {
        RtSceneReadiness expected = new RtSceneReadiness(
                true,
                72,
                0,
                0L,
                1000L,
                4L,
                4L,
                false
        );
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public RtSceneReadiness sceneReadiness() {
                return expected;
            }

            @Override
            public String summary() {
                return "nativeBackend=readinessProbe";
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch(), frameState(34L)));

        require(rtCore.sceneReadiness().equals(expected), "ready backend scene readiness should be exposed");
        require(rtCore.sceneReadiness().builtRevisionIsCurrent(), "scene readiness should retain revision status");
    }

    private static void prefersNvidiaDiscreteRtDevice() {
        VulkanRtCapabilityProbe.Result result = capability(List.of(
                device("AMD RT Device", AMD_VENDOR_ID, 10, VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, true),
                device("NVIDIA RT Device", NVIDIA_VENDOR_ID, 20, VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, true)
        ));

        require(result.hardwareRayTracingReady(), "discrete RT capability should be production ready");
        require("NVIDIA RT Device".equals(result.preferredDevice().name()), "NVIDIA discrete RT device should be preferred");
    }

    private static void rejectsIntegratedRtDeviceForProduction() {
        VulkanRtCapabilityProbe.Result result = capability(List.of(
                device("Integrated RT Device", INTEL_VENDOR_ID, 30, VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, true)
        ));

        require(!result.hardwareRayTracingReady(), "integrated GPU must not satisfy the production RT gate");
        require(result.preferredDevice() == null, "integrated GPU must not become the preferred production RT device");
    }

    private static void queuesSectionBlasBuildsWithBackpressure() {
        RtSectionBlasCache.PendingBuildQueue queue = new RtSectionBlasCache.PendingBuildQueue();
        SectionKey first = new SectionKey(31, 4, 32);
        SectionKey second = new SectionKey(33, 4, 34);

        queue.enqueue(singleFaceMesh(first, 1));
        queue.enqueue(singleFaceMesh(second, 2));
        queue.enqueue(singleFaceMesh(first, 3));

        require(queue.size() == 2, "queue should keep only the latest mesh per section");
        require(queue.pendingTriangles() == 4L, "pending triangle count should reflect replacement");
        require(queue.enqueuedSections() == 3L, "enqueue telemetry should include replaced work");
        require(queue.replacedSections() == 1L, "replacement telemetry mismatch");

        SectionTriangleMesh firstPolled = queue.pollNext(0, 0L, 8, 3L);
        require(firstPolled != null && firstPolled.key().equals(first), "first section should keep its original queue order");
        require(queue.pollNext(1, firstPolled.triangleCount(), 8, 3L) == null, "triangle budget should stop after first build");
        require(queue.size() == 1, "budget stop must leave later work pending");

        require(queue.cancel(second), "queued section removal should cancel pending work");
        require(queue.size() == 0, "cancelled work should leave no pending mesh");
        require(queue.cancelledSections() == 1L, "cancel telemetry mismatch");

        SectionTriangleMesh byteLimitedFirst = singleFaceMesh(first, 4);
        SectionTriangleMesh byteLimitedSecond = singleFaceMesh(second, 5);
        queue.enqueue(byteLimitedFirst);
        queue.enqueue(byteLimitedSecond);
        SectionTriangleMesh byteBudgetPolled = queue.pollNext(
                0,
                0L,
                8,
                Long.MAX_VALUE,
                0L,
                byteLimitedFirst.estimatedBytes()
        );
        require(byteBudgetPolled != null && byteBudgetPolled.key().equals(first),
                "byte-budgeted drain should poll the first fitting section");
        require(queue.pollNext(
                1,
                byteBudgetPolled.triangleCount(),
                8,
                Long.MAX_VALUE,
                byteBudgetPolled.estimatedBytes(),
                byteBudgetPolled.estimatedBytes()
        ) == null, "byte budget should stop after first build");
        require(queue.size() == 1, "byte budget stop must leave later work pending");
        require(queue.cancel(second), "queued section should remain cancellable after byte-budget stop");

        SectionKey background = new SectionKey(35, 4, 36);
        SectionKey foreground = new SectionKey(37, 4, 38);
        queue.enqueue(singleFaceMesh(background, 6));
        queue.enqueue(singleFaceMesh(foreground, 7));
        SectionTriangleMesh prioritized = queue.pollNext(
                0,
                0L,
                8,
                Long.MAX_VALUE,
                0L,
                Long.MAX_VALUE,
                Set.of(foreground)
        );
        require(prioritized != null && prioritized.key().equals(foreground),
                "foreground section must bypass older background work without discarding it");
        SectionTriangleMesh preservedBackground = queue.pollNext(0, 0L, 8, Long.MAX_VALUE);
        require(preservedBackground != null && preservedBackground.key().equals(background),
                "foreground priority must retain background work for bounded convergence");
    }

    private static void evictsOldPendingSectionBlasBuildsWhenQueueBudgetIsExceeded() {
        RtSectionBlasCache.PendingBuildQueue queue = new RtSectionBlasCache.PendingBuildQueue(2, Long.MAX_VALUE);
        SectionKey first = new SectionKey(41, 4, 42);
        SectionKey second = new SectionKey(43, 4, 44);
        SectionKey third = new SectionKey(45, 4, 46);

        queue.enqueue(singleFaceMesh(first, 1));
        queue.enqueue(singleFaceMesh(second, 2));
        queue.enqueue(singleFaceMesh(third, 3));

        require(queue.size() == 2, "pending queue should enforce section budget");
        require(queue.evictedSections() == 1L, "pending queue eviction telemetry mismatch");
        SectionTriangleMesh firstPolled = queue.pollNext(0, 0L, 8, Long.MAX_VALUE);
        SectionTriangleMesh secondPolled = queue.pollNext(1, firstPolled.triangleCount(), 8, Long.MAX_VALUE);
        require(firstPolled.key().equals(second), "oldest pending build should be evicted first");
        require(secondPolled.key().equals(third), "newest pending build should be retained");

        RtSectionBlasCache.PendingBuildQueue byteLimitedQueue = new RtSectionBlasCache.PendingBuildQueue(
                8,
                singleFaceMesh(first, 1).estimatedBytes()
        );
        byteLimitedQueue.enqueue(singleFaceMesh(first, 1));
        byteLimitedQueue.enqueue(singleFaceMesh(second, 2));
        require(byteLimitedQueue.size() == 1, "pending queue should enforce byte budget");
        require(byteLimitedQueue.evictedSections() == 1L, "byte-budget eviction telemetry mismatch");
    }

    private static void keepsOneSectionBlasBuildOwnerAcrossViewRevisions() {
        RtSectionBlasCache.PendingBuildQueue queue = new RtSectionBlasCache.PendingBuildQueue();
        RtSectionBlasCache.PendingBuildOwnership ownership = new RtSectionBlasCache.PendingBuildOwnership();
        SectionKey key = new SectionKey(39, 4, 40);
        SectionTriangleMesh sourceMesh = singleFaceMesh(key, 8);

        require(ownership.enqueueIfUnowned(sourceMesh, queue), "first visible admission must enqueue BLAS work");
        for (int revision = 0; revision < 256; revision++) {
            require(!ownership.enqueueIfUnowned(sourceMesh, queue),
                    "pure view revisions must preserve the queued BLAS owner");
        }
        require(queue.enqueuedSections() == 1L, "view churn must not replace identical queued BLAS work");

        SectionTriangleMesh submitted = queue.pollNext(0, 0L, 1, Long.MAX_VALUE);
        require(ownership.claimAsync(List.of(submitted)).equals(List.of(submitted)),
                "queued owner must transition into async ownership exactly once");
        require(ownership.claimAsync(List.of(submitted)).isEmpty(),
                "duplicate async claim for the same immutable mesh generation must be idempotent");
        for (int revision = 0; revision < 256; revision++) {
            require(!ownership.enqueueIfUnowned(sourceMesh, queue),
                    "pure view revisions must preserve recording and in-flight BLAS ownership");
        }
        require(queue.isEmpty(), "in-flight BLAS ownership must prevent duplicate queued work");

        SectionTriangleMesh changedMesh = singleFaceMesh(key, 9);
        require(ownership.enqueueIfUnowned(changedMesh, queue),
                "a new source generation must remain eligible while stale GPU work retires");
        SectionTriangleMesh changedSubmitted = queue.pollNext(0, 0L, 1, Long.MAX_VALUE);
        require(ownership.claimAsync(List.of(changedSubmitted)).equals(List.of(changedSubmitted)),
                "new source generation must atomically replace a retiring async owner");
        ownership.releaseAsync(sourceMesh);
        require(!ownership.enqueueIfUnowned(changedMesh, queue),
                "late completion from an old generation must not release the current owner");
        ownership.releaseAsync(changedMesh);
        require(ownership.enqueueIfUnowned(changedMesh, queue),
                "completed ownership must allow an explicitly requested rebuild");
    }

    private static void treatsEquivalentRemeshAsSameSourceGeneration() {
        SectionKey key = new SectionKey(40, 4, 41);
        SectionTriangleMesh original = twoUpwardFaceMesh(key, 1, 5);
        SectionTriangleMesh equivalentRemesh = twoUpwardFaceMesh(key, 1, 5);
        SectionTriangleMesh materialRemesh = copyMeshWithBlockStateIds(original, new int[]{31, 47});
        SectionTriangleMesh changedGeometry = twoUpwardFaceMesh(key, 1, 6);

        require(original != equivalentRemesh, "test requires distinct immutable mesh objects");
        require(
                RtSectionBlasCache.sameExactBlasGeneration(original, equivalentRemesh),
                "content-equivalent remeshing must preserve the exact BLAS generation"
        );
        require(
                RtSectionBlasCache.sameExactBlasGeneration(original, materialRemesh),
                "material-only remeshing must preserve the exact BLAS generation"
        );
        require(
                !RtSectionBlasCache.sameExactBlasGeneration(original, changedGeometry),
                "real vertex/index changes must create a new exact BLAS generation"
        );
    }

    private static void growsPendingSectionCapacityToResidentSourceHighWater() {
        RtSectionBlasCache.PendingBuildQueue queue = new RtSectionBlasCache.PendingBuildQueue(4, Long.MAX_VALUE);
        queue.ensureSectionCapacity(786);
        require(queue.initialSectionCapacity() == 4,
                "dynamic queue growth must preserve the configured warm-start capacity");
        require(queue.sectionCapacity() == 1024,
                "resident source capacity must grow to a stable power-of-two high-water mark");
        for (int index = 0; index < 786; index++) {
            queue.enqueue(singleFaceMesh(new SectionKey(index, 4, 0), index + 1));
        }
        require(queue.size() == 786,
                "the complete resident source work set must remain queued without self-eviction");
        require(queue.evictedSections() == 0L,
                "dynamic foreground capacity must eliminate fixed-cliff queue churn");
        queue.ensureSectionCapacity(128);
        require(queue.sectionCapacity() == 1024,
                "persistent queue capacity must not shrink and reintroduce camera-boundary churn");
    }

    private static void adaptsSectionBlasBuildBudgetToFrameCost() {
        RtSectionBlasCache.AdaptiveBuildBudget budget = new RtSectionBlasCache.AdaptiveBuildBudget(
                8,
                96_000L,
                1,
                12_000L,
                3_000_000L,
                7_000_000L
        );

        RtSectionBlasCache.AdaptiveBuildBudget.Limits initial = budget.currentLimits();
        require(initial.maxBuilds() == 8, "adaptive budget should immediately feed the async BLAS queue");
        require(initial.maxTriangles() == 24_000L, "adaptive budget should start with a real warm-up triangle budget");

        budget.recordBuild(8_000_000L, true);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits reduced = budget.currentLimits();
        require(reduced.maxBuilds() == 4, "slow BLAS builds should reduce per-frame build count");
        require(reduced.maxTriangles() == 12_000L, "slow BLAS builds should reduce per-frame triangle count");

        budget.recordBuild(1_000_000L, true);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits recovered = budget.currentLimits();
        require(recovered.maxBuilds() == 8, "fast backlogged builds should recover enough build slots to keep the GPU fed");
        require(recovered.maxTriangles() > reduced.maxTriangles(), "fast backlogged builds should recover triangle count");

        budget.recordIdle(false);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits reset = budget.currentLimits();
        require(reset.maxBuilds() == 8, "idle budget should reset to the warm-up build count");
        require(reset.maxTriangles() == 24_000L, "idle budget should reset to the warm-up triangle count");
    }

    private static void keepsAsyncSectionBlasLatencyOutOfSubmissionBudget() {
        RtSectionBlasCache.AdaptiveBuildBudget budget = new RtSectionBlasCache.AdaptiveBuildBudget(
                8,
                96_000L,
                1,
                12_000L,
                3_000_000L,
                7_000_000L
        );

        budget.recordBuild(600_000L, true);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits afterFastSubmit = budget.currentLimits();
        require(afterFastSubmit.maxBuilds() == 8,
                "fast async BLAS submission should ramp build count despite later fence latency");
        require(afterFastSubmit.maxTriangles() == 48_000L,
                "fast async BLAS submission should ramp triangle budget despite later fence latency");

        budget.recordBuild(600_000L, true);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits afterSecondFastSubmit = budget.currentLimits();
        require(afterSecondFastSubmit.maxBuilds() == 8,
                "async BLAS budget should keep feeding the GPU while main-thread submission is cheap");
        require(afterSecondFastSubmit.maxTriangles() == 72_000L,
                "async BLAS triangle budget should keep increasing while submissions are cheap");
    }

    private static void boundsForegroundSectionBlasSubmissionLatency() {
        RtSectionBlasCache.AdaptiveBuildBudget.Limits frameLimits =
                new RtSectionBlasCache.AdaptiveBuildBudget.Limits(86, 2_064_000L);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits foregroundLimits =
                RtSectionBlasCache.submissionLimits(frameLimits, true);
        require(foregroundLimits.equals(frameLimits),
                "the selected foreground BLAS batch must consume the adaptive frame budget");
        RtSectionBlasCache.AdaptiveBuildBudget.Limits backgroundLimits =
                RtSectionBlasCache.submissionLimits(frameLimits, false);
        require(backgroundLimits.maxBuilds() == 8,
                "background BLAS batches must remain small enough for foreground queue preemption");
        require(backgroundLimits.maxTriangles() == 96_000L,
                "background BLAS batches must bound single-queue head-of-line latency");

        RtSectionBlasCache.AdaptiveBuildBudget.Limits alreadySmall =
                new RtSectionBlasCache.AdaptiveBuildBudget.Limits(4, 48_000L);
        require(RtSectionBlasCache.submissionLimits(alreadySmall, true).equals(alreadySmall),
                "foreground latency policy must never inflate a reduced frame budget");
        require(RtSectionBlasCache.backgroundCapacity(12) == 3,
                "background BLAS work must occupy at most one quarter of in-flight batch ownership");
        require(RtSectionBlasCache.backgroundBatchCapacity(12) == 1,
                "a single Vulkan build queue must retain only one background batch ahead of foreground work");
        require(RtSectionBlasCache.effectiveSubmissionWindow(12, 1) == 12,
                "one ordered Vulkan queue must retain independently recorded foreground batches");
        require(RtSectionBlasCache.effectiveSubmissionWindow(12, 3) == 12,
                "the BLAS submission window must retain configured recording capacity across queue counts");
        require(RtSectionBlasCache.effectiveSubmissionWindow(2, 3) == 2,
                "the configured submission ceiling must remain authoritative on wider devices");
        require(VulkanRtDeviceContext.requestedQueueCount(1) == 1,
                "single-queue devices must retain one ordered RHI queue");
        require(VulkanRtDeviceContext.requestedQueueCount(8) == 1,
                "build and frame work must share one queue until cross-queue GPU dependencies exist");
        require(RtSectionBlasCache.backgroundCapacity(512) == 128,
                "background section retention must leave deterministic foreground capacity");
        require(RtSectionBlasCache.backgroundCapacity(1_073_741_824L) == 268_435_456L,
                "background source retention must leave deterministic foreground byte capacity");
        require(RtSectionBlasCache.backgroundCapacity(1) == 1,
                "single-slot devices must retain background forward progress");
        require(RtSectionBlasCache.compareBuildSubmissionPriority(true, 9L, false, 1L) < 0,
                "new authoritative-view requests must outrank older unstarted background recording");
        require(RtSectionBlasCache.compareBuildSubmissionPriority(false, 1L, false, 2L) < 0,
                "equal-priority BLAS requests must retain deterministic FIFO ownership");
        require(!RtSectionBlasCache.shouldProcessFarFieldBuilds(500_000L, 200_000L, true),
                "far-field proxies must never steal the render-thread budget from active-view BLAS convergence");
        require(!RtSectionBlasCache.shouldProcessFarFieldBuilds(500_000L, 500_000L, false),
                "an exhausted foreground frame budget must not force one synchronous far-field proxy build");
        require(RtSectionBlasCache.shouldProcessFarFieldBuilds(500_000L, 200_000L, false),
                "far-field convergence may consume genuine leftover budget after foreground work settles");
    }

    private static void keepsBackgroundRecordingsBehindInitialForegroundGeneration() {
        SectionKey firstBootstrapSection = new SectionKey(1, 4, 1);
        SectionKey secondBootstrapSection = new SectionKey(1, 5, 1);
        Set<SectionKey> provisionalPriority = RtSectionBlasCache.provisionalBuildPriorityKeys(
                false,
                Set.of(),
                List.of(firstBootstrapSection, secondBootstrapSection)
        );
        require(provisionalPriority.equals(Set.of(firstBootstrapSection, secondBootstrapSection)),
                "the first bounded mesh batch must seed BLAS priority before authoritative visibility arrives");
        require(RtSectionBlasCache.provisionalBuildPriorityKeys(
                false,
                provisionalPriority,
                List.of(new SectionKey(20, 4, 20))
        ).equals(provisionalPriority), "resident streaming must not replace the provisional bootstrap generation");
        require(RtSectionBlasCache.provisionalBuildPriorityKeys(
                true,
                Set.of(),
                List.of(firstBootstrapSection)
        ).isEmpty(), "authoritative visibility must remain the sole source of final coverage priority");
        require(RtSectionBlasCache.provisionalBuildPriorityKeys(
                false,
                Set.of(),
                List.of(firstBootstrapSection)
        ).equals(Set.of(firstBootstrapSection)),
                "an empty authoritative observation must not suppress provisional BLAS priority");
        require(!RtSectionBlasCache.shouldSubmitRecordedBuild(false, false, true, 0),
                "background BLAS recordings must remain CPU-side until the authoritative foreground is known");
        require(RtSectionBlasCache.shouldSubmitRecordedBuild(false, false, true, 1),
                "a recording containing newly identified foreground work must bypass the initial submit gate");
        require(!RtSectionBlasCache.shouldSubmitRecordedBuild(true, true, true, 0),
                "completed background recording must not occupy the ordered GPU queue while foreground coverage is incomplete");
        require(RtSectionBlasCache.shouldSubmitRecordedBuild(true, true, true, 4),
                "foreground generation work must submit while initial coverage is incomplete");
        require(!RtSectionBlasCache.shouldSubmitRecordedBuild(true, false, true, 0),
                "background work must stay behind TLAS material and descriptor convergence until the first front binds");
        require(RtSectionBlasCache.shouldSubmitRecordedBuild(true, false, false, 0),
                "background convergence must resume immediately after the first world front binds");
        boolean rejectedNegativeCount = false;
        try {
            RtSectionBlasCache.shouldSubmitRecordedBuild(true, true, true, -1);
        } catch (IllegalArgumentException expected) {
            rejectedNegativeCount = true;
        }
        require(rejectedNegativeCount, "invalid foreground section counts must fail before changing queue policy");
    }

    private static void requiresCompleteAuthoritativeFrontBeforeSteadyStatePacing() {
        SectionKey first = new SectionKey(3, 4, 5);
        SectionKey second = new SectionKey(3, 5, 5);
        Set<SectionKey> authoritativeForeground = Set.of(first, second);

        require(!RtSectionBlasCache.boundFrontCoversAuthoritativeForeground(
                        Set.of(),
                        false,
                        Set.of(first)
                ),
                "an empty authoritative view must never complete the first world-front gate");
        require(!RtSectionBlasCache.boundFrontCoversAuthoritativeForeground(
                        authoritativeForeground,
                        true,
                        authoritativeForeground
                ),
                "bound TLAS keys cannot complete the first world front while authoritative BLAS coverage is incomplete");
        require(!RtSectionBlasCache.boundFrontCoversAuthoritativeForeground(
                        authoritativeForeground,
                        false,
                        Set.of(first)
                ),
                "a provisional or partial TLAS must not switch BLAS scheduling to steady-state pacing");
        require(RtSectionBlasCache.boundFrontCoversAuthoritativeForeground(
                        authoritativeForeground,
                        false,
                        authoritativeForeground
                ),
                "steady-state pacing may begin only after the bound TLAS covers the complete authoritative foreground");
    }

    private static void prioritizesInitialWorldFrontBeforeFullResolutionDispatch() {
        require(VulkanRtDeviceContext.initialWorldFrontBuildReady(false, false, false, false),
                "non-authoritative native diagnostics must retain their complete all-resident initial TLAS");
        require(!VulkanRtDeviceContext.initialWorldFrontBuildReady(false, true, false, false),
                "an empty authoritative view must not enqueue a partial initial TLAS");
        require(!VulkanRtDeviceContext.initialWorldFrontBuildReady(false, true, true, true),
                "authoritative coverage gaps must keep initial TLAS and full-resolution dispatch blocked");
        require(VulkanRtDeviceContext.initialWorldFrontBuildReady(false, true, true, false),
                "complete authoritative BLAS coverage must permit the one initial world TLAS build");
        require(VulkanRtDeviceContext.initialWorldFrontBuildReady(true, true, true, true),
                "a committed front must remain dispatchable while the next authoritative generation streams");
        require(RtSectionBlasCache.shouldApplyCompletedBuildResults(true, false),
                "completed initial-front BLAS results must not be split across frame-budget pumps");
        require(!RtSectionBlasCache.shouldApplyCompletedBuildResults(false, false),
                "steady-state BLAS application must continue honoring the foreground frame budget");
        require(RtSectionBlasCache.shouldApplyCompletedBuildResults(false, true),
                "available steady-state budget must continue applying completed BLAS results");
    }

    private static void keepsDefaultStreamingBudgetsAlignedWithRtWorldLoading() {
        top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget budget =
                top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget.DEFAULT;
        require(budget.maxCpuBuildsInFlight() >= 64 && budget.maxCpuBuildsInFlight() <= 128,
                "default CPU build queue must feed the active view without retaining an entire streamed world");
        require(budget.maxCompletedBuildsWaiting() >= 32 && budget.maxCompletedBuildsWaiting() <= 96,
                "default completed-build queue must absorb a bounded worker burst without heap-scale retention");
        require(budget.maxRtPendingMeshSections() >= 256 && budget.maxRtPendingMeshSections() <= 1024,
                "default RT pending queue must be view-scale rather than world-stream-scale");
        require(budget.maxRtPendingMeshBytes() >= 128L * 1024L * 1024L
                        && budget.maxRtPendingMeshBytes() <= 512L * 1024L * 1024L,
                "default RT pending bytes must bound Java source retention under the smoke heap");
        require(budget.maxRtCachedMeshSections() >= 4096 && budget.maxRtCachedMeshSections() <= 8192,
                "32-distance RT must retain one complete authoritative generation without the legacy 1024-section cliff");
        require(budget.maxRtCachedBlasBytes() >= 512L * 1024L * 1024L
                        && budget.maxRtCachedBlasBytes() <= 2L * 1024L * 1024L * 1024L,
                "default BLAS cache must retain the complete generation while preserving a bounded GPU pool");
    }

    private static void packsSectionMaterialRecordsForClosestHitLookup() {
        SectionTriangleMesh mesh = new SectionTriangleMesh(
                new SectionKey(51, 4, 52),
                new short[]{
                        0, 0, 0,
                        1, 0, 0,
                        1, 1, 0,
                        0, 1, 0,
                },
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{12345},
                new byte[]{7},
                new byte[]{3},
                new int[]{top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 4)},
                new byte[]{12},
                new byte[]{top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE},
                new int[]{42},
                new int[]{top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F)},
                new int[]{top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F)},
                new int[]{top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F)},
                new int[]{top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F)},
                new byte[]{1},
                new byte[]{0}
        );

        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material));

        require(material.faceCount() == 1, "single-face mesh should produce one material face");
        require(material.estimatedBytes() == 48, "face material record should be three std430-friendly uvec4 values");
        require(snapshot.sectionCount() == 1, "snapshot should contain one section range");
        require(snapshot.faceCount() == 1, "snapshot should contain one face record");
        require(snapshot.sectionRecords()[0] == 0, "first section face offset should be zero");
        require(snapshot.sectionRecords()[1] == 1, "first section face count should be one");
        require(snapshot.faceRecords()[0] == 12345, "block state id should be stored verbatim");
        require(snapshot.faceRecords()[1] == (7 | (3 << 8) | (12 << 16)
                | (top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE << 24)),
                "fluid, direction, light, and flags should share the metadata word");
        require(snapshot.faceRecords()[2]
                        == top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 4),
                "map color word should preserve packed vanilla sky/block light in the high byte");
        require(snapshot.faceRecords()[3] == (42 | 0x8000_0000), "texture id and tint flag should share the texture word");
        require(snapshot.faceRecords()[4] == top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                "first vertex UV should be stored in the second material uvec4");
        require(snapshot.faceRecords()[5] == top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                "second vertex UV should be stored in the second material uvec4");
        require(snapshot.faceRecords()[6] == top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                "third vertex UV should be stored in the second material uvec4");
        require(snapshot.faceRecords()[7] == top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F),
                "fourth vertex UV should be stored in the second material uvec4");
        int expectedVertexLighting = VanillaQuadLighting.packVertex(4 * 16, 15 * 16, 1.0F);
        require(snapshot.faceRecords()[8] == expectedVertexLighting,
                "first vertex lighting should start the third material uvec4");
        require(snapshot.faceRecords()[9] == expectedVertexLighting,
                "second vertex lighting should be stored in the third material uvec4");
        require(snapshot.faceRecords()[10] == expectedVertexLighting,
                "third vertex lighting should be stored in the third material uvec4");
        require(snapshot.faceRecords()[11] == expectedVertexLighting,
                "fourth vertex lighting should be stored in the third material uvec4");
        require(snapshot.textureSnapshot().textureCount() >= 1, "material snapshot should carry a texture catalog snapshot");
        require(
                snapshot.equals(RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material))),
                "equivalent material snapshots should compare by packed contents"
        );
        int[] copiedSectionRecords = snapshot.sectionRecords();
        copiedSectionRecords[0] = 99;
        require(snapshot.sectionRecords()[0] == 0, "material snapshot accessors must return defensive copies");

        RuntimeException failure = expectFailure(() -> RtSceneMaterialTable.SectionMaterial.fromMesh(new SectionTriangleMesh(
                new SectionKey(52, 4, 53),
                new short[]{
                        0, 0, 0,
                        1, 0, 0,
                        1, 1, 0,
                        0, 1, 0,
                },
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{1},
                new byte[]{0},
                new byte[]{9}
        )));
        require(failure instanceof IllegalArgumentException, "invalid face direction should be rejected before GPU upload");
    }

    private static void keepsSplitAlphaCutoutMaterialRecordsAlignedWithGeometrySegments() {
        SectionTriangleMesh mesh = new SectionTriangleMesh(
                new SectionKey(53, 4, 54),
                new short[]{
                        0, 0, 0,
                        1, 0, 0,
                        1, 1, 0,
                        0, 1, 0,
                        2, 0, 0,
                        3, 0, 0,
                        3, 1, 0,
                        2, 1, 0,
                        4, 0, 0,
                        5, 0, 0,
                        5, 1, 0,
                        4, 1, 0,
                },
                new int[]{
                        0, 1, 2, 0, 2, 3,
                        4, 5, 6, 4, 6, 7,
                        8, 9, 10, 8, 10, 11
                },
                new int[]{101, 102, 103},
                new byte[]{0, 0, 0},
                new byte[]{
                        (byte) top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection.POSITIVE_Z.ordinal(),
                        (byte) top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection.POSITIVE_Z.ordinal(),
                        (byte) top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection.POSITIVE_Z.ordinal()
                },
                new int[]{0x101010, 0x202020, 0x303030},
                new byte[]{0, 0, 0},
                new byte[]{
                        top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE,
                        top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE,
                        top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                },
                new int[]{11, 22, 33},
                new int[]{
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F)
                },
                new int[]{
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F)
                },
                new int[]{
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F)
                },
                new int[]{
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F)
                },
                new byte[]{0, 0, 0},
                new byte[]{0, 1, 0}
        );

        List<SectionTriangleMesh> parts = mesh.splitByAlphaCutout();
        List<float[]> geometryPositions = new java.util.ArrayList<>();
        List<int[]> geometryIndices = new java.util.ArrayList<>();
        List<Boolean> geometryOpaque = new java.util.ArrayList<>();
        mesh.forEachTriangleGeometryByAlphaCutout((positions, indices, opaque) -> {
            geometryPositions.add(positions);
            geometryIndices.add(indices);
            geometryOpaque.add(opaque);
        });
        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material));

        require(parts.size() == 2, "mixed alpha mesh should become opaque and any-hit geometry segments");
        require(geometryPositions.size() == 2 && geometryIndices.size() == 2,
                "BLAS geometry partitioning must preserve opaque and any-hit segments without cloning material payloads");
        require(geometryOpaque.equals(List.of(true, false)),
                "BLAS geometry partition order must remain opaque before any-hit");
        require(geometryPositions.get(0).length == 2 * 4 * 3 && geometryIndices.get(0).length == 2 * 6,
                "opaque BLAS geometry must contain exactly the two opaque quads");
        require(geometryPositions.get(1).length == 4 * 3 && geometryIndices.get(1).length == 6,
                "any-hit BLAS geometry must contain exactly the alpha-cutout quad");
        require(parts.get(0).faceCount() == 2, "opaque geometry segment should contain both non-alpha faces");
        require(parts.get(1).faceCount() == 1, "any-hit geometry segment should contain only alpha faces");
        require(snapshot.sectionRecords()[2] == 2, "section record must store first any-hit face offset");
        require(snapshot.faceRecords()[0] == 101, "first opaque geometry primitive should map to source face 0");
        require(snapshot.faceRecords()[TEST_INTS_PER_FACE_RECORD] == 103, "second opaque geometry primitive should map to source face 2");
        require(snapshot.faceRecords()[2 * TEST_INTS_PER_FACE_RECORD] == 102, "first any-hit geometry primitive should map to source face 1");
        require((snapshot.faceRecords()[3] & 0x3FFF_FFFF) == 11, "opaque face 0 texture id drifted");
        require((snapshot.faceRecords()[TEST_INTS_PER_FACE_RECORD + 3] & 0x3FFF_FFFF) == 33, "opaque face 2 texture id drifted");
        require((snapshot.faceRecords()[2 * TEST_INTS_PER_FACE_RECORD + 3] & 0x3FFF_FFFF) == 22, "alpha face texture id drifted");
        require((snapshot.faceRecords()[3] & 0x4000_0000) == 0, "opaque face 0 must not carry alpha-cutout bit");
        require((snapshot.faceRecords()[TEST_INTS_PER_FACE_RECORD + 3] & 0x4000_0000) == 0, "opaque face 2 must not carry alpha-cutout bit");
        require((snapshot.faceRecords()[2 * TEST_INTS_PER_FACE_RECORD + 3] & 0x4000_0000) != 0, "alpha face must carry alpha-cutout bit for any-hit");
    }

    private static void keepsShaderFaceLookupLocalToSplitGeometrySegments() {
        SectionTriangleMesh mesh = denseCutoutMeshWithShortOpaquePrefix();
        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material));
        int[] sectionRecords = snapshot.sectionRecords();
        int[] faceRecords = snapshot.faceRecords();

        require(sectionRecords[1] == 6, "dense cutout test should expose six material faces");
        require(sectionRecords[2] == 1, "dense cutout test should place masked geometry after one opaque face");
        require(faceRecords[0] == 200, "opaque prefix face must stay first in the material table");
        for (int localCutoutFace = 0; localCutoutFace < 5; localCutoutFace++) {
            int tableFace = sectionRecords[2] + localCutoutFace;
            int expectedBlockStateId = 201 + localCutoutFace;
            require(
                    faceRecords[tableFace * TEST_INTS_PER_FACE_RECORD] == expectedBlockStateId,
                    "geometry-local masked primitive " + localCutoutFace
                            + " must map to material face blockStateId=" + expectedBlockStateId
            );
        }

        int localPrimitiveFace = 3;
        int correctFaceIndex = sectionRecords[2] + localPrimitiveFace;
        int legacyOffsetSubtractedFaceIndex = sectionRecords[2]
                + (localPrimitiveFace >= sectionRecords[2]
                ? localPrimitiveFace - sectionRecords[2]
                : localPrimitiveFace);
        require(
                correctFaceIndex != legacyOffsetSubtractedFaceIndex,
                "test must cover the old shader bug where second-geometry primitive ids were offset-subtracted"
        );
        require(faceRecords[correctFaceIndex * TEST_INTS_PER_FACE_RECORD] == 204, "correct geometry-local lookup should select the fourth cutout face");
        require(faceRecords[legacyOffsetSubtractedFaceIndex * TEST_INTS_PER_FACE_RECORD] == 203,
                "legacy lookup would select the wrong cutout face and scramble leaf textures");

        assertShaderUsesGeometryLocalFaceLookup("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit");
        assertShaderUsesGeometryLocalFaceLookup("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rahit");
    }

    private static SectionTriangleMesh denseCutoutMeshWithShortOpaquePrefix() {
        int faceCount = 6;
        short[] positions = new short[faceCount * 4 * 3];
        int[] indices = new int[faceCount * 6];
        for (int face = 0; face < faceCount; face++) {
            int vertexBase = face * 4;
            int positionBase = vertexBase * 3;
            short x0 = (short) (face * 2);
            short x1 = (short) (x0 + 1);
            positions[positionBase] = x0;
            positions[positionBase + 1] = 0;
            positions[positionBase + 2] = 0;
            positions[positionBase + 3] = x1;
            positions[positionBase + 4] = 0;
            positions[positionBase + 5] = 0;
            positions[positionBase + 6] = x1;
            positions[positionBase + 7] = 1;
            positions[positionBase + 8] = 0;
            positions[positionBase + 9] = x0;
            positions[positionBase + 10] = 1;
            positions[positionBase + 11] = 0;

            int indexBase = face * 6;
            indices[indexBase] = vertexBase;
            indices[indexBase + 1] = vertexBase + 1;
            indices[indexBase + 2] = vertexBase + 2;
            indices[indexBase + 3] = vertexBase;
            indices[indexBase + 4] = vertexBase + 2;
            indices[indexBase + 5] = vertexBase + 3;
        }

        int[] blockStateIds = new int[faceCount];
        int[] mapColors = new int[faceCount];
        int[] textureIds = new int[faceCount];
        byte[] zeroBytes = new byte[faceCount];
        byte[] directions = new byte[faceCount];
        byte[] materialFlags = new byte[faceCount];
        byte[] alphaCutoutFlags = new byte[faceCount];
        Arrays.fill(directions, (byte) top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection.POSITIVE_Z.ordinal());
        Arrays.fill(
                materialFlags,
                (byte) top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
        );
        for (int face = 0; face < faceCount; face++) {
            blockStateIds[face] = 200 + face;
            mapColors[face] = 0x203040 + face;
            textureIds[face] = 100 + face;
            alphaCutoutFlags[face] = (byte) (face == 0 ? 0 : 1);
        }

        int[] uv0 = filledUvs(faceCount, 0.0F, 0.0F);
        int[] uv1 = filledUvs(faceCount, 1.0F, 0.0F);
        int[] uv2 = filledUvs(faceCount, 1.0F, 1.0F);
        int[] uv3 = filledUvs(faceCount, 0.0F, 1.0F);
        return new SectionTriangleMesh(
                new SectionKey(54, 4, 55),
                positions,
                indices,
                blockStateIds,
                zeroBytes,
                directions,
                mapColors,
                zeroBytes,
                materialFlags,
                textureIds,
                uv0,
                uv1,
                uv2,
                uv3,
                zeroBytes,
                alphaCutoutFlags
        );
    }

    private static int[] filledUvs(int count, float u, float v) {
        int[] uvs = new int[count];
        Arrays.fill(uvs, top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(u, v));
        return uvs;
    }

    private static void assertShaderUsesGeometryLocalFaceLookup(String shaderPath) {
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("return secondGeometryFaceOffset + min(rawFaceIndex, secondGeometryFaceCount - 1u);"),
                    shaderPath + " must add the second geometry offset to the geometry-local primitive face index"
            );
            require(
                    !source.contains("rawFaceIndex >= secondGeometryFaceOffset"),
                    shaderPath + " must not subtract material-table offsets from geometry-local primitive ids"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for geometry-local face lookup guard: " + shaderPath, ex);
        }
    }

    private static void keepsEmissiveFluidsOutOfWaterTintFallback() {
        String shaderPath = "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit";
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("} else if (textureId == 0u) {"),
                    "closest-hit shader must only use fluid fallback color when material lookup has no texture or map color"
            );
            require(
                    !source.contains("fluidAmount > 0u && lightEmission == 0u"),
                    "non-emissive fluid surfaces must not be hard-coded to water blue"
            );
            require(
                    !source.contains("return vec3(0.12, 0.42, 0.95);"),
                    "missing liquid material data must fail into neutral block fallback, not a hard-coded water tint"
            );
            require(
                    !source.contains("baseColor = max(baseColor, vec3(0.95, 0.32, 0.04));"),
                    "emissive fluids such as lava must come from their material color, not a hard-coded lava floor"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for emissive fluid tint guard", ex);
        }
    }

    private static void keepsTranslucentLiquidClosestHitDataDriven() {
        String shaderPath = "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit";
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("bool liquid = (materialFlags & FLAG_LIQUID) != 0u && fluidAmount > 0u;"),
                    "closest-hit shader must classify liquid faces from packed material flags and fluid amount"
            );
            require(
                    source.contains("float textureAlpha = 1.0;"),
                    "closest-hit shader must retain sampled texture alpha for translucent fluid composition"
            );
            require(
                    source.contains("textureAlpha = texel.a;"),
                    "closest-hit shader must read atlas alpha instead of discarding translucent fluid data"
            );
            require(
                    source.contains("if (liquid && textureId != 0u && mapRgb != 0u && lightEmission == 0u)"),
                    "closest-hit shader must preserve captured non-emissive fluid tint even when the CPU material path marks it tinted"
            );
            require(
                    source.contains("float liquidTextureDetail(vec3 textureColor)")
                            && source.contains("baseColor = liquidTint * liquidTextureDetail(baseColor);"),
                    "closest-hit shader must keep captured Minecraft fluid tint as chroma and use texture luminance only as bounded ripple detail"
            );
            require(
                    !source.contains("mix(vec3(0.72), baseColor"),
                    "closest-hit shader must not gray-wash neutral vanilla water sprites before applying fluid tint"
            );
            require(
                    !source.contains("vec3(0.12, 0.42, 0.95)")
                            && !source.contains("vec3(0.95, 0.32, 0.04)"),
                    "fluid closest-hit shading must not encode water/lava-specific hard-coded colors"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for translucent-liquid guard", ex);
        }
    }

    private static void keepsShaderTextureSamplingInSpriteLocalHalfOpenDomain() {
        assertShaderSamplesSpriteLocalHalfOpenDomain("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit");
        assertShaderSamplesSpriteLocalHalfOpenDomain("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rahit");
    }

    private static void assertShaderSamplesSpriteLocalHalfOpenDomain(String shaderPath) {
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("clamp(uv, vec2(0.0), vec2(0.99999994))"),
                    "shader texture sampling must treat sprite-local UVs as half-open: " + shaderPath
            );
            require(
                    !source.contains("clamp(uv, vec2(0.0), vec2(1.0))"),
                    "shader texture sampling must not clamp exact sprite edge UVs onto the final texel: " + shaderPath
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for sprite-local sampling guard: " + shaderPath, ex);
        }
    }

    private static void keepsRenderReplacementOutsideVanillaLoadingReleasePath() {
        String gameRendererMixin = "src/main/java/top/ceroxe/mcvulkanrt/mixin/GameRendererMixin.java";
        String levelExtractorMixin = "src/main/java/top/ceroxe/mcvulkanrt/mixin/LevelExtractorMixin.java";
        String levelRendererMixin = "src/main/java/top/ceroxe/mcvulkanrt/mixin/LevelRendererMixin.java";
        try {
            String gameRendererSource = Files.readString(Path.of(gameRendererMixin));
            require(
                    !gameRendererSource.contains("cancellable = true")
                            && !gameRendererSource.contains("callbackInfo.cancel()")
                            && !gameRendererSource.contains("RenderObservationHooks.tryReplaceLevelRender"),
                    "RT replacement must not cancel GameRenderer.render/renderLevel because that also drops hand, screen effects, GUI, and debug FPS overlays"
            );

            String levelExtractorSource = Files.readString(Path.of(levelExtractorMixin));
            int extractorMethod = levelExtractorSource.indexOf("private void mcvulkanrt$beginDynamicFrameCollection");
            int extractorBegin = levelExtractorSource.indexOf(
                    "RenderObservationHooks.dynamicFrameCollectionStart();",
                    extractorMethod
            );
            require(
                    extractorMethod >= 0 && extractorBegin > extractorMethod,
                    "dynamic frame collection must start at LevelExtractor HEAD before vanilla entity and particle states are created"
            );

            String levelRendererSource = Files.readString(Path.of(levelRendererMixin));
            int method = levelRendererSource.indexOf("private void mcvulkanrt$beforeRender");
            int sky = levelRendererSource.indexOf("RenderObservationHooks.skyRenderState", method);
            int environment = levelRendererSource.indexOf("RenderObservationHooks.environmentRenderState", method);
            int featureMethod = levelRendererSource.indexOf("private void mcvulkanrt$afterAuthoritativeFeatureSubmission");
            int dynamicCollectionEnd = levelRendererSource.indexOf(
                    "RenderObservationHooks.dynamicFrameCollectionEnd()",
                    featureMethod
            );
            int prepareTerrain = levelRendererSource.indexOf("RenderObservationHooks.prepareRtTerrainFrame", featureMethod);
            int sectionCompilePumpMethod = levelRendererSource.indexOf("private void mcvulkanrt$afterVanillaSectionCompilation");
            int sectionCompilePump = levelRendererSource.indexOf(
                    "RenderObservationHooks.pumpRtBootstrap",
                    sectionCompilePumpMethod
            );
            int afterRenderMethod = levelRendererSource.indexOf("private void mcvulkanrt$afterRender");
            int tryReplace = levelRendererSource.indexOf("RenderObservationHooks.tryReplaceLevelRender", afterRenderMethod);
            int worldGraphRedirect = levelRendererSource.indexOf(
                    "private void mcvulkanrt$executeVanillaWorldFrameGraphOrPresentRt"
            );
            int graphPresent = levelRendererSource.indexOf(
                    "RenderObservationHooks.tryReplaceLevelRenderBeforeVanillaWorldFrameGraph",
                    worldGraphRedirect
            );
            int graphExecute = levelRendererSource.indexOf("frameGraph.execute(resourceAllocator, inspector)", worldGraphRedirect);
            int fastTail = featureMethod;
            int fastTailPresent = levelRendererSource.indexOf(
                    "RenderObservationHooks.tryReplaceLevelRenderBeforeVanillaWorldFrameGraph",
                    fastTail
            );
            int fastTailDrain = levelRendererSource.indexOf(
                    "VanillaFeatureSubmissionBoundary.complete(true, submitNodeStorage)",
                    fastTail
            );
            int fastTailCompile = levelRendererSource.indexOf(
                    "mcvulkanrt$compileSections(cameraRenderState)",
                    fastTail
            );
            int fastTailSourcePump = levelRendererSource.indexOf(
                    "RenderObservationHooks.pumpRtBootstrap()",
                    fastTailCompile
            );
            int fastTailPop = levelRendererSource.indexOf("modelViewStack.popMatrix()", fastTail);
            int fastTailCancel = levelRendererSource.indexOf("callbackInfo.cancel()", fastTail);
            int fastTailEnd = levelRendererSource.indexOf("\n    @Inject(", fastTail + 1);
            String fastTailSource = fastTailEnd < 0
                    ? levelRendererSource.substring(fastTail)
                    : levelRendererSource.substring(fastTail, fastTailEnd);
            require(
                    method >= 0
                            && !levelRendererSource.substring(method, sky).contains(
                                    "RenderObservationHooks.dynamicFrameCollectionStart();"
                            )
                            && sky > method
                            && environment > sky
                            && featureMethod > environment
                            && dynamicCollectionEnd > featureMethod
                            && prepareTerrain > featureMethod
                            && sectionCompilePumpMethod > prepareTerrain
                            && sectionCompilePump > sectionCompilePumpMethod
                            && afterRenderMethod > sectionCompilePump
                            && tryReplace > afterRenderMethod
                            && worldGraphRedirect > sectionCompilePumpMethod
                            && graphPresent > worldGraphRedirect
                            && graphExecute > graphPresent
                            && fastTailPresent > fastTail
                            && fastTailCompile > fastTailPresent
                            && fastTailSourcePump > fastTailCompile
                            && fastTailDrain > fastTailPresent
                            && fastTailDrain > fastTailSourcePump
                            && fastTailPop > fastTailDrain
                            && countOccurrences(fastTailSource, "mcvulkanrt$compileSections(cameraRenderState)") == 1
                            && !fastTailSource.contains("sectionOcclusionGraph.update(")
                            && !fastTailSource.contains("playerReady.run()")
                            && fastTailCancel > fastTailPop
                            && !levelRendererSource.contains("mcvulkanrt$runRtOwnedFastTail")
                            && countOccurrences(levelRendererSource, "RenderObservationHooks.pumpRtBootstrap") == 2
                            && !fastTailSource.contains("uploadTerrainBuffersToGpu();")
                            && !levelRendererSource.contains("runVanillaPlayerCompiledSectionCallback"),
                    "RT fast-tail must run only Minecraft's immutable-region compile scheduler, then skip frame graph, terrain upload, occlusion, and second presentation ownership"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read render replacement source guards", ex);
        }
    }

    private static int countOccurrences(String source, String needle) {
        int count = 0;
        int offset = 0;
        while ((offset = source.indexOf(needle, offset)) >= 0) {
            count++;
            offset += needle.length();
        }
        return count;
    }

    private static void keepsMaskedEmittersOutOfFullWhiteEmissivePath() {
        String shaderPath = "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit";
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("TEXTURE_INFO_ALPHA_CUTOUT_BIT"),
                    "closest-hit shader must know whether the material was routed through alpha-cutout any-hit"
            );
            require(
                    !source.contains("bool maskedEmitter = alphaCutout && emissive > 0.0 && !liquid;"),
                    "alpha-cutout emitters such as fire must not be routed through a separate non-vanilla self-light branch"
            );
            require(
                    source.contains("blockLight = max(blockLight, uint(round(clamp(emissive, 0.0, 1.0) * 15.0)));"),
                    "emissive blocks must raise vanilla block-light coordinates before sampling the lightmap"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for masked-emitter guard", ex);
        }
    }

    private static void bakesVanillaLightmapLutFromOriginalShaderFormula() {
        VanillaLightmapState state = new VanillaLightmapState(
                7L,
                0.82F,
                1.37F,
                0.35F,
                0.06F,
                0.18F,
                0.42F,
                1.0F,
                0.62F,
                0.34F,
                0.76F,
                0.83F,
                0.95F,
                0.045F,
                0.047F,
                0.050F,
                0.70F,
                0.86F,
                1.0F
        );
        VanillaLightmapLut lut = VanillaLightmapLut.bake(state);

        int[] samples = {0, 1, 2, 7, 15};
        for (int sky : samples) {
            for (int block : samples) {
                int expected = expectedOriginalLightmapShaderRgba8(state, sky, block);
                int actual = lut.packedRgba8(sky, block);
                require(
                        actual == expected,
                        "vanilla lightmap LUT mismatch at sky=" + sky
                                + ", block=" + block
                                + ": expected=" + RtFrameSnapshot.hex(expected)
                                + ", actual=" + RtFrameSnapshot.hex(actual)
                );
            }
        }
        require(
                lut.packedRgba8(-10, 99) == lut.packedRgba8(0, 15),
                "lightmap LUT sampling must clamp packed light nibbles"
        );
    }

    private static void keepsClosestHitShaderOnVanillaLightmapOnly() {
        String shaderPath = "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit";
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("uvec4 lightmapPackedRgba[64];"),
                    "closest-hit shader must read the CPU-baked vanilla 16x16 lightmap table"
            );
            require(
                    source.contains("uint tableIndex = min(skyLight, 15u) * 16u + min(blockLight, 15u);"),
                    "closest-hit shader must address lightmap rows by vanilla sky and block nibbles"
            );
            require(
                    source.contains("shadeWithVanillaLightmap"),
                    "closest-hit shader must use the vanilla lightmap shading entry point"
            );
            require(
                    source.contains("uvec4 vertexLighting = faceRecords.faces[faceRecordIndex + 2u];"),
                    "closest-hit shader must read per-vertex vanilla lighting from the third face record"
            );
            require(
                    source.contains("shadeWithVanillaVertexLighting"),
                    "closest-hit shader must shade terrain through barycentric per-vertex vanilla lighting"
            );
            require(
                    source.contains("vanillaLightmapColorSmooth"),
                    "closest-hit shader must emulate vanilla smooth lightmap interpolation instead of nibble-only lookup"
            );
            require(
                    source.contains("uint faceRecordIndex = (section.x + faceIndex) * 3u;"),
                    "closest-hit shader face record stride must match the three-uvec4 material table"
            );
            require(
                    !source.contains("brightnessFloor"),
                    "closest-hit shader must not keep non-vanilla brightness floors"
            );
            require(
                    !source.contains("sceneSkyLightColor()"),
                    "closest-hit shader must not synthesize a separate RT sky-light color"
            );
            require(
                    !source.contains("lighting += lightColor"),
                    "terrain closest-hit shading must not add RT local lights on top of vanilla packed light"
            );
            require(
                    !source.contains("dot(normal, -primaryDirection)"),
                    "terrain closest-hit shading must not add RT directional light on top of vanilla packed light"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for vanilla lightmap guard", ex);
        }
    }

    private static void appliesCameraFluidMediumInRaygen() {
        String shaderPath = "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen";
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("const uint CAMERA_MEDIUM_NONE = 0u;"),
                    "raygen shader must reserve frameInfo.w for camera medium presence"
            );
            require(
                    source.contains("uintBitsToFloat(frame.reserved.y)"),
                    "raygen shader must read camera medium density from the stable reserved uniform slot"
            );
            require(
                    source.contains("out float dynamicHitT"),
                    "raygen shader must carry dynamic-object hit distance into camera medium fog"
            );
            require(
                    source.contains("terrainPayload.rgb = applyCameraMediumFog(terrainPayload.rgb, mediumTravelDistance);"),
                    "raygen shader must apply camera medium fog after terrain/dynamic composition"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for camera fluid medium guard", ex);
        }
    }

    private static void intersectsWeatherColumnsAsCameraFacingBillboards() {
        String shaderPath = "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen";
        try {
            String source = Files.readString(Path.of(shaderPath));
            require(
                    source.contains("vec2 normal = radial / radialLength;"),
                    "weather columns must intersect the camera-facing billboard plane by its radial normal"
            );
            require(
                    source.contains("hitT = dot(relativeCenter, normal) / denominator;"),
                    "weather column ray distance must be solved against the billboard normal plane"
            );
            require(
                    source.contains("float along = dot(point.xz - center, side);"),
                    "weather column width clipping must use the tangential side vector"
            );
            require(
                    !source.contains("hitT = dot(relativeCenter, side) / denominator;"),
                    "weather columns must not solve hit distance against the tangential side axis"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read shader source for weather column billboard guard", ex);
        }
    }

    private static void boundsDynamicShaderLoopsByUploadedCounts() {
        assertShaderUsesEffectiveLoopBound(
                Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen"),
                "localLightCount",
                "MAX_DYNAMIC_LIGHTS"
        );
        assertShaderUsesEffectiveLoopBound(
                Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen"),
                "primitiveCount",
                "MAX_DYNAMIC_PRIMITIVES"
        );
        assertShaderUsesIndexedParticleLoopBound(
                Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen")
        );
        assertShaderUsesEffectiveLoopBound(
                Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen"),
                "beamCount",
                "MAX_DYNAMIC_BEAMS"
        );
        assertShaderUsesEffectiveLoopBound(
                Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen"),
                "weatherCount",
                "MAX_WEATHER_COLUMNS"
        );
        assertShaderUsesEffectiveLoopBound(
                Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rmiss"),
                "celestialCount",
                "MAX_CELESTIAL_BODIES"
        );
    }

    private static void assertShaderUsesEffectiveLoopBound(
            Path shaderPath,
            String effectiveCount,
            String fixedCapacity
    ) {
        try {
            String shader = Files.readString(shaderPath);
            require(
                    shader.contains("index < " + effectiveCount),
                    shaderPath + " must stop dynamic work at the uploaded effective count"
            );
            require(
                    !shader.contains("index < " + fixedCapacity),
                    shaderPath + " must not execute fixed-capacity dynamic loops per pixel"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read dynamic shader loop source: " + shaderPath, ex);
        }
    }

    private static void assertShaderUsesIndexedParticleLoopBound(Path shaderPath) {
        try {
            String shader = Files.readString(shaderPath);
            require(
                    shader.contains("uint particleCount = min(dynamicScene.counts.y, MAX_DYNAMIC_PARTICLES);")
                            && shader.contains("particleCandidateCount = fullParticleScan ? particleCount : particleTileRange.y;")
                            && shader.contains("candidate < particleCandidateCount")
                            && shader.contains("if (index >= particleCount)"),
                    shaderPath + " must bound tile candidates and validate every indirection against the uploaded count"
            );
            require(
                    !shader.contains("index < MAX_DYNAMIC_PARTICLES"),
                    shaderPath + " must not execute the fixed particle capacity per pixel"
            );
        } catch (IOException ex) {
            throw new AssertionError("failed to read indexed particle loop source: " + shaderPath, ex);
        }
    }

    private static void tracksMaterialSnapshotSignatureWithoutRetainingUploadedPayload() {
        RtSceneMaterialTable.SectionMaterial material = new RtSceneMaterialTable.SectionMaterial(singlePackedFaceRecord(
                77,
                8 | (2 << 8) | (4 << 16)
                        | (top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE << 24),
                0x224466,
                0,
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F)
        ));

        RtSceneMaterialTable.Snapshot first =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material), 41L);
        RtSceneMaterialTable.Snapshot sameContentNewRevision =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material), 42L);
        RtSceneMaterialTable.SectionMaterial changedMaterial = new RtSceneMaterialTable.SectionMaterial(singlePackedFaceRecord(
                78,
                8 | (2 << 8) | (4 << 16)
                        | (top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE << 24),
                0x224466,
                0,
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F)
        ));
        RtSceneMaterialTable.SnapshotSignature firstSignature = first.signature();
        RtSceneMaterialTable.SnapshotSignature duplicateSignature =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material), 41L).signature();
        RtSceneMaterialTable.SnapshotSignature sameContentNewRevisionSignature = sameContentNewRevision.signature();
        RtSceneMaterialTable.SnapshotSignature changedContentSignature =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(changedMaterial), 42L).signature();

        require(first.revision() == 41L, "material snapshot should carry the source BLAS revision");
        require(firstSignature.equals(duplicateSignature), "same revision and content should deduplicate material upload");
        require(firstSignature.equals(sameContentNewRevisionSignature),
                "unchanged material contents must not reupload only because TLAS revision advanced");
        require(!firstSignature.equals(changedContentSignature),
                "changed material contents must still trigger a fresh material upload");
        require(firstSignature.sectionCount() == 1, "material signature section count mismatch");
        require(firstSignature.faceCount() == 1, "material signature face count mismatch");
        require(firstSignature.fallbackColorFaceCount() == 1, "fallback-color face count mismatch");
        require(firstSignature.fluidFaceCount() == 1, "fluid face count mismatch");
        require(firstSignature.emissiveFaceCount() == 1, "emissive face count mismatch");
        require(firstSignature.textureRecords() >= 1, "material signature should include texture catalog records");
        require(firstSignature.texturePixels() >= 1, "material signature should include texture catalog pixels");
        require(firstSignature.textureRevision() == first.textureSnapshot().revision(),
                "material signature should include the texture catalog revision");
    }

    private static void uploadsAnimatedTextureRevisionWithoutTerrainMaterialChurn() {
        try (RtTextureCatalog.TestTextureScope ignored = RtTextureCatalog.installAnimatedTestTexturesForSelfTest(List.of(
                new RtTextureCatalog.TestAnimatedTexture(
                        "mcvulkanrt:selftest/material_only_water",
                        1,
                        1,
                        List.of(
                                new int[]{rgba8(16, 64, 180, 192)},
                                new int[]{rgba8(32, 96, 220, 192)}
                        ),
                        1
                )
        ))) {
            RtSceneMaterialTable.SectionMaterial material = new RtSceneMaterialTable.SectionMaterial(singlePackedFaceRecord(
                    77,
                    8 | (3 << 8) | (0 << 16)
                            | (top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE << 24),
                    0x3366CC,
                    0,
                    top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                    top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                    top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                    top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F)
            ));
            RtSceneMaterialTable.Snapshot before =
                    RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material), 210L, 0xCAFE);

            RtTextureCatalog.AnimationUpdate update = RtTextureCatalog.advanceAnimations();
            RtSceneMaterialTable.Snapshot after = before.withCurrentTextureSnapshot();
            RtSceneMaterialTable.MaterialUploadDiff diff = after.uploadDiffFrom(before, false);

            require(update.changedTextures() == 1,
                    "animated material-only self-test must advance exactly one texture frame");
            require(after.textureSnapshot().revision() > before.textureSnapshot().revision(),
                    "material-only texture refresh must carry the new catalog revision");
            require(diff.dirtySectionRecords() == 0L,
                    "animated texture refresh must not dirty section material records");
            require(diff.dirtyFaceRecords() == 0L,
                    "animated texture refresh must not dirty face material records");
            require(diff.dirtyTexturePixels() > 0L,
                    "animated texture refresh must dirty texture pixels");
            require(!diff.fullUpload(),
                    "animated texture refresh should stay on the incremental upload path");
            require(after.sectionCount() == before.sectionCount()
                            && after.faceCount() == before.faceCount()
                            && after.instanceLayoutHash() == before.instanceLayoutHash(),
                    "animated texture refresh must preserve stable material slots and TLAS instance layout");
        }
    }

    private static void separatesMaterialUploadSignatureFromTlasInstanceLayout() {
        RtSceneMaterialTable.SectionMaterial material = new RtSceneMaterialTable.SectionMaterial(singlePackedFaceRecord(
                77,
                8 | (2 << 8) | (4 << 16)
                        | (top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE << 24),
                0x224466,
                0,
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F)
        ));
        List<RtSceneMaterialTable.SectionMaterial> identicalMaterials = List.of(material, material);

        RtSceneMaterialTable.Snapshot stableLayoutFirstRevision =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(identicalMaterials, 100L, 0x1357);
        RtSceneMaterialTable.Snapshot stableLayoutNextRevision =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(identicalMaterials, 101L, 0x1357);
        RtSceneMaterialTable.Snapshot reorderedInstanceLayout =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(identicalMaterials, 102L, 0x2468);

        require(stableLayoutFirstRevision.signature().equals(stableLayoutNextRevision.signature()),
                "unchanged instance layout must not reupload material data only because TLAS revision advanced");
        require(stableLayoutFirstRevision.signature().equals(reorderedInstanceLayout.signature()),
                "TLAS instance identity/order must not reupload unchanged material buffers");
        require(stableLayoutFirstRevision.instanceLayoutHash() == 0x1357,
                "material snapshot should retain TLAS layout identity outside the upload signature");
        require(reorderedInstanceLayout.instanceLayoutHash() == 0x2468,
                "material snapshot should retain the updated TLAS layout identity outside the upload signature");
        require(stableLayoutFirstRevision.equals(reorderedInstanceLayout),
                "material snapshots with identical GPU buffer contents must compare equal across TLAS-only layout changes");
    }

    private static void exposesStreamingSectionMaterialsWithoutPackedRecordRoundTrip() {
        RtSceneMaterialTable.SectionMaterial material = new RtSceneMaterialTable.SectionMaterial(singlePackedFaceRecord(
                77,
                8 | (2 << 8) | (4 << 16)
                        | (top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE << 24),
                0x224466,
                0,
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 0.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(1.0F, 1.0F),
                top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog.packUv16(0.0F, 1.0F)
        ));
        RtSceneMaterialTable.Snapshot streamingSnapshot =
                RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material), 200L, 0x1357);

        List<RtSceneMaterialTable.SectionMaterial> sectionMaterials = streamingSnapshot.sectionMaterials();
        require(sectionMaterials.size() == 1, "streaming material snapshot should expose one section material");
        require(sectionMaterials.get(0) == material,
                "streaming TLAS composition must reuse section materials without packed array round-trip");

        RuntimeException mutationFailure = expectFailure(() -> sectionMaterials.add(material));
        require(mutationFailure instanceof UnsupportedOperationException,
                "exposed streaming section materials must be immutable");
    }

    private static void keepsStableMaterialSlotsIncrementalAcrossSparseUpdates() {
        RtSceneMaterialTable.SectionMaterial stable = stressSectionMaterial(10, 4);
        RtSceneMaterialTable.SectionMaterial changed = stressSectionMaterial(20, 4);
        RtSceneMaterialTable.SectionMaterial changedNext = stressSectionMaterial(21, 4);
        RtSceneMaterialTable.Snapshot previous = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(stable, changed),
                new int[]{0, 32},
                36,
                1L,
                0x100
        );
        RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(stable, changedNext),
                new int[]{0, 32},
                36,
                2L,
                0x200
        );

        require(next.sectionRecords()[0] == 0, "stable material slot 0 must keep its first-face range");
        require(next.sectionRecords()[4] == 32, "stable material slot 1 must keep its sparse first-face range");
        RtSceneMaterialTable.MaterialUploadDiff diff = next.uploadDiffFrom(previous, false);
        require(diff.dirtySectionRecords() == 0L,
                "same face ranges must not rewrite section records when only face material changed");
        require(diff.dirtyFaceRecords() == 4L,
                "incremental material diff must stage only the changed sparse slot faces");
        require(diff.stagedBytes() == 4L * TEST_INTS_PER_FACE_RECORD * Integer.BYTES,
                "incremental material diff staged byte count mismatch");
        require(next.instanceLayoutHash() == 0x200,
                "stable material snapshot must still carry TLAS layout hash outside upload signature");
    }

    private static void keepsComposedMaterialSlotsIncrementalAcrossBaseAndFarFieldUpdates() {
        MaterialSlotAllocator<SectionKey> baseSlots = new MaterialSlotAllocator<>();
        MaterialSlotAllocator<SectionKey> farFieldSlots = new MaterialSlotAllocator<>();
        SectionKey baseKey = new SectionKey(1, 2, 3);
        SectionKey farFieldKey = new SectionKey(96, 2, 3);
        baseSlots.update(baseKey, stressSectionMaterial(100, 4));
        farFieldSlots.update(farFieldKey, stressSectionMaterial(200, 4));

        RtSceneMaterialTable.Snapshot previousBase = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                baseSlots.sectionMaterials(),
                baseSlots.firstFacesArray(),
                baseSlots.faceCapacity(),
                1L,
                0x100
        );
        RtSceneMaterialTable.Snapshot previousFarField = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                farFieldSlots.sectionMaterials(),
                farFieldSlots.firstFacesArray(),
                farFieldSlots.faceCapacity(),
                1L,
                0
        );
        baseSlots.consumeDirtySlots();
        farFieldSlots.consumeDirtySlots();
        RtSceneMaterialTable.Snapshot previousComposite = RtSceneMaterialTable.Snapshot.compose(
                previousBase,
                previousFarField,
                1L,
                0x100
        );

        baseSlots.update(baseKey, stressSectionMaterial(101, 4));
        farFieldSlots.update(farFieldKey, stressSectionMaterial(201, 4));
        RtSceneMaterialTable.Snapshot nextBase = RtSceneMaterialTable.Snapshot.fromMaterialSlotsIncremental(
                previousBase,
                baseSlots,
                2L,
                0x200
        );
        RtSceneMaterialTable.Snapshot nextFarField = RtSceneMaterialTable.Snapshot.fromMaterialSlotsIncremental(
                previousFarField,
                farFieldSlots,
                2L,
                0
        );
        RtSceneMaterialTable.Snapshot incrementalComposite = RtSceneMaterialTable.Snapshot.composeIncremental(
                previousComposite,
                previousBase,
                nextBase,
                previousFarField,
                nextFarField,
                2L,
                0x200
        );
        RtSceneMaterialTable.Snapshot fullComposite = RtSceneMaterialTable.Snapshot.compose(
                nextBase,
                nextFarField,
                2L,
                0x200
        );

        require(incrementalComposite.signature().equals(fullComposite.signature()),
                "incremental base and far-field composition must preserve the full upload signature");
        require(incrementalComposite.equals(fullComposite),
                "incremental base and far-field composition must preserve material buffer contents");
        RtSceneMaterialTable.MaterialUploadDiff diff = incrementalComposite.uploadDiffFrom(previousComposite, false);
        require(diff.dirtySectionRecords() == 0L,
                "same-capacity base and far-field material updates must not rewrite section records");
        require(diff.dirtyFaceRecords() == 8L,
                "composed material updates must stage exactly the changed base and far-field face runs");
        require(incrementalComposite.instanceLayoutHash() == 0x200,
                "composed material updates must retain the current TLAS instance layout outside material upload state");
    }

    private static void keepsDynamicMaterialSnapshotsIncrementalAcrossTransformOnlyFrames() {
        RtSceneMaterialTable.SectionMaterial stable = stressSectionMaterial(300, 4);
        RtSceneMaterialTable.SectionMaterial changed = stressSectionMaterial(400, 4);
        RtSceneMaterialTable.SectionMaterial changedNext = stressSectionMaterial(401, 4);
        RtSceneMaterialTable.Snapshot previous = RtSceneMaterialTable.Snapshot.fromSectionMaterials(
                List.of(stable, changed),
                10L,
                0x1000
        );
        RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromSectionMaterialsIncremental(
                previous,
                List.of(stable, changedNext),
                11L,
                0x2000
        );
        RtSceneMaterialTable.Snapshot fullSnapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(
                List.of(stable, changedNext),
                11L,
                0x2000
        );

        require(next.signature().equals(fullSnapshot.signature()),
                "dynamic incremental snapshots must preserve the full material upload signature");
        require(next.equals(fullSnapshot),
                "dynamic incremental snapshots must preserve full material buffer contents");
        RtSceneMaterialTable.MaterialUploadDiff diff = next.uploadDiffFrom(previous, false);
        require(diff.dirtySectionRecords() == 0L,
                "dynamic material-only updates must preserve sequential section records");
        require(diff.dirtyFaceRecords() == changedNext.faceCount(),
                "dynamic material-only updates must stage only the changed mesh material faces");
        require(next.instanceLayoutHash() == 0x2000,
                "dynamic transform-only TLAS layout changes must remain outside material upload state");
    }

    private static void dirtiesSameSlotFirstMaskedFaceTextureReplacement() {
        RtSceneMaterialTable.SectionMaterial initial = maskedSlotMaterial(41, 7, 11, 13);
        RtSceneMaterialTable.SectionMaterial replacement = maskedSlotMaterial(41, 17, 11, 13);
        MaterialSlotAllocator materialSlots = new MaterialSlotAllocator();
        SectionKey key = new SectionKey(12, 5, 9);
        int slot = materialSlots.update(key, initial);
        RtSceneMaterialTable.Snapshot previous = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                materialSlots.sectionMaterials(),
                materialSlots.firstFacesArray(),
                materialSlots.faceCapacity(),
                1L,
                0xBEEF
        );
        materialSlots.consumeDirtySlots();

        int replacementSlot = materialSlots.update(key, replacement);
        RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromMaterialSlotsIncremental(
                previous,
                materialSlots,
                2L,
                0xBEEF
        );
        RtSceneMaterialTable.Snapshot fullSnapshot = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                materialSlots.sectionMaterials(),
                materialSlots.firstFacesArray(),
                materialSlots.faceCapacity(),
                2L,
                0xBEEF
        );

        require(replacementSlot == slot, "same section must preserve its TLAS material slot across masked texture churn");
        require(next.signature().equals(fullSnapshot.signature()),
                "incremental material snapshots must preserve the full snapshot upload signature");
        require(next.sectionRecords()[slot * TEST_INTS_PER_SECTION_RECORD] == previous.sectionRecords()[slot * TEST_INTS_PER_SECTION_RECORD],
                "same-slot masked replacement must keep the sparse face range stable");
        int sectionRecord = slot * TEST_INTS_PER_SECTION_RECORD;
        int firstMaskedFaceRecord = (next.sectionRecords()[sectionRecord]
                + next.sectionRecords()[sectionRecord + 2]) * TEST_INTS_PER_FACE_RECORD;
        require((next.faceRecords()[firstMaskedFaceRecord + 3] & 0x3FFF_FFFF) == 17,
                "first alpha-cutout face texture id must be replaced in the sparse material table");
        RtSceneMaterialTable.MaterialUploadDiff diff = next.uploadDiffFrom(previous, false);
        require(diff.dirtySectionRecords() == 0L,
                "same-slot masked texture replacement must not churn section records");
        require(diff.dirtyFaceRecords() == replacement.faceCount(),
                "same-slot masked texture replacement must upload the full changed section face run");
        require(diff.stagedBytes() == (long) replacement.faceCount() * TEST_INTS_PER_FACE_RECORD * Integer.BYTES,
                "same-slot masked texture replacement staged byte count mismatch");
    }

    private static void materializesSparseFaceRecordsAtTheirAllocatedOffsets() {
        RtSceneMaterialTable.SectionMaterial first = maskedSlotMaterial(101, 7, 8, 9);
        RtSceneMaterialTable.SectionMaterial second = maskedSlotMaterial(202, 17, 18, 19);
        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(first, second),
                new int[]{0, 32},
                64,
                3L,
                0xFACE
        );

        int[] faceRecords = snapshot.faceRecords();
        int secondFaceOffset = 32 * TEST_INTS_PER_FACE_RECORD;
        require(faceRecords.length == 64 * TEST_INTS_PER_FACE_RECORD,
                "sparse material snapshot must materialize the complete face table capacity");
        require(faceRecords[3] == first.faceRecords()[3],
                "first sparse material must be written at its allocated face offset");
        require(faceRecords[secondFaceOffset + 3] == second.faceRecords()[3],
                "second sparse material must be written at its allocated face offset");
        require(faceRecords[first.faceCount() * TEST_INTS_PER_FACE_RECORD] == 0,
                "unused gap between sparse material slots must stay zeroed instead of receiving compacted face data");
        require(faceRecords[TEST_INTS_PER_FACE_RECORD + 3] != second.faceRecords()[3],
                "sparse face materialization must not compact later slots into the previous slot's tail");
    }

    private static void growsMaterialSlotsWithSlackForMcDynamicFaceChurn() {
        require(MaterialSlotAllocator.grownFaceCapacity(128, 64) == 128,
                "material slot growth must preserve existing slack while the new face range fits");
        require(MaterialSlotAllocator.grownFaceCapacity(128, 129) == 192,
                "material slot growth should use 1.5x slack instead of exact-fit reallocations");
        require(MaterialSlotAllocator.grownFaceCapacity(192, 193) == 320,
                "material slot growth should remain aligned for scatter-friendly face tables");
        int largeGrowth = MaterialSlotAllocator.grownFaceCapacity(320, 1025);
        require(largeGrowth >= 1025 && largeGrowth % 64 == 0,
                "large material slot growth must cover the requested faces and stay aligned");

        RuntimeException zeroCurrent =
                expectFailure(() -> MaterialSlotAllocator.grownFaceCapacity(0, 1));
        require(zeroCurrent instanceof IllegalArgumentException,
                "zero material slot capacity should be rejected at the source");
        RuntimeException zeroRequired =
                expectFailure(() -> MaterialSlotAllocator.grownFaceCapacity(128, 0));
        require(zeroRequired instanceof IllegalArgumentException,
                "zero required material faces should be rejected at the source");
        RuntimeException overflow = expectFailure(() -> MaterialSlotAllocator.grownFaceCapacity(
                Integer.MAX_VALUE - 1,
                Integer.MAX_VALUE
        ));
        require(overflow instanceof IllegalArgumentException,
                "material slot growth overflow must fail before corrupting face offsets");

        MaterialSlotAllocator.FaceRangeAllocator faceRanges =
                new MaterialSlotAllocator.FaceRangeAllocator();
        MaterialSlotAllocator.FaceRange first = faceRanges.allocate(128);
        MaterialSlotAllocator.FaceRange second = faceRanges.allocate(128);
        require(first.firstFace() == 0 && second.firstFace() == 128,
                "material face allocator must append stable ranges in first-use order");
        faceRanges.release(first);
        MaterialSlotAllocator.FaceRange reusedPrefix = faceRanges.allocate(64);
        require(reusedPrefix.firstFace() == 0 && reusedPrefix.capacity() == 64,
                "material face allocator must reuse free ranges instead of appending");
        MaterialSlotAllocator.FaceRange grownInPlace = faceRanges.grow(reusedPrefix, 128);
        require(grownInPlace.firstFace() == 0 && grownInPlace.capacity() == 128,
                "material face allocator must grow in-place into an adjacent free range");
        faceRanges.release(grownInPlace);
        faceRanges.release(second);
        require(faceRanges.freeRangeCount() == 1 && faceRanges.freeFaceCapacity() == 256,
                "released material face ranges must coalesce for later MC churn reuse");
        MaterialSlotAllocator.FaceRange bestFit = faceRanges.allocate(192);
        require(bestFit.firstFace() == 0 && bestFit.capacity() == 192,
                "material face allocator must best-fit a coalesced free range before tail growth");

        MaterialSlotAllocator materialSlots =
                new MaterialSlotAllocator();
        SectionKey firstKey = new SectionKey(0, 0, 0);
        SectionKey secondKey = new SectionKey(1, 0, 0);
        SectionKey recycledKey = new SectionKey(2, 0, 0);
        int firstSlot = materialSlots.update(firstKey, stressSectionMaterial(10, 64));
        int secondSlot = materialSlots.update(secondKey, stressSectionMaterial(11, 64));
        require(firstSlot == 0 && secondSlot == 1, "material slots must allocate stable TLAS custom indices");
        materialSlots.release(firstKey);
        require(materialSlots.freeSlotCount() == 1 && materialSlots.slotCount() == 2,
                "non-tail section removal must leave a reusable tombstoned material slot");
        int recycledSlot = materialSlots.update(recycledKey, stressSectionMaterial(12, 96));
        require(recycledSlot == firstSlot,
                "new sections must reuse tombstoned material slots instead of growing the section table");
        require(materialSlots.reusedSlotAllocations() == 1L,
                "material slot reuse telemetry must catch free-list regressions");
        materialSlots.release(secondKey);
        require(materialSlots.slotCount() == 1 && materialSlots.freeSlotCount() == 0,
                "tail free slots must be trimmed without shifting active material slots");
    }

    private static void meetsThousandFpsMcDynamicMaterialSlotChurnStressGate() {
        final int sectionSlots = 4096;
        final int minFacesPerSection = 40;
        final int maxFacesPerSection = 192;
        final int frames = 1000;
        final int warmupFrames = 256;
        final int mutationsPerFrame = 64;
        final int recycledSectionsPerFrame = 16;
        final long minimumFps = 1000L;

        MaterialSlotAllocator materialSlots =
                new MaterialSlotAllocator();
        SectionKey[] activeKeys = new SectionKey[sectionSlots];
        for (int index = 0; index < sectionSlots; index++) {
            SectionKey key = stressSectionKey(index);
            activeKeys[index] = key;
            materialSlots.update(key, stressSectionMaterial(index, maxFacesPerSection));
        }

        SectionKey warmupReplacement = stressSectionKey(1_000_000);
        materialSlots.release(activeKeys[0]);
        activeKeys[0] = warmupReplacement;
        materialSlots.update(warmupReplacement, stressSectionMaterial(1_000_000, maxFacesPerSection));

        RtSceneMaterialTable.Snapshot previous = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                materialSlots.sectionMaterials(),
                materialSlots.firstFacesArray(),
                materialSlots.faceCapacity(),
                1L,
                stressMaterialSlotLayoutHash(materialSlots, activeKeys)
        );
        materialSlots.consumeDirtySlots();
        RtSceneMaterialTable.MaterialBufferUploadPlan initialUploadPlan =
                RtSceneMaterialTable.materialBufferUploadPlan(
                        RtSceneMaterialTable.Snapshot.empty(),
                        previous,
                        0L,
                        0L,
                        0L,
                        0L
                );
        long currentSectionBufferBytes = initialUploadPlan.requiredSectionBytes();
        long currentFaceBufferBytes = initialUploadPlan.requiredFaceBytes();
        long currentTextureRecordBufferBytes = initialUploadPlan.requiredTextureRecordBytes();
        long currentTexturePixelBufferBytes = initialUploadPlan.requiredTexturePixelBytes();

        int[] touchedFrames = new int[materialSlots.slotCount() + recycledSectionsPerFrame + 8];
        int[] touchedFaces = new int[touchedFrames.length];
        Arrays.fill(touchedFrames, -1);
        long totalDirtySectionRecords = 0L;
        long totalDirtyFaces = 0L;
        long expectedDirtyFaces = 0L;
        long totalStagedBytes = 0L;
        long maxFrameStagedBytes = 0L;
        long materialBufferChanges = 0L;
        long copiedPreviousBytes = 0L;
        long unexpectedFullUploads = 0L;
        long inPlaceUploads = 0L;
        int nextSectionId = 1_000_001;
        long start = 0L;
        for (int iteration = 0; iteration < warmupFrames + frames; iteration++) {
            int frame = iteration;
            boolean measured = iteration >= warmupFrames;
            for (int mutation = 0; mutation < mutationsPerFrame; mutation++) {
                int activeIndex = Math.floorMod(frame * 97 + mutation * 53, sectionSlots);
                int faces = stressMcDynamicFaceCount(
                        frame,
                        activeIndex,
                        mutation,
                        minFacesPerSection,
                        maxFacesPerSection
                );
                int slot = materialSlots.update(
                        activeKeys[activeIndex],
                        stressSectionMaterial(200_000 + frame * mutationsPerFrame + mutation, faces)
                );
                long dirtyFaces = markTouchedMaterialSlot(frame, slot, faces, touchedFrames, touchedFaces);
                if (measured) {
                    expectedDirtyFaces += dirtyFaces;
                }
            }
            for (int recycle = 0; recycle < recycledSectionsPerFrame; recycle++) {
                int activeIndex = Math.floorMod(frame * 211 + recycle * 67 + sectionSlots / 2, sectionSlots);
                materialSlots.release(activeKeys[activeIndex]);
                SectionKey replacement = stressSectionKey(nextSectionId++);
                activeKeys[activeIndex] = replacement;
                int faces = stressMcDynamicFaceCount(
                        frame,
                        activeIndex,
                        recycle + 10_000,
                        minFacesPerSection,
                        maxFacesPerSection
                );
                int slot = materialSlots.update(
                        replacement,
                        stressSectionMaterial(400_000 + frame * recycledSectionsPerFrame + recycle, faces)
                );
                if (slot >= touchedFrames.length) {
                    throw new AssertionError("material slot table grew past the stress gate guard: slot=" + slot
                            + ", slots=" + materialSlots.slotCount());
                }
                long dirtyFaces = markTouchedMaterialSlot(frame, slot, faces, touchedFrames, touchedFaces);
                if (measured) {
                    expectedDirtyFaces += dirtyFaces;
                }
            }

            RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromMaterialSlotsIncremental(
                    previous,
                    materialSlots,
                    frame + 2L,
                    stressMaterialSlotLayoutHash(materialSlots, activeKeys)
            );
            RtSceneMaterialTable.MaterialUploadDiff diff = next.uploadDiffFrom(previous, false);
            RtSceneMaterialTable.MaterialBufferUploadPlan uploadPlan =
                    RtSceneMaterialTable.materialBufferUploadPlan(
                            previous,
                            next,
                            currentSectionBufferBytes,
                            currentFaceBufferBytes,
                            currentTextureRecordBufferBytes,
                            currentTexturePixelBufferBytes
                    );
            if (measured) {
                totalDirtySectionRecords += diff.dirtySectionRecords();
                totalDirtyFaces += diff.dirtyFaceRecords();
                totalStagedBytes += diff.stagedBytes();
                maxFrameStagedBytes = Math.max(maxFrameStagedBytes, diff.stagedBytes());
                copiedPreviousBytes += uploadPlan.copiedPreviousBytes();
                if (uploadPlan.materialBuffersChanged()) {
                    materialBufferChanges++;
                }
                if (uploadPlan.fullUpload()) {
                    unexpectedFullUploads++;
                }
                if (uploadPlan.inPlace()) {
                    inPlaceUploads++;
                }
            }
            if (uploadPlan.materialBuffersChanged()) {
                currentSectionBufferBytes = uploadPlan.requiredSectionBytes();
                currentFaceBufferBytes = uploadPlan.requiredFaceBytes();
                currentTextureRecordBufferBytes = uploadPlan.requiredTextureRecordBytes();
                currentTexturePixelBufferBytes = uploadPlan.requiredTexturePixelBytes();
            }
            previous = next;
            if (iteration == warmupFrames - 1) {
                start = System.nanoTime();
            }
        }
        long elapsedNanos = Math.max(System.nanoTime() - start, 1L);
        long simulatedFps = frames * 1_000_000_000L / elapsedNanos;
        long finalFullFrameBytes = checkedStressBytes(materialSlots.slotCount() * TEST_INTS_PER_SECTION_RECORD)
                + checkedStressBytes(materialSlots.faceCapacity() * TEST_INTS_PER_FACE_RECORD);
        long fullRewriteBytes = finalFullFrameBytes * frames;
        long changedSlotsPerFrameUpperBound = mutationsPerFrame + recycledSectionsPerFrame;
        long maxAllowedFrameBytes = changedSlotsPerFrameUpperBound
                * (maxFacesPerSection * TEST_INTS_PER_FACE_RECORD + TEST_INTS_PER_SECTION_RECORD)
                * Integer.BYTES;

        System.out.println(
                "McDynamicMaterialSlotChurnStressGate fps=" + simulatedFps
                        + ", frames=" + frames
                        + ", sectionSlots=" + sectionSlots
                        + ", materialSlots=" + materialSlots.slotCount()
                        + ", freeMaterialSlots=" + materialSlots.freeSlotCount()
                        + ", reusedMaterialSlots=" + materialSlots.reusedSlotAllocations()
                        + ", minFacesPerSection=" + minFacesPerSection
                        + ", maxFacesPerSection=" + maxFacesPerSection
                        + ", mutationsPerFrame=" + mutationsPerFrame
                        + ", recycledSectionsPerFrame=" + recycledSectionsPerFrame
                        + ", faceCapacity=" + materialSlots.faceCapacity()
                        + ", freeFaceRanges=" + materialSlots.freeFaceRangeCount()
                        + ", freeFaceCapacity=" + materialSlots.freeFaceCapacity()
                        + ", reusedFaceRanges=" + materialSlots.reusedFaceRangeAllocations()
                        + ", movedFaceRanges=" + materialSlots.movedFaceRangeAllocations()
                        + ", tailExtendedFaceRanges=" + materialSlots.tailExtendedFaceRangeAllocations()
                        + ", materialBufferChanges=" + materialBufferChanges
                        + ", copiedPreviousBytes=" + copiedPreviousBytes
                        + ", inPlaceUploads=" + inPlaceUploads
                        + ", totalDirtySectionRecords=" + totalDirtySectionRecords
                        + ", totalDirtyFaces=" + totalDirtyFaces
                        + ", totalStagedBytes=" + totalStagedBytes
                        + ", maxFrameStagedBytes=" + maxFrameStagedBytes
                        + ", finalFullFrameBytes=" + finalFullFrameBytes
                        + ", fullRewriteBytes=" + fullRewriteBytes
        );

        require(totalDirtyFaces == expectedDirtyFaces,
                "dynamic material slot churn dirty face count drifted: expected=" + expectedDirtyFaces
                        + ", actual=" + totalDirtyFaces);
        require(totalDirtySectionRecords <= (long) frames * changedSlotsPerFrameUpperBound,
                "dynamic material slot churn dirtied too many section records: dirtySectionRecords="
                        + totalDirtySectionRecords);
        require(maxFrameStagedBytes <= maxAllowedFrameBytes,
                "dynamic material slot churn staged a broad material update: maxFrameStagedBytes="
                        + maxFrameStagedBytes
                        + ", maxAllowedFrameBytes=" + maxAllowedFrameBytes);
        require(totalStagedBytes * 50L < fullRewriteBytes,
                "dynamic material slot churn regressed toward full material rewrites: totalStagedBytes="
                        + totalStagedBytes
                        + ", fullRewriteBytes=" + fullRewriteBytes);
        require(materialSlots.slotCount() == sectionSlots,
                "dynamic material slot churn must reuse slots instead of growing the section table: materialSlots="
                        + materialSlots.slotCount());
        require(materialSlots.activeSlotCount() == sectionSlots,
                "dynamic material slot churn lost active section slots: activeSlots=" + materialSlots.activeSlotCount());
        require(materialSlots.reusedSlotAllocations() * 100L >= (long) frames * recycledSectionsPerFrame * 95L,
                "dynamic material slot churn did not exercise slot reuse enough: reusedSlots="
                        + materialSlots.reusedSlotAllocations());
        require(materialSlots.reusedFaceRangeAllocations() > 0L,
                "dynamic material slot churn must reuse material face ranges");
        require(materialSlots.faceCapacity() <= sectionSlots * maxFacesPerSection + 1,
                "dynamic material slot churn grew face capacity beyond warmed MC bounds: faceCapacity="
                        + materialSlots.faceCapacity());
        require(unexpectedFullUploads == 0L,
                "dynamic material slot churn should never fall back to full material upload");
        require(materialBufferChanges == 0L,
                "dynamic material slot churn must stay in-place after warmup: materialBufferChanges="
                        + materialBufferChanges);
        require(inPlaceUploads == frames,
                "dynamic material slot churn must keep every measured upload in-place: inPlaceUploads="
                        + inPlaceUploads + ", frames=" + frames);
        require(copiedPreviousBytes == 0L,
                "dynamic material slot churn must not copy previous material buffers after warmup: copiedPreviousBytes="
                        + copiedPreviousBytes);
        require(simulatedFps >= minimumFps,
                "MC dynamic material slot churn stress gate below 1000fps: fps=" + simulatedFps
                        + ", frames=" + frames
                        + ", totalStagedBytes=" + totalStagedBytes
                        + ", maxFrameStagedBytes=" + maxFrameStagedBytes
                        + ", materialSlots=" + materialSlots.slotCount()
                        + ", faceCapacity=" + materialSlots.faceCapacity()
                        + ", reusedSlots=" + materialSlots.reusedSlotAllocations()
                        + ", reusedFaceRanges=" + materialSlots.reusedFaceRangeAllocations()
                        + ", materialBufferChanges=" + materialBufferChanges);
    }

    private static void meetsThousandFpsMaterialStreamingStressGate() {
        final int sectionSlots = 4096;
        final int facesPerSection = 64;
        final int frames = 1500;
        final int mutationsPerFrame = 16;
        final int dynamicTextureCount = 128;
        final int dynamicTextureSize = 16;
        final int textureMutationsPerFrame = 8;
        final long minimumFps = 1000L;
        final boolean profileStages = Boolean.getBoolean("mcvulkanrt.rt.materialStreaming.profile");

        List<RtTextureCatalog.TestTexture> textures = new java.util.ArrayList<>(dynamicTextureCount);
        for (int texture = 0; texture < dynamicTextureCount; texture++) {
            textures.add(new RtTextureCatalog.TestTexture(
                    "mcvulkanrt:selftest/material_stress_" + texture,
                    dynamicTextureSize,
                    dynamicTextureSize,
                    stressTexturePixels(texture, 0, dynamicTextureSize)
            ));
        }

        try (RtTextureCatalog.TestTextureScope textureScope =
                     RtTextureCatalog.installTestTexturesForSelfTest(textures)) {
            int[] textureIds = new int[dynamicTextureCount];
            for (int texture = 0; texture < dynamicTextureCount; texture++) {
                textureIds[texture] = textureScope.textureId("mcvulkanrt:selftest/material_stress_" + texture);
            }

            List<RtSceneMaterialTable.SectionMaterial> materials = new java.util.ArrayList<>(sectionSlots);
            int[] firstFaces = new int[sectionSlots];
            for (int slot = 0; slot < sectionSlots; slot++) {
                materials.add(stressSectionMaterial(slot, facesPerSection, textureIds));
                firstFaces[slot] = slot * facesPerSection;
            }
            int faceCapacity = sectionSlots * facesPerSection;
            RtSceneMaterialTable.Snapshot previous = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                    materials,
                    firstFaces,
                    faceCapacity,
                    1L,
                    1
            );
            RtSceneMaterialTable.MaterialBufferUploadPlan initialUploadPlan =
                    RtSceneMaterialTable.materialBufferUploadPlan(
                            RtSceneMaterialTable.Snapshot.empty(),
                            previous,
                            0L,
                            0L,
                            0L,
                            0L
                    );
            long currentSectionBufferBytes = initialUploadPlan.requiredSectionBytes();
            long currentFaceBufferBytes = initialUploadPlan.requiredFaceBytes();
            long currentTextureRecordBufferBytes = initialUploadPlan.requiredTextureRecordBytes();
            long currentTexturePixelBufferBytes = initialUploadPlan.requiredTexturePixelBytes();

            long totalDirtyFaces = 0L;
            long totalDirtyTexturePixels = 0L;
            long totalStagedBytes = 0L;
            long maxFrameStagedBytes = 0L;
            long copiedPreviousBytes = 0L;
            long materialBufferChanges = 0L;
            long unexpectedFullUploads = 0L;
            long inPlaceUploads = 0L;
            long sectionMutationNanos = 0L;
            long textureMutationNanos = 0L;
            long snapshotNanos = 0L;
            long diffNanos = 0L;
            long uploadPlanNanos = 0L;
            long start = System.nanoTime();
            for (int frame = 0; frame < frames; frame++) {
                long stageStart = profileStages ? System.nanoTime() : 0L;
                for (int mutation = 0; mutation < mutationsPerFrame; mutation++) {
                    int slot = Math.floorMod(frame * 97 + mutation * 131, sectionSlots);
                    materials.set(slot, stressSectionMaterial(
                            100_000 + frame * mutationsPerFrame + mutation,
                            facesPerSection,
                            textureIds
                    ));
                }
                if (profileStages) {
                    sectionMutationNanos += System.nanoTime() - stageStart;
                    stageStart = System.nanoTime();
                }
                for (int mutation = 0; mutation < textureMutationsPerFrame; mutation++) {
                    int texture = Math.floorMod(frame * 37 + mutation * 17, dynamicTextureCount);
                    textureScope.replaceTexturePixels(
                            textureIds[texture],
                            stressTexturePixels(texture, frame + 1, dynamicTextureSize)
                    );
                }
                if (profileStages) {
                    textureMutationNanos += System.nanoTime() - stageStart;
                    stageStart = System.nanoTime();
                }
                RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                        materials,
                        firstFaces,
                        faceCapacity,
                        frame + 2L,
                        frame + 2
                );
                if (profileStages) {
                    snapshotNanos += System.nanoTime() - stageStart;
                    stageStart = System.nanoTime();
                }
                RtSceneMaterialTable.MaterialUploadDiff diff = next.uploadDiffFrom(previous, false);
                if (profileStages) {
                    diffNanos += System.nanoTime() - stageStart;
                    stageStart = System.nanoTime();
                }
                RtSceneMaterialTable.MaterialBufferUploadPlan uploadPlan =
                        RtSceneMaterialTable.materialBufferUploadPlan(
                                previous,
                                next,
                                currentSectionBufferBytes,
                                currentFaceBufferBytes,
                                currentTextureRecordBufferBytes,
                                currentTexturePixelBufferBytes
                        );
                if (profileStages) {
                    uploadPlanNanos += System.nanoTime() - stageStart;
                }
                totalDirtyFaces += diff.dirtyFaceRecords();
                totalDirtyTexturePixels += diff.dirtyTexturePixels();
                totalStagedBytes += diff.stagedBytes();
                maxFrameStagedBytes = Math.max(maxFrameStagedBytes, diff.stagedBytes());
                copiedPreviousBytes += uploadPlan.copiedPreviousBytes();
                if (uploadPlan.materialBuffersChanged()) {
                    materialBufferChanges++;
                    currentSectionBufferBytes = uploadPlan.requiredSectionBytes();
                    currentFaceBufferBytes = uploadPlan.requiredFaceBytes();
                    currentTextureRecordBufferBytes = uploadPlan.requiredTextureRecordBytes();
                    currentTexturePixelBufferBytes = uploadPlan.requiredTexturePixelBytes();
                }
                if (uploadPlan.fullUpload()) {
                    unexpectedFullUploads++;
                }
                if (uploadPlan.inPlace()) {
                    inPlaceUploads++;
                }
                previous = next;
            }
            long elapsedNanos = Math.max(System.nanoTime() - start, 1L);
            long simulatedFps = frames * 1_000_000_000L / elapsedNanos;
            long fullFrameBytes = (long) sectionSlots * 4L * Integer.BYTES
                    + (long) faceCapacity * TEST_INTS_PER_FACE_RECORD * Integer.BYTES
                    + checkedStressBytes(previous.textureSnapshot().textureRecords().length)
                    + checkedStressBytes(previous.textureSnapshot().texturePixels().length);
            long fullRewriteBytes = fullFrameBytes * frames;
            long expectedDirtyFaces = (long) frames * mutationsPerFrame * facesPerSection;
            long texturePixelsPerMutation = (long) dynamicTextureSize * dynamicTextureSize;
            long expectedDirtyTexturePixels = (long) frames * textureMutationsPerFrame * texturePixelsPerMutation;
            long maxAllowedFrameBytes = (long) mutationsPerFrame * facesPerSection * TEST_INTS_PER_FACE_RECORD * Integer.BYTES
                    + (long) textureMutationsPerFrame * texturePixelsPerMutation * Integer.BYTES;

            System.out.println(
                    "MaterialStreamingStressGate fps=" + simulatedFps
                            + ", frames=" + frames
                            + ", sectionSlots=" + sectionSlots
                            + ", facesPerSection=" + facesPerSection
                            + ", mutationsPerFrame=" + mutationsPerFrame
                            + ", dynamicTextureCount=" + dynamicTextureCount
                            + ", textureMutationsPerFrame=" + textureMutationsPerFrame
                            + ", totalDirtyFaces=" + totalDirtyFaces
                            + ", totalDirtyTexturePixels=" + totalDirtyTexturePixels
                            + ", totalStagedBytes=" + totalStagedBytes
                            + ", maxFrameStagedBytes=" + maxFrameStagedBytes
                            + ", inPlaceUploads=" + inPlaceUploads
                            + ", materialBufferChanges=" + materialBufferChanges
                            + ", copiedPreviousBytes=" + copiedPreviousBytes
                            + ", unexpectedFullUploads=" + unexpectedFullUploads
                            + ", fullFrameBytes=" + fullFrameBytes
                            + ", fullRewriteBytes=" + fullRewriteBytes
            );
            if (profileStages) {
                System.out.println(
                        "MaterialStreamingStressGate profile={sectionMutationMs=" + sectionMutationNanos / 1_000_000L
                                + ", textureMutationMs=" + textureMutationNanos / 1_000_000L
                                + ", snapshotMs=" + snapshotNanos / 1_000_000L
                                + ", diffMs=" + diffNanos / 1_000_000L
                                + ", uploadPlanMs=" + uploadPlanNanos / 1_000_000L
                                + "}"
                );
            }

            require(totalDirtyFaces == expectedDirtyFaces,
                    "stress gate dirty face count drifted: expected=" + expectedDirtyFaces
                            + ", actual=" + totalDirtyFaces);
            require(totalDirtyTexturePixels == expectedDirtyTexturePixels,
                    "stress gate dirty texture-pixel count drifted: expected=" + expectedDirtyTexturePixels
                            + ", actual=" + totalDirtyTexturePixels);
            require(maxFrameStagedBytes <= maxAllowedFrameBytes,
                    "stress gate regressed to broad material/texture staging: maxFrameStagedBytes="
                            + maxFrameStagedBytes
                            + ", maxAllowedFrameBytes=" + maxAllowedFrameBytes
                            + ", fullFrameBytes=" + fullFrameBytes);
            require(totalStagedBytes * 100L < fullRewriteBytes,
                    "stress gate staged too much material data: totalStagedBytes=" + totalStagedBytes
                            + ", fullFrameBytes=" + fullFrameBytes
                            + ", fullRewriteBytes=" + fullRewriteBytes);
            require(inPlaceUploads == frames,
                    "stress gate did not keep all streaming updates in-place: inPlaceUploads=" + inPlaceUploads
                            + ", frames=" + frames);
            require(materialBufferChanges == 0L,
                    "stress gate changed material descriptor buffers during streaming: materialBufferChanges="
                            + materialBufferChanges);
            require(copiedPreviousBytes == 0L,
                    "stress gate copied previous material buffers during streaming: copiedPreviousBytes="
                            + copiedPreviousBytes);
            require(unexpectedFullUploads == 0L,
                    "stress gate performed full uploads during streaming: unexpectedFullUploads="
                            + unexpectedFullUploads);
            require(simulatedFps >= minimumFps,
                    "MC material streaming stress gate below 1000fps: fps=" + simulatedFps
                            + ", frames=" + frames
                            + ", sectionSlots=" + sectionSlots
                            + ", facesPerSection=" + facesPerSection
                            + ", mutationsPerFrame=" + mutationsPerFrame
                            + ", dynamicTextureCount=" + dynamicTextureCount
                            + ", textureMutationsPerFrame=" + textureMutationsPerFrame
                            + ", totalDirtyFaces=" + totalDirtyFaces
                            + ", totalDirtyTexturePixels=" + totalDirtyTexturePixels
                            + ", totalStagedBytes=" + totalStagedBytes
                            + ", maxFrameStagedBytes=" + maxFrameStagedBytes
                            + ", inPlaceUploads=" + inPlaceUploads
                            + ", materialBufferChanges=" + materialBufferChanges
                            + ", copiedPreviousBytes=" + copiedPreviousBytes
                            + ", unexpectedFullUploads=" + unexpectedFullUploads
                            + ", fullFrameBytes=" + fullFrameBytes
                            + ", fullRewriteBytes=" + fullRewriteBytes);
        }
    }

    private static void meetsThousandFpsVanillaLightmapParityStressGate() {
        final int frames = 4096;
        final long minimumFps = 1000L;
        long checksum = 0L;
        long comparisons = 0L;
        long start = System.nanoTime();
        for (int frame = 0; frame < frames; frame++) {
            VanillaLightmapState state = stressLightmapState(frame);
            VanillaLightmapLut lut = VanillaLightmapLut.bake(state);
            for (int sky = 0; sky < VanillaLightmapLut.SIZE; sky++) {
                for (int block = 0; block < VanillaLightmapLut.SIZE; block++) {
                    int expected = expectedOriginalLightmapShaderRgba8(state, sky, block);
                    int actual = lut.packedRgba8(sky, block);
                    if (actual != expected) {
                        throw new AssertionError(
                                "VanillaLightmapParityStressGate mismatch frame=" + frame
                                        + ", sky=" + sky
                                        + ", block=" + block
                                        + ", expected=" + RtFrameSnapshot.hex(expected)
                                        + ", actual=" + RtFrameSnapshot.hex(actual)
                        );
                    }
                    checksum = checksum * 31L + Integer.toUnsignedLong(actual);
                    comparisons++;
                }
            }
        }
        long elapsedNanos = Math.max(System.nanoTime() - start, 1L);
        long simulatedFps = frames * 1_000_000_000L / elapsedNanos;
        System.out.println(
                "VanillaLightmapParityStressGate fps=" + simulatedFps
                        + ", frames=" + frames
                        + ", comparisons=" + comparisons
                        + ", checksum=" + RtFrameSnapshot.hex(checksum)
        );
        require(
                simulatedFps >= minimumFps,
                "VanillaLightmapParityStressGate below 1000 FPS: fps="
                        + simulatedFps
                        + ", frames="
                        + frames
                        + ", comparisons="
                        + comparisons
        );
    }

    private static void meetsThousandFpsVanillaQuadLightingParityStressGate() {
        final int frames = 4096;
        final int probesPerDirection = 24;
        final long minimumFps = 1000L;
        long checksum = 0L;
        long comparisons = 0L;
        long variedFaces = 0L;
        long start = System.nanoTime();
        for (int frame = 0; frame < frames; frame++) {
            for (FaceDirection direction : FaceDirection.values()) {
                for (int probe = 0; probe < probesPerDirection; probe++) {
                    int sampleSeed = frame * 131_071 + probe * 8191 + direction.ordinal() * 97;
                    int centerX = 8 + (probe & 1);
                    int centerY = 8 + ((probe >>> 1) & 1);
                    int centerZ = 8 + ((probe >>> 2) & 1);
                    VanillaQuadLighting.LightSampler sampler =
                            (x, y, z) -> stressVanillaLightSample(sampleSeed, x, y, z);
                    int[] actual = VanillaQuadLighting.fullCubeFace(
                            direction,
                            centerX,
                            centerY,
                            centerZ,
                            sampler,
                            true
                    );
                    int[] expected = expectedOriginalFullCubeFaceLighting(
                            direction,
                            centerX,
                            centerY,
                            centerZ,
                            sampler
                    );
                    for (int vertex = 0; vertex < 4; vertex++) {
                        if (actual[vertex] != expected[vertex]) {
                            throw new AssertionError(
                                    "VanillaQuadLightingParityStressGate mismatch frame=" + frame
                                            + ", probe=" + probe
                                            + ", direction=" + direction
                                            + ", vertex=" + vertex
                                            + ", expected=" + RtFrameSnapshot.hex(expected[vertex])
                                            + ", actual=" + RtFrameSnapshot.hex(actual[vertex])
                            );
                        }
                        checksum = checksum * 31L + Integer.toUnsignedLong(actual[vertex]);
                        comparisons++;
                    }
                    if (actual[0] != actual[1] || actual[1] != actual[2] || actual[2] != actual[3]) {
                        variedFaces++;
                    }
                }
            }
        }
        long elapsedNanos = Math.max(System.nanoTime() - start, 1L);
        long simulatedFps = frames * 1_000_000_000L / elapsedNanos;
        System.out.println(
                "VanillaQuadLightingParityStressGate fps=" + simulatedFps
                        + ", frames=" + frames
                        + ", probesPerDirection=" + probesPerDirection
                        + ", comparisons=" + comparisons
                        + ", variedFaces=" + variedFaces
                        + ", checksum=" + RtFrameSnapshot.hex(checksum)
        );
        require(variedFaces > frames,
                "VanillaQuadLightingParityStressGate did not exercise non-constant vertex lighting");
        require(
                simulatedFps >= minimumFps,
                "VanillaQuadLightingParityStressGate below 1000 FPS: fps="
                        + simulatedFps
                        + ", frames=" + frames
                        + ", probesPerDirection=" + probesPerDirection
                        + ", comparisons=" + comparisons
        );
    }

    private static void meetsThousandFpsRtClosestHitVanillaLightingParityStressGate() {
        final int frames = 2048;
        final int surfacesPerFrame = 256;
        final long minimumFps = 1000L;
        long checksum = 0L;
        long comparisons = 0L;
        long start = System.nanoTime();
        for (int frame = 0; frame < frames; frame++) {
            VanillaLightmapState state = stressLightmapState(frame);
            byte[] packedDynamicScene = RtRayTracingPipeline.packDynamicScene(
                    DynamicRenderScene.empty().withLightmapState(state)
            );
            ByteBuffer dynamicSceneBuffer = ByteBuffer.wrap(packedDynamicScene).order(ByteOrder.LITTLE_ENDIAN);
            for (int surface = 0; surface < surfacesPerFrame; surface++) {
                int value = frame * 1_103_515_245 + surface * 97_531;
                int sky = (value >>> 20) & 0x0F;
                int block = (value >>> 7) & 0x0F;
                int lightEmission = (value >>> 13) & 0x0F;
                int direction = surface % 6;
                int materialFlags = ((surface & 15) == 0 ? 0 : SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN)
                        | ((surface & 1) == 0 ? SectionVoxelSnapshot.FLAG_LIQUID : 0);
                int packedMapColorAndLight = ((sky << 4) | block) << 24;
                float[] baseColor = {
                        0.18F + (((value >>> 2) & 0x7F) / 255.0F),
                        0.21F + (((value >>> 9) & 0x7F) / 255.0F),
                        0.24F + (((value >>> 16) & 0x7F) / 255.0F)
                };

                int expected = expectedVanillaClosestHitShadedRgba8(
                        state,
                        baseColor,
                        direction,
                        lightEmission,
                        materialFlags,
                        packedMapColorAndLight
                );
                int actual = rtClosestHitShadedRgba8FromPackedScene(
                        dynamicSceneBuffer,
                        baseColor,
                        direction,
                        lightEmission,
                        materialFlags,
                        packedMapColorAndLight
                );
                if (actual != expected) {
                    throw new AssertionError(
                            "RtClosestHitVanillaLightingParityStressGate mismatch frame=" + frame
                                    + ", surface=" + surface
                                    + ", sky=" + sky
                                    + ", block=" + block
                                    + ", lightEmission=" + lightEmission
                                    + ", direction=" + direction
                                    + ", expected=" + RtFrameSnapshot.hex(expected)
                                    + ", actual=" + RtFrameSnapshot.hex(actual)
                    );
                }
                checksum = checksum * 31L + Integer.toUnsignedLong(actual);
                comparisons++;
            }
        }

        long elapsedNanos = Math.max(System.nanoTime() - start, 1L);
        long simulatedFps = frames * 1_000_000_000L / elapsedNanos;
        System.out.println(
                "RtClosestHitVanillaLightingParityStressGate fps=" + simulatedFps
                        + ", frames=" + frames
                        + ", surfacesPerFrame=" + surfacesPerFrame
                        + ", comparisons=" + comparisons
                        + ", checksum=" + RtFrameSnapshot.hex(checksum)
        );
        require(
                simulatedFps >= minimumFps,
                "RtClosestHitVanillaLightingParityStressGate below 1000 FPS: fps="
                        + simulatedFps
                        + ", frames="
                        + frames
                        + ", surfacesPerFrame="
                        + surfacesPerFrame
                        + ", comparisons="
                        + comparisons
        );
    }
    private static void rejectsMismatchedTlasMaterialSnapshots() {
        RtSceneMaterialTable.Snapshot empty = RtSceneMaterialTable.Snapshot.empty();
        RuntimeException failure = expectFailure(() -> new RtSectionBlasCache.TlasBuildInput(
                1L,
                1L,
                List.of(new SectionKey(0, 0, 0)),
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                empty,
                0,
                0L,
                0L,
                1,
                0,
                0
        ));
        require(failure instanceof IllegalArgumentException, "TLAS input must reject mismatched material snapshots");
    }

    private static void packsDynamicSceneWithStableLayout() {
        DynamicRenderScene scene = representativeDynamicScene(91L);
        byte[] packed = RtRayTracingPipeline.packDynamicScene(scene);
        ByteBuffer buffer = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);

        require(buffer.getInt(0) == 91, "dynamic scene revision low word mismatch");
        require(buffer.getInt(4) == 0, "dynamic scene revision high word mismatch");
        require(buffer.getInt(8) == 1, "dynamic scene celestial count mismatch");
        require(buffer.getInt(12) == 1, "dynamic scene active flag mismatch");
        require(buffer.getInt(16) == 0, "MODEL dynamic primitives must be owned by BLAS/TLAS, not SSBO");
        require(buffer.getInt(20) == 1, "dynamic scene particle count mismatch");
        require(buffer.getInt(24) == 1, "dynamic scene beam count mismatch");
        require(buffer.getInt(28) == 1, "dynamic scene local light count mismatch");

        int headerBytes = (12 + VanillaLightmapLut.PACKED_UVEC4_RECORDS) * 16;
        int lightmapFactors0Bytes = 6 * 16;
        int lightmapFactors1Bytes = lightmapFactors0Bytes + 16;
        int lightmapPackedBytes = 12 * 16;
        int celestialDirectionBytes = headerBytes;
        int celestialColorBytes = celestialDirectionBytes + 8 * 16;
        int primitivePositionBytes = celestialColorBytes + 8 * 16;
        int primitiveColorBytes = primitivePositionBytes + 64 * 16;
        int particlePositionBytes = primitiveColorBytes + 64 * 16;
        int particleColorBytes = particlePositionBytes + 256 * 16;
        int beamStartBytes = particleColorBytes + 256 * 16;
        int beamEndBytes = beamStartBytes + 32 * 16;
        int beamColorBytes = beamEndBytes + 32 * 16;
        int localLightPositionBytes = beamColorBytes + 32 * 16;
        int localLightColorBytes = localLightPositionBytes + 64 * 16;
        int fogColorBytes = localLightColorBytes + 64 * 16;
        int fogDistances0Bytes = fogColorBytes + 16;
        int fogDistances1Bytes = fogDistances0Bytes + 16;
        int environmentInfoBytes = fogDistances1Bytes + 16;
        int environmentTimeBytes = environmentInfoBytes + 16;
        int weatherColumnBoundsBytes = environmentTimeBytes + 16;
        int weatherColumnDataBytes = weatherColumnBoundsBytes + 256 * 16;
        int weatherColumnMetaBytes = weatherColumnDataBytes + 256 * 16;
        int particleTileInfoBytes = weatherColumnMetaBytes + 256 * 16;
        int particleTileRangesBytes = particleTileInfoBytes + 16;
        int particleTileIndicesBytes = particleTileRangesBytes + 576 * 16;

        requireNear(buffer.getFloat(lightmapFactors0Bytes), 1.0F, "default lightmap sky factor mismatch");
        requireNear(buffer.getFloat(lightmapFactors0Bytes + 4), 1.0F, "default lightmap block factor mismatch");
        requireNear(buffer.getFloat(lightmapFactors1Bytes + 8), 0.0F, "default lightmap should be marked unknown");
        VanillaLightmapLut defaultLightmap = VanillaLightmapLut.bake(VanillaLightmapState.unknown());
        require(
                buffer.getInt(lightmapPackedBytes)
                        == defaultLightmap.packedRgba8(0, 0),
                "dynamic scene must pack the first vanilla lightmap texel before celestial records"
        );
        require(
                buffer.getInt(lightmapPackedBytes + (VanillaLightmapLut.PACKED_UVEC4_RECORDS - 1) * 16 + 12)
                        == defaultLightmap.packedRgba8(15, 15),
                "dynamic scene must pack the last vanilla lightmap texel before celestial records"
        );

        requireNear(buffer.getFloat(primitivePositionBytes), 0.0F, "primitive SSBO position slot should be unused");
        requireNear(buffer.getFloat(primitivePositionBytes + 4), 0.0F, "primitive SSBO position slot should be unused");
        requireNear(buffer.getFloat(primitivePositionBytes + 8), 0.0F, "primitive SSBO position slot should be unused");
        requireNear(buffer.getFloat(primitivePositionBytes + 12), 0.0F, "primitive SSBO radius slot should be unused");
        require(buffer.getInt(primitiveColorBytes) == 0, "primitive SSBO color slot should be unused");
        require(buffer.getInt(primitiveColorBytes + 4) == 0, "primitive SSBO geometry slot should be unused");
        require(buffer.getInt(primitiveColorBytes + 8) == 0, "primitive SSBO kind slot should be unused");

        DynamicRenderScene.BillboardParticle particle = scene.particles().get(0);
        requireNear(buffer.getFloat(particlePositionBytes), (float) particle.x(), "particle x mismatch");
        requireNear(buffer.getFloat(particlePositionBytes + 4), (float) particle.y(), "particle y mismatch");
        requireNear(buffer.getFloat(particlePositionBytes + 8), (float) particle.z(), "particle z mismatch");
        requireNear(buffer.getFloat(particlePositionBytes + 12), particle.size(), "particle size mismatch");
        require(buffer.getInt(particleColorBytes) == particle.rgba8(), "particle rgba mismatch");
        require(buffer.getInt(particleColorBytes + 4) == particle.kind().ordinal(), "particle kind mismatch");

        DynamicRenderScene.Beam beam = scene.beams().get(0);
        requireNear(buffer.getFloat(beamStartBytes), (float) beam.startX(), "beam start x mismatch");
        requireNear(buffer.getFloat(beamStartBytes + 4), (float) beam.startY(), "beam start y mismatch");
        requireNear(buffer.getFloat(beamStartBytes + 8), (float) beam.startZ(), "beam start z mismatch");
        requireNear(buffer.getFloat(beamStartBytes + 12), beam.radius(), "beam radius mismatch");
        requireNear(buffer.getFloat(beamEndBytes), (float) beam.endX(), "beam end x mismatch");
        requireNear(buffer.getFloat(beamEndBytes + 4), (float) beam.endY(), "beam end y mismatch");
        requireNear(buffer.getFloat(beamEndBytes + 8), (float) beam.endZ(), "beam end z mismatch");
        require(buffer.getInt(beamColorBytes) == beam.rgba8(), "beam rgba mismatch");
        require(buffer.getInt(beamColorBytes + 4) == beam.kind().ordinal(), "beam kind mismatch");

        DynamicRenderScene.SceneLight light = scene.lights().get(0);
        requireNear(buffer.getFloat(localLightPositionBytes), (float) light.x(), "local light x mismatch");
        requireNear(buffer.getFloat(localLightPositionBytes + 4), (float) light.y(), "local light y mismatch");
        requireNear(buffer.getFloat(localLightPositionBytes + 8), (float) light.z(), "local light z mismatch");
        requireNear(buffer.getFloat(localLightPositionBytes + 12), light.radius(), "local light radius mismatch");
        require(buffer.getInt(localLightColorBytes) == 0x0066AAFF, "local light packed rgb mismatch");
        require(buffer.getInt(localLightColorBytes + 4) == light.kind().ordinal(), "local light kind mismatch");
        requireNear(Float.intBitsToFloat(buffer.getInt(localLightColorBytes + 8)),
                light.intensity(), "local light intensity mismatch");

        DynamicRenderScene.EnvironmentState environment = scene.environmentState();
        requireNear(buffer.getFloat(fogColorBytes), environment.fogRed(), "environment fog red mismatch");
        requireNear(buffer.getFloat(fogColorBytes + 4), environment.fogGreen(), "environment fog green mismatch");
        requireNear(buffer.getFloat(fogColorBytes + 8), environment.fogBlue(), "environment fog blue mismatch");
        requireNear(buffer.getFloat(fogColorBytes + 12), 1.0F, "environment fog known flag mismatch");
        requireNear(buffer.getFloat(fogDistances0Bytes), environment.environmentalStart(),
                "environmental fog start mismatch");
        requireNear(buffer.getFloat(fogDistances0Bytes + 4), environment.environmentalEnd(),
                "environmental fog end mismatch");
        requireNear(buffer.getFloat(fogDistances0Bytes + 8), environment.renderDistanceStart(),
                "render-distance fog start mismatch");
        requireNear(buffer.getFloat(fogDistances0Bytes + 12), environment.renderDistanceEnd(),
                "render-distance fog end mismatch");
        requireNear(buffer.getFloat(fogDistances1Bytes), environment.skyEnd(), "sky fog end mismatch");
        requireNear(buffer.getFloat(fogDistances1Bytes + 4), environment.cloudEnd(), "cloud fog end mismatch");
        requireNear(buffer.getFloat(fogDistances1Bytes + 8), environment.cloudHeight(), "cloud height mismatch");
        requireNear(buffer.getFloat(fogDistances1Bytes + 12), environment.cloudRange(), "cloud range mismatch");
        require(buffer.getInt(environmentInfoBytes) == environment.cloudRgba8(), "cloud packed color mismatch");
        require(buffer.getInt(environmentInfoBytes + 4) == environment.cloudStatus(), "cloud status mismatch");
        require(buffer.getInt(environmentInfoBytes + 8) == 7, "environment flags mismatch");
        require(buffer.getInt(environmentInfoBytes + 12) == scene.weatherColumns().size(),
                "weather column count mismatch");
        requireNear(buffer.getFloat(environmentTimeBytes), 0.0F,
                "persistent dynamic scene must not carry environment game time");
        requireNear(buffer.getFloat(environmentTimeBytes + 4), 0.0F,
                "persistent dynamic scene must not carry partial ticks");
        requireNear(buffer.getFloat(environmentTimeBytes + 8), 0.0F,
                "persistent dynamic scene must not carry fog alpha");

        DynamicRenderScene.WeatherColumn weatherColumn = scene.weatherColumns().get(0);
        requireNear(buffer.getFloat(weatherColumnBoundsBytes), (float) weatherColumn.x(), "weather x mismatch");
        requireNear(buffer.getFloat(weatherColumnBoundsBytes + 4), (float) weatherColumn.z(), "weather z mismatch");
        requireNear(buffer.getFloat(weatherColumnBoundsBytes + 8), weatherColumn.bottomY(), "weather bottom mismatch");
        requireNear(buffer.getFloat(weatherColumnBoundsBytes + 12), weatherColumn.topY(), "weather top mismatch");
        requireNear(buffer.getFloat(weatherColumnDataBytes), weatherColumn.uOffset(), "weather u offset mismatch");
        requireNear(buffer.getFloat(weatherColumnDataBytes + 4), weatherColumn.vOffset(), "weather v offset mismatch");
        requireNear(buffer.getFloat(weatherColumnDataBytes + 8), weatherColumn.alpha(), "weather alpha mismatch");
        require(buffer.getInt(weatherColumnMetaBytes) == weatherColumn.kind().ordinal(), "weather kind mismatch");
        require(buffer.getInt(weatherColumnMetaBytes + 4) == weatherColumn.lightCoords(), "weather light mismatch");
        require(buffer.getInt(particleTileInfoBytes) == 32, "particle tile column count mismatch");
        require(buffer.getInt(particleTileInfoBytes + 4) == 18, "particle tile row count mismatch");
        require(buffer.getInt(particleTileInfoBytes + 8) == 0,
                "unavailable-frame packing must not claim tile references");
        require(buffer.getInt(particleTileInfoBytes + 12) == 1,
                "unavailable-frame packing must explicitly request the correctness fallback");
        require(particleTileIndicesBytes + 4_096 * 16 == packed.length,
                "dynamic scene packed byte size drifted without updating test offsets");
    }

    private static void buildsConservativeParticleTileIndex() {
        RendererFrameState frame = frameState(912L);
        DynamicRenderScene centered = particleScene(List.of(particleAt(1.0D, 2.0D, -7.0D, 0.2F)));
        RtRayTracingPipeline.ParticleTileIndex centerIndex =
                RtRayTracingPipeline.buildParticleTileIndex(centered, frame, 1);
        require(!centerIndex.fallbackToFullScan(), "a centered visible particle must use the tile index");
        require(centerIndex.referenceCount() > 0 && centerIndex.referenceCount() < centerIndex.counts().length,
                "a small centered particle must cover a bounded tile subset");
        assertParticleTileIndexIntegrity(centerIndex, 1);

        DynamicRenderScene above = particleScene(List.of(particleAt(1.0D, 7.0D, -7.0D, 0.2F)));
        RtRayTracingPipeline.ParticleTileIndex aboveIndex =
                RtRayTracingPipeline.buildParticleTileIndex(above, frame, 1);
        require(weightedParticleTileRow(aboveIndex) < weightedParticleTileRow(centerIndex),
                "positive camera-up displacement must map toward top-down launch rows");

        DynamicRenderScene offscreen = particleScene(List.of(particleAt(1_001.0D, 2.0D, -7.0D, 0.2F)));
        RtRayTracingPipeline.ParticleTileIndex offscreenIndex =
                RtRayTracingPipeline.buildParticleTileIndex(offscreen, frame, 1);
        require(!offscreenIndex.fallbackToFullScan() && offscreenIndex.referenceCount() == 0,
                "fully offscreen particles must not consume candidates or force a full scan");
        assertParticleTileIndexIntegrity(offscreenIndex, 1);

        DynamicRenderScene nearPlane = particleScene(List.of(particleAt(1.0D, 2.0D, 2.95D, 0.2F)));
        RtRayTracingPipeline.ParticleTileIndex nearIndex =
                RtRayTracingPipeline.buildParticleTileIndex(nearPlane, frame, 1);
        require(nearIndex.fallback() == RtRayTracingPipeline.ParticleTileFallback.NEAR_PLANE_INTERSECTION,
                "a quad crossing the camera plane must retain the correctness-preserving full scan");

        RtRayTracingPipeline.ParticleTileIndex invalidFrame = RtRayTracingPipeline.buildParticleTileIndex(
                centered, RendererFrameState.unavailable(), 1
        );
        require(invalidFrame.fallback() == RtRayTracingPipeline.ParticleTileFallback.INVALID_FRAME,
                "invalid camera state must expose its full-scan cause");

        RtRayTracingPipeline.ParticleTileIndex empty = RtRayTracingPipeline.buildParticleTileIndex(
                DynamicRenderScene.empty(), frame, 0
        );
        require(!empty.fallbackToFullScan() && empty.referenceCount() == 0,
                "an empty particle stream must remain an indexed empty stream, not a fallback");
    }

    private static void assertParticleTileIndexIntegrity(
            RtRayTracingPipeline.ParticleTileIndex index,
            int particleCount
    ) {
        int countSum = 0;
        for (int count : index.counts()) {
            require(count >= 0, "particle tile counts must not be negative");
            countSum += count;
        }
        require(countSum == index.referenceCount(), "particle tile count sum must equal packed references");
        for (int reference : index.references()) {
            require(reference >= 0 && reference < particleCount,
                    "particle tile references must address the uploaded particle prefix");
        }
    }

    private static void mergesDynamicSceneUploadRangesWithoutCrossingAbiGaps() {
        List<RtRayTracingPipeline.UploadRange> merged = RtRayTracingPipeline.mergeUploadRanges(List.of(
                new RtRayTracingPipeline.UploadRange(0, 16),
                new RtRayTracingPipeline.UploadRange(16, 32),
                new RtRayTracingPipeline.UploadRange(64, 16),
                new RtRayTracingPipeline.UploadRange(80, 16)
        ));
        require(merged.equals(List.of(
                        new RtRayTracingPipeline.UploadRange(0, 48),
                        new RtRayTracingPipeline.UploadRange(64, 32)
                )),
                "dynamic upload planner must merge adjacent prefixes without uploading stale ABI gaps");
        require(expectFailure(() -> new RtRayTracingPipeline.UploadRange(2, 16)) instanceof IllegalArgumentException,
                "dynamic upload ranges must reject unaligned offsets");
    }

    private static void dynamicSceneDirtyRangesInitializeThenSkipIdenticalRecords() {
        int dynamicSceneBytes = RtRayTracingPipeline.packDynamicScene(DynamicRenderScene.empty()).length;
        byte[] committed = new byte[dynamicSceneBytes];
        byte[] current = new byte[dynamicSceneBytes];
        List<RtRayTracingPipeline.UploadRange> initial = RtRayTracingPipeline.dynamicSceneDirtyUploadRanges(
                committed,
                current,
                false
        );
        require(initial.size() == 1 && initial.getFirst().byteCount() == current.length,
                "first dynamic slot use must initialize its complete ABI buffer");
        require(RtRayTracingPipeline.dynamicSceneDirtyUploadRanges(committed, current, true).isEmpty(),
                "identical persistent dynamic scene bytes must not record a Vulkan upload");
        current[16] = 1;
        current[17] = 2;
        current[16 * 3] = 3;
        List<RtRayTracingPipeline.UploadRange> dirty = RtRayTracingPipeline.dynamicSceneDirtyUploadRanges(
                committed,
                current,
                true
        );
        require(
                dirty.equals(List.of(
                        new RtRayTracingPipeline.UploadRange(16, 16),
                        new RtRayTracingPipeline.UploadRange(48, 16)
                )),
                "dynamic scene dirty tracking must preserve ABI record gaps"
        );
    }

    private static double weightedParticleTileRow(RtRayTracingPipeline.ParticleTileIndex index) {
        long weightedRows = 0L;
        long candidates = 0L;
        for (int tile = 0; tile < index.counts().length; tile++) {
            int count = index.counts()[tile];
            weightedRows += (long) (tile / 32) * count;
            candidates += count;
        }
        return candidates == 0L ? Double.POSITIVE_INFINITY : weightedRows / (double) candidates;
    }

    private static void splitsDynamicModelPrimitivesFromAnalyticFastPath() {
        DynamicRenderScene scene = new DynamicRenderScene(
                92L,
                List.of(
                        new DynamicRenderScene.DynamicPrimitive(
                                2001L,
                                DynamicRenderScene.PrimitiveKind.ENTITY,
                                DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                                1.0D,
                                2.0D,
                                3.0D,
                                0.0F,
                                0.0F,
                                0.0F,
                                0.5F,
                                0xFFCC6633,
                                11,
                                0x00F000F0,
                                true,
                                "model-entity"
                        ),
                        new DynamicRenderScene.DynamicPrimitive(
                                2003L,
                                DynamicRenderScene.PrimitiveKind.BLOCK_ENTITY,
                                DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                                7.0D,
                                8.0D,
                                9.0D,
                                0.0F,
                                0.0F,
                                0.0F,
                                0.25F,
                                0xFF302010,
                                13,
                                0,
                                true,
                                "dark-model"
                        ),
                        new DynamicRenderScene.DynamicPrimitive(
                                2002L,
                                DynamicRenderScene.PrimitiveKind.DROPPED_ITEM,
                                DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                                4.0D,
                                5.0D,
                                6.0D,
                                0.0F,
                                0.0F,
                                0.0F,
                                0.35F,
                                0.90F,
                                0.55F,
                                0xFF3366CC,
                                12,
                                0x00F000F0,
                                true,
                                "analytic-item"
                        )
                ),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );

        RtDynamicTriangleMesh mesh = RtDynamicTriangleMesh.fromScene(scene);
        require(mesh != null, "MODEL dynamic primitive must still produce TLAS geometry");
        require(mesh.primitiveCount() == 2, "only MODEL primitives should enter dynamic BLAS");
        require(mesh.faceCount() == 12, "each dynamic MODEL primitive should contribute six material faces");

        int[] dynamicFaceRecords = mesh.material().faceRecords();
        int fullLightMetadata = dynamicFaceRecords[1];
        int fullLightFlags = (fullLightMetadata >>> 24) & 0xFF;
        require(((fullLightMetadata >>> 16) & 0xFF) == 0,
                "dynamic MODEL sky light must not be stored as material emission");
        require((fullLightFlags & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) != 0,
                "dynamic MODEL faces must remain visible render-shape material records");
        require((fullLightFlags & SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN) != 0,
                "dynamic MODEL faces must opt into closest-hit vanilla lightmap shading");
        int expectedFullLightMapColor = SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 15);
        require(dynamicFaceRecords[2] == expectedFullLightMapColor,
                "dynamic MODEL material color must preserve Minecraft sky/block light coords");
        int expectedFullVertexLighting = VanillaQuadLighting.packFlatVertex(
                expectedFullLightMapColor,
                FaceDirection.NEGATIVE_X
        );
        require(dynamicFaceRecords[8] == expectedFullVertexLighting,
                "dynamic MODEL vertex lighting must derive from Minecraft packed light coords");

        int darkFaceOffset = 6 * TEST_INTS_PER_FACE_RECORD;
        int darkMetadata = dynamicFaceRecords[darkFaceOffset + 1];
        require(((darkMetadata >>> 16) & 0xFF) == 0,
                "dark dynamic MODEL must not become emissive through fallback packing");
        int expectedDarkMapColor = SectionVoxelSnapshot.packMapColorAndLight(0x102030, 0, 0);
        require(dynamicFaceRecords[darkFaceOffset + 2] == expectedDarkMapColor,
                "dark dynamic MODEL material color must carry zero compact light");
        int darkVertexLighting = dynamicFaceRecords[darkFaceOffset + 8];
        require(VanillaQuadLighting.smoothBlock(darkVertexLighting) == 0,
                "dark dynamic MODEL block vertex light must not be promoted to fullbright");
        require(VanillaQuadLighting.smoothSky(darkVertexLighting) == 0,
                "dark dynamic MODEL sky vertex light must not be promoted to fullbright");

        byte[] packed = RtRayTracingPipeline.packDynamicScene(scene);
        ByteBuffer buffer = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        int headerBytes = (12 + VanillaLightmapLut.PACKED_UVEC4_RECORDS) * 16;
        int celestialDirectionBytes = headerBytes;
        int celestialColorBytes = celestialDirectionBytes + 8 * 16;
        int primitivePositionBytes = celestialColorBytes + 8 * 16;
        int primitiveColorBytes = primitivePositionBytes + 64 * 16;

        require(buffer.getInt(16) == 1, "only analytic primitives should enter the dynamic SSBO");
        requireNear(buffer.getFloat(primitivePositionBytes), 4.0F, "analytic primitive x mismatch");
        requireNear(buffer.getFloat(primitivePositionBytes + 4), 5.0F, "analytic primitive y mismatch");
        requireNear(buffer.getFloat(primitivePositionBytes + 8), 6.0F, "analytic primitive z mismatch");
        requireNear(buffer.getFloat(primitivePositionBytes + 12), 0.35F, "analytic primitive radiusX mismatch");
        require(buffer.getInt(primitiveColorBytes) == 0xFF3366CC, "analytic primitive color mismatch");
        int packedPrimitiveKinds = buffer.getInt(primitiveColorBytes + 4);
        require(
                RtRayTracingPipeline.unpackDynamicPrimitiveGeometryKind(packedPrimitiveKinds)
                        == DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                "analytic primitive geometry kind mismatch"
        );
        require(
                RtRayTracingPipeline.unpackDynamicPrimitiveKind(packedPrimitiveKinds)
                        == DynamicRenderScene.PrimitiveKind.DROPPED_ITEM,
                "analytic primitive kind mismatch"
        );
        requireNear(buffer.getFloat(primitiveColorBytes + 8), 0.90F, "analytic primitive radiusY mismatch");
        requireNear(buffer.getFloat(primitiveColorBytes + 12), 0.55F, "analytic primitive radiusZ mismatch");
    }

    private static void packsFrameUniformsWithStableLayout() {
        byte[] uniforms = RtRayTracingPipeline.packFrameUniforms(
                frameState(123L),
                320,
                180,
                0
        );
        require(uniforms.length == 112, "frame uniform byte size must match shader std430 layout");
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(uniforms).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        require(buffer.getFloat(0) == 1.0f, "camera x should be stored first");
        require(buffer.getFloat(4) == 2.0f, "camera y should be stored first");
        require(buffer.getFloat(8) == 3.0f, "camera z should be stored first");
        require(buffer.getInt(64) == 320, "output width should be stored in frameInfo.x");
        require(buffer.getInt(68) == 180, "output height should be stored in frameInfo.y");
        require(buffer.getInt(72) == 0, "render mode should be stored in frameInfo.z");
        require(buffer.getInt(76) == 0, "air camera medium should leave frameInfo.w clear");
        require(buffer.getLong(80) == 123L, "frame sequence should be stored after frameInfo");
        require(buffer.getInt(88) == 0, "air camera medium should not pack a tint color");
        require(buffer.getInt(92) == 0, "air camera medium should not pack a density");

        DynamicRenderScene.EnvironmentState environment = representativeDynamicScene(1L).environmentState();
        byte[] timedUniforms = RtRayTracingPipeline.packFrameUniforms(
                frameState(123L), environment, 320, 180, 0
        );
        ByteBuffer timedBuffer = ByteBuffer.wrap(timedUniforms).order(ByteOrder.LITTLE_ENDIAN);
        requireNear(timedBuffer.getFloat(96), 1234.0F, "frame uniform must carry environment game time");
        requireNear(timedBuffer.getFloat(100), environment.partialTicks(),
                "frame uniform must carry partial ticks");
        requireNear(timedBuffer.getFloat(104), environment.fogAlpha(),
                "frame uniform must carry fog alpha");

        int packedRgba = CameraFluidMedium.packRgba8(0xFF5A14, 255);
        byte[] fluidUniforms = RtRayTracingPipeline.packFrameUniforms(
                frameState(124L, 320, 180, CameraFluidMedium.fluid(0xFF5A14, 255, 2.6F)),
                320,
                180,
                0
        );
        ByteBuffer fluidBuffer = ByteBuffer.wrap(fluidUniforms).order(ByteOrder.LITTLE_ENDIAN);
        require(fluidBuffer.getInt(76) == 1, "active camera fluid medium should be stored in frameInfo.w");
        require(fluidBuffer.getLong(80) == 124L, "frame sequence layout must stay stable with camera medium data");
        require(fluidBuffer.getInt(88) == packedRgba, "camera fluid medium tint should be stored in reserved.x");
        require(
                fluidBuffer.getInt(92) == Float.floatToRawIntBits(2.6F),
                "camera fluid medium density should be stored in reserved.y as raw float bits"
        );
    }

    private static void packsFrameUniformsFromCapturedCameraBasis() {
        RendererFrameState frameState = frameStateWithBasis(
                124L,
                0.0F, -0.5F, -0.8660254F,
                1.0F, 0.0F, 0.0F,
                0.0F, 0.8660254F, -0.5F
        );

        byte[] uniforms = RtRayTracingPipeline.packFrameUniforms(frameState, 320, 180, 0);
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(uniforms).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        requireNear(buffer.getFloat(16), 0.0F, "camera forward x should come from captured basis");
        requireNear(buffer.getFloat(20), -0.5F, "camera forward y should come from captured basis");
        requireNear(buffer.getFloat(24), -0.8660254F, "camera forward z should come from captured basis");
        requireNear(buffer.getFloat(32), 1.0F, "camera right x should come from captured basis");
        requireNear(buffer.getFloat(36), 0.0F, "camera right y should come from captured basis");
        requireNear(buffer.getFloat(40), 0.0F, "camera right z should come from captured basis");
        requireNear(buffer.getFloat(48), 0.0F, "camera up x should come from captured basis");
        requireNear(buffer.getFloat(52), 0.8660254F, "camera up y should come from captured basis");
        requireNear(buffer.getFloat(56), -0.5F, "camera up z should come from captured basis");
    }

    private static void derivesCameraRaysFromCapturedProjectionForPlayerMotion() {
        RendererFrameState lookingNorth = frameStateWithBasisAndProjection(
                130L,
                0.0F, 0.0F, -1.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                0.97427857F,
                1.7320508F
        );

        CameraRayMath.RayScale northScale = CameraRayMath.rayScale(lookingNorth, 1920, 1080);
        require(northScale.horizontalFromProjection(), "horizontal ray scale should come from projection m00");
        require(northScale.verticalFromProjection(), "vertical ray scale should come from projection m11");
        requireNear(northScale.horizontalTan(), 1.0264F, "horizontal tan should be positive and projection-derived");
        requireNear(northScale.verticalTan(), 0.57735026F, "vertical tan should be positive and projection-derived");
        requireDirection(CameraRayMath.screenRay(lookingNorth, 0.0F, 0.0F, northScale),
                0.0F, 0.0F, -1.0F, "center ray should follow the captured forward vector");
        require(CameraRayMath.screenRay(lookingNorth, 1.0F, 0.0F, northScale).x() > 0.0F,
                "right screen ray should lean toward the captured right vector");
        require(CameraRayMath.screenRay(lookingNorth, -1.0F, 0.0F, northScale).x() < 0.0F,
                "left screen ray should lean away from the captured right vector");
        require(CameraRayMath.screenRay(lookingNorth, 0.0F, 1.0F, northScale).y() > 0.0F,
                "top screen ray should lean toward the captured up vector");
        require(CameraRayMath.screenRay(lookingNorth, 0.0F, -1.0F, northScale).y() < 0.0F,
                "bottom screen ray should lean away from the captured up vector");

        RendererFrameState lookingEast = frameStateWithBasisAndProjection(
                131L,
                1.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 1.0F,
                0.0F, 1.0F, 0.0F,
                0.97427857F,
                1.7320508F
        );
        CameraRayMath.RayScale eastScale = CameraRayMath.rayScale(lookingEast, 1920, 1080);
        requireDirection(CameraRayMath.screenRay(lookingEast, 0.0F, 0.0F, eastScale),
                1.0F, 0.0F, 0.0F, "mouse-right center ray should rotate with captured forward vector");
        require(CameraRayMath.screenRay(lookingEast, 1.0F, 0.0F, eastScale).z() > 0.0F,
                "mouse-right screen ray should keep right-side handedness");

        byte[] uniforms = RtRayTracingPipeline.packFrameUniforms(lookingNorth, 1920, 1080, 1);
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(uniforms).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        requireNear(buffer.getFloat(28), northScale.horizontalTan(), "raygen uniform should store horizontal tan in forward.w");
        requireNear(buffer.getFloat(44), northScale.verticalTan(), "raygen uniform should store vertical tan in right.w");
        requireNear(buffer.getFloat(60), 1920.0F / 1080.0F, "raygen uniform should store output aspect in up.w");
    }

    private static void simulatesPlayerCameraMotionWithRtRayLogic() {
        SimulatedPlayerCamera north = SimulatedPlayerCamera.fromYawRightAndPitch(
                140L,
                0.0D,
                64.0D,
                0.0D,
                0.0F,
                0.0F
        );
        RendererFrameState northFrame = north.toFrameState();
        CameraRayMath.RayScale northScale = CameraRayMath.rayScale(northFrame, 1920, 1080);
        requireDirection(CameraRayMath.screenRay(northFrame, 0.0F, 0.0F, northScale),
                0.0F, 0.0F, -1.0F, "simulated center ray should initially look north");
        require(north.moveForward(1.0D).z() < north.z(), "W should move north when the camera looks north");
        require(north.moveBackward(1.0D).z() > north.z(), "S should move south when the camera looks north");
        require(north.strafeRight(1.0D).x() > north.x(), "D should move east when the camera looks north");
        require(north.strafeLeft(1.0D).x() < north.x(), "A should move west when the camera looks north");
        require(CameraRayMath.screenRay(northFrame, 1.0F, 0.0F, northScale).x() > 0.0F,
                "screen-right ray should point east when the camera looks north");
        require(CameraRayMath.screenRay(northFrame, -1.0F, 0.0F, northScale).x() < 0.0F,
                "screen-left ray should point west when the camera looks north");

        SimulatedPlayerCamera east = north.turnRight(90.0F);
        RendererFrameState eastFrame = east.toFrameState();
        CameraRayMath.RayScale eastScale = CameraRayMath.rayScale(eastFrame, 1920, 1080);
        requireDirection(CameraRayMath.screenRay(eastFrame, 0.0F, 0.0F, eastScale),
                1.0F, 0.0F, 0.0F, "mouse-right should rotate the center ray east");
        require(east.moveForward(1.0D).x() > east.x(), "W should move east after mouse-right yaw");
        require(east.strafeRight(1.0D).z() > east.z(), "D should move south after mouse-right yaw");
        require(CameraRayMath.screenRay(eastFrame, 1.0F, 0.0F, eastScale).z() > 0.0F,
                "screen-right ray should keep right-handed screen motion after mouse-right yaw");

        SimulatedPlayerCamera west = north.turnLeft(90.0F);
        RendererFrameState westFrame = west.toFrameState();
        CameraRayMath.RayScale westScale = CameraRayMath.rayScale(westFrame, 1920, 1080);
        requireDirection(CameraRayMath.screenRay(westFrame, 0.0F, 0.0F, westScale),
                -1.0F, 0.0F, 0.0F, "mouse-left should rotate the center ray west");
        require(west.strafeRight(1.0D).z() < west.z(), "D should move north after mouse-left yaw");

        SimulatedPlayerCamera steepUp = north.withPitch(89.0F);
        assertSteepPitchRayIsFiniteAndBounded(steepUp, "steep upward pitch");
        SimulatedPlayerCamera steepDown = north.withPitch(-89.0F);
        assertSteepPitchRayIsFiniteAndBounded(steepDown, "steep downward pitch");

        byte[] uniforms = RtRayTracingPipeline.packFrameUniforms(eastFrame, 1920, 1080, 1);
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(uniforms).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        requireNear(buffer.getFloat(16), east.forwardX(), "packed simulated forward x");
        requireNear(buffer.getFloat(32), east.rightX(), "packed simulated right x");
        requireNear(buffer.getFloat(40), east.rightZ(), "packed simulated right z");
        requireNear(buffer.getFloat(28), eastScale.horizontalTan(), "packed simulated horizontal tan");
        requireNear(buffer.getFloat(44), eastScale.verticalTan(), "packed simulated vertical tan");
    }

    private static void fallsBackWhenModelViewTermsReachRayScaleMath() {
        RendererFrameState frameState = frameStateWithBasisAndProjection(
                132L,
                0.0F, 0.0F, -1.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                -0.97179437F,
                0.04709075F
        );

        CameraRayMath.RayScale rayScale = CameraRayMath.rayScale(frameState, 1920, 1080);
        require(!rayScale.horizontalFromProjection(), "implausible model-view terms should not drive horizontal ray scale");
        require(!rayScale.verticalFromProjection(), "implausible model-view terms should not drive vertical ray scale");
        requireNear(rayScale.verticalTan(), 0.70020753F, "fallback vertical tan should be Minecraft-default sized");
        requireNear(rayScale.horizontalTan(), 1.2448134F, "fallback horizontal tan should preserve output aspect");
        require(CameraRayMath.screenRay(frameState, 1.0F, 0.0F, rayScale).x() > 0.0F,
                "fallback screen-right ray must still lean toward captured right vector");
        require(CameraRayMath.screenRay(frameState, -1.0F, 0.0F, rayScale).x() < 0.0F,
                "fallback screen-left ray must still lean away from captured right vector");
    }

    private static void toleratesTransientNonFiniteProjectionTerms() {
        RendererFrameState frameState = frameStateWithBasisAndProjection(
                133L,
                0.0F, 0.0F, -1.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                Float.NaN,
                Float.POSITIVE_INFINITY
        );

        CameraRayMath.RayScale rayScale = CameraRayMath.rayScale(frameState, 1920, 1080);
        require(!rayScale.horizontalFromProjection(), "non-finite projection m00 should fall back instead of crashing");
        require(!rayScale.verticalFromProjection(), "non-finite projection m11 should fall back instead of crashing");
        requireNear(rayScale.verticalTan(), 0.70020753F, "non-finite projection fallback vertical tan");
        requireNear(rayScale.horizontalTan(), 1.2448134F, "non-finite projection fallback horizontal tan");

        RuntimeException badCamera = expectFailure(() -> new RendererFrameState(
                134L,
                true,
                1920,
                1080,
                Double.NaN,
                2.0D,
                3.0D,
                0.0F,
                0.0F,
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
                false,
                true
        ));
        require(badCamera instanceof IllegalArgumentException, "non-finite camera coordinates must still be rejected");
    }

    private static void fastInverseSqrtStaysAccurateForCameraNormalization() {
        float[] samples = {
                1.0e-8F,
                0.0001F,
                0.25F,
                1.0F,
                2.0F,
                16.0F,
                4096.0F
        };
        for (float value : samples) {
            float expected = (float) (1.0D / Math.sqrt(value));
            float actual = FastInverseSqrt.inverseSqrt(value);
            float relativeError = Math.abs(actual - expected) / expected;
            require(relativeError < 0.00001F,
                    "fast inverse sqrt relative error too high for " + value + ": " + relativeError);
        }

        RuntimeException zero = expectFailure(() -> FastInverseSqrt.inverseSqrt(0.0F));
        require(zero instanceof IllegalArgumentException, "zero inverse sqrt input must be rejected");
        RuntimeException nan = expectFailure(() -> FastInverseSqrt.inverseSqrt(Float.NaN));
        require(nan instanceof IllegalArgumentException, "NaN inverse sqrt input must be rejected");
    }

    private static void enablesReadbackWhenPresentationNeedsCpuFrames() {
        require(
                !RtRayTracingPipeline.shouldEnableFrameReadback(false, false, false, false),
                "background RT dispatch should not force CPU readback when no presentation path needs it"
        );
        require(
                RtRayTracingPipeline.shouldEnableFrameReadback(true, false, false, false),
                "explicit readback property should enable frame snapshots"
        );
        require(
                RtRayTracingPipeline.shouldEnableFrameReadback(false, true, false, false),
                "CPU presentation bridge requires frame snapshots"
        );
        require(
                !RtRayTracingPipeline.shouldEnableFrameReadback(false, true, true, false),
                "GPU shared presentation must not force CPU frame snapshots"
        );
        require(
                RtRayTracingPipeline.shouldEnableFrameReadback(false, false, false, true),
                "CPU render replacement requires frame snapshots when shared presentation is disabled"
        );
        require(
                !RtRayTracingPipeline.shouldEnableFrameReadback(false, false, true, true),
                "GPU shared render replacement must not force CPU frame snapshots"
        );
    }

    private static void followsRenderTargetForVisibleRtOutput() {
        require(
                !RtRayTracingPipeline.shouldFollowRenderTargetForOutput(false, false, false, false, false),
                "background RT output should keep its fixed diagnostic extent"
        );
        require(
                RtRayTracingPipeline.shouldFollowRenderTargetForOutput(true, false, false, false, false),
                "explicit CPU readback should preserve target aspect instead of stretching diagnostics"
        );
        require(
                RtRayTracingPipeline.shouldFollowRenderTargetForOutput(false, true, true, false, false),
                "GPU shared presentation must not be stuck at the diagnostic 320x180 extent"
        );
        require(
                RtRayTracingPipeline.shouldFollowRenderTargetForOutput(false, false, true, true, false),
                "GPU shared render replacement must render at the visible target-derived extent"
        );
        require(
                RtRayTracingPipeline.shouldFollowRenderTargetForOutput(false, false, false, false, true),
                "visual output experiments should use target-derived output dimensions"
        );
    }

    private static void throttlesDiagnosticFrameDispatchAndReadback() {
        String previousDispatchInterval = System.getProperty(RtRayTracingPipeline.FRAME_DISPATCH_INTERVAL_PROPERTY);
        String previousReadbackInterval = System.getProperty(RtRayTracingPipeline.FRAME_READBACK_INTERVAL_PROPERTY);
        try {
            System.clearProperty(RtRayTracingPipeline.FRAME_DISPATCH_INTERVAL_PROPERTY);
            System.clearProperty(RtRayTracingPipeline.FRAME_READBACK_INTERVAL_PROPERTY);
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(false, false, false, false)
                            == RtRayTracingPipeline.DEFAULT_FRAME_DISPATCH_INTERVAL,
                    "background RT dispatch should use the conservative default cadence"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(true, false, false, false)
                            == RtRayTracingPipeline.DEFAULT_FRAME_DISPATCH_INTERVAL,
                    "temporary presentation readback diagnostics must not silently force every-frame dispatch"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(true, false, true, false)
                            == RtRayTracingPipeline.DEFAULT_VISUAL_EXPERIMENT_FRAME_DISPATCH_INTERVAL,
                    "explicit visual experiments should default to every-frame RT dispatch"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(true, true, false, false)
                            == RtRayTracingPipeline.DEFAULT_VISUAL_EXPERIMENT_FRAME_DISPATCH_INTERVAL,
                    "render replacement should default to every-frame RT dispatch"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(false, false, false, true)
                            == RtRayTracingPipeline.DEFAULT_GPU_SHARED_PRESENTATION_FRAME_DISPATCH_INTERVAL,
                    "GPU shared presentation should use the visible shared-frame cadence"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(false, true, false, true)
                            == RtRayTracingPipeline.DEFAULT_GPU_SHARED_PRESENTATION_FRAME_DISPATCH_INTERVAL,
                    "GPU shared render replacement should attempt fresh visible frames without building a queue"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(false, false, true, true)
                            == RtRayTracingPipeline.DEFAULT_GPU_SHARED_PRESENTATION_FRAME_DISPATCH_INTERVAL,
                    "GPU shared visual experiments should attempt fresh visible frames without building a queue"
            );
            String previousReplacement = System.getProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
            String previousSmokeLimit = System.getProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY);
            try {
                System.setProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, "true");
                System.setProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, "1200");
                require(
                        RtRayTracingPipeline.frameDispatchIntervalByProperties(false, true, false, true)
                                == RtRayTracingPipeline.DEFAULT_GPU_SHARED_PRESENTATION_FRAME_DISPATCH_INTERVAL,
                        "1000+ FPS GPU-shared smoke must retain per-frame RT submission cadence"
                );
            } finally {
                restoreProperty(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY, previousReplacement);
                restoreProperty(MinecraftFramePacingPolicy.SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY, previousSmokeLimit);
            }
            require(
                    RtRayTracingPipeline.frameReadbackIntervalByProperties(true, true, true, true, true)
                            == RtRayTracingPipeline.DEFAULT_GPU_SHARED_VISUAL_DIAGNOSTIC_READBACK_INTERVAL,
                    "GPU shared visual smoke should prove readback once without turning presentation into a CPU copy loop"
            );
            require(
                    RtRayTracingPipeline.frameReadbackIntervalByProperties(true, true, false, true, true)
                            == RtRayTracingPipeline.DEFAULT_EXPLICIT_FRAME_READBACK_INTERVAL,
                    "CPU visual presentation still needs explicit readback sampling"
            );
            require(
                    RtRayTracingPipeline.frameReadbackIntervalByProperties(false, true, false, false, false)
                            == RtRayTracingPipeline.DEFAULT_PRESENTATION_DIAGNOSTIC_READBACK_INTERVAL,
                    "presentation gate diagnostics should default to low-frequency CPU readback"
            );
            require(
                    RtRayTracingPipeline.frameReadbackIntervalByProperties(false, true, false, false, true)
                            == RtRayTracingPipeline.DEFAULT_VISUAL_EXPERIMENT_READBACK_INTERVAL,
                    "explicit visual experiments may sample every throttled RT dispatch"
            );
            require(
                    RtRayTracingPipeline.frameReadbackIntervalByProperties(false, false, false, true, false)
                            == RtRayTracingPipeline.DEFAULT_VISUAL_EXPERIMENT_READBACK_INTERVAL,
                    "render replacement needs fresh CPU snapshots until shared-image presentation exists"
            );
            require(
                    RtRayTracingPipeline.presentationFreshnessDispatchWatermark(
                            RtRayTracingPipeline.DEFAULT_GPU_SHARED_PRESENTATION_FRAME_DISPATCH_INTERVAL
                    ) == 10L,
                    "every-frame visible RT dispatch should still catch up before the presentation freshness fence"
            );
            require(
                    !RtRayTracingPipeline.shouldBypassFrameDispatchInterval(false),
                    "presentation gate warmup must not bypass cadence unless freshness catch-up says the held front buffer is aging out"
            );
            require(
                    !RtRayTracingPipeline.shouldDispatchForPresentationFreshness(105L, 100L, -1L, 4),
                    "fresh completed shared frame should allow cadence-based reuse"
            );
            require(
                    RtRayTracingPipeline.shouldDispatchForPresentationFreshness(106L, 100L, -1L, 4),
                    "completed shared frame at the freshness watermark should force a catch-up dispatch"
            );
            require(
                    !RtRayTracingPipeline.shouldDispatchForPresentationFreshness(106L, 100L, 104L, 4),
                    "already queued newer frame should prevent catch-up over-submission"
            );
            require(
                    RtRayTracingPipeline.shouldDispatchForPresentationFreshness(106L, -1L, -1L, 4),
                    "visible RT must dispatch immediately when no completed or queued frame exists"
            );

            System.setProperty(RtRayTracingPipeline.FRAME_DISPATCH_INTERVAL_PROPERTY, "1");
            System.setProperty(RtRayTracingPipeline.FRAME_READBACK_INTERVAL_PROPERTY, "2");
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(true, false, true, false) == 1,
                    "explicit dispatch interval should allow bounded deep-diagnostic runs"
            );
            require(
                    RtRayTracingPipeline.frameReadbackIntervalByProperties(false, true, false, false, false) == 2,
                    "explicit readback interval should allow bounded deep-diagnostic runs"
            );

            System.setProperty(RtRayTracingPipeline.FRAME_DISPATCH_INTERVAL_PROPERTY, "0");
            System.setProperty(RtRayTracingPipeline.FRAME_READBACK_INTERVAL_PROPERTY, "bad");
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(true, false, true, false)
                            == RtRayTracingPipeline.DEFAULT_VISUAL_EXPERIMENT_FRAME_DISPATCH_INTERVAL,
                    "invalid dispatch interval should fall back to the visual experiment default"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(true, false, false, false)
                            == RtRayTracingPipeline.DEFAULT_FRAME_DISPATCH_INTERVAL,
                    "invalid diagnostic dispatch interval should fall back to the conservative default"
            );
            require(
                    RtRayTracingPipeline.frameReadbackIntervalByProperties(false, true, false, false, false)
                            == RtRayTracingPipeline.DEFAULT_PRESENTATION_DIAGNOSTIC_READBACK_INTERVAL,
                    "invalid readback interval should fall back to the safe default"
            );

            require(
                    !RtRayTracingPipeline.shouldCaptureFrameReadback(false, 0L, 8),
                    "disabled readback must not capture even on the first dispatch"
            );
            require(
                    RtRayTracingPipeline.shouldCaptureFrameReadback(true, 1L, 1),
                    "default readback cadence should capture every throttled diagnostic dispatch"
            );
            require(
                    RtRayTracingPipeline.shouldCaptureFrameReadback(true, 0L, 8),
                    "first enabled dispatch should capture a diagnostic snapshot immediately"
            );
            require(
                    !RtRayTracingPipeline.shouldCaptureFrameReadback(true, 1L, 8),
                    "readback should be skipped between sampled dispatches"
            );
            require(
                    RtRayTracingPipeline.shouldCaptureFrameReadback(true, 7L, 8),
                    "eighth enabled dispatch should refresh the diagnostic snapshot"
            );
            require(
                    !RtRayTracingPipeline.shouldCaptureFrameReadback(true, 8L, 8),
                    "readback cadence should restart after a sampled dispatch"
            );
            require(
                    RtRayTracingPipeline.shouldCaptureFrameReadback(true, 15L, 8),
                    "readback cadence should remain stable over multiple periods"
            );
            require(
                    RtRayTracingPipeline.shouldCaptureFrameReadback(true, 2L, 8, 10_000L, 22L),
                    "large frame-state sequence jumps should force a fresh diagnostic readback"
            );
            require(
                    !RtRayTracingPipeline.shouldCaptureFrameReadback(true, 2L, 8, 29L, 22L),
                    "sequence-age guard should not collapse bounded diagnostic sampling into per-frame readback"
            );
            require(
                    RtRayTracingPipeline.shouldCaptureFrameReadback(true, 2L, 8, 30L, 22L),
                    "sequence-age guard should refresh when the diagnostic snapshot reaches the configured lag"
            );
            require(
                    !RtRayTracingPipeline.shouldCaptureFrameReadback(false, 2L, 8, 10_000L, 22L),
                    "disabled readback must ignore sequence-age forcing"
            );
            require(
                    expectFailure(() -> RtRayTracingPipeline.shouldCaptureFrameReadback(true, -1L, 8))
                            instanceof IllegalArgumentException,
                    "negative completed dispatch count should be rejected"
            );
            require(
                    expectFailure(() -> RtRayTracingPipeline.shouldCaptureFrameReadback(true, 0L, 0))
                            instanceof IllegalArgumentException,
                    "non-positive readback interval should be rejected"
            );
        } finally {
            restoreProperty(RtRayTracingPipeline.FRAME_DISPATCH_INTERVAL_PROPERTY, previousDispatchInterval);
            restoreProperty(RtRayTracingPipeline.FRAME_READBACK_INTERVAL_PROPERTY, previousReadbackInterval);
        }
    }

    private static void boundsFrameResourceRingSizeForGpuToGpuOutput() {
        String previousRingSize = System.getProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY);
        String previousMaxPending = System.getProperty(RtRayTracingPipeline.FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY);
        try {
            System.clearProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY);
            System.clearProperty(RtRayTracingPipeline.FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY);
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties() == 3,
                    "default RT frame resource ring should keep a writable slot separate from the latest shared frame"
            );
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties(true, true, false) == 12,
                    "GPU-shared render replacement should use a deeper resident output ring by default"
            );
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties(true, false, true) == 12,
                    "GPU-shared visual output should keep enough slots for writer, presenter, and front-buffer hold"
            );
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties(true, false, false) == 3,
                    "GPU-shared allocation alone must not inflate non-visual background dispatches"
            );
            require(
                    RtRayTracingPipeline.maxPendingFrameSubmissionsByProperties(false, false, false, 3) == 3,
                    "background RT may use the whole small ring because it is not feeding visible presentation"
            );
            require(
                    RtRayTracingPipeline.maxPendingFrameSubmissionsByProperties(true, true, false, 12) == 3,
                    "GPU-shared render replacement should allow bounded UE-style render/RHI overlap"
            );
            require(
                    RtRayTracingPipeline.maxPendingFrameSubmissionsByProperties(true, false, true, 12) == 3,
                    "GPU-shared visual output should use the same bounded producer overlap as render replacement"
            );

            System.setProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, "1");
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties() == 2,
                    "frame resource ring must never shrink below double buffering"
            );

            System.setProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, "4");
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties() == 4,
                    "valid frame resource ring override should be accepted for heavy external gates"
            );
            System.setProperty(RtRayTracingPipeline.FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY, "4");
            require(
                    RtRayTracingPipeline.maxPendingFrameSubmissionsByProperties(true, true, false, 12) == 4,
                    "explicit max pending override should support deep diagnostic runs without changing the resident ring"
            );

            System.setProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, "64");
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties() == 24,
                    "frame resource ring override should allow heavy GPU-resident gates without runaway allocation"
            );
            System.setProperty(RtRayTracingPipeline.FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY, "64");
            require(
                    RtRayTracingPipeline.maxPendingFrameSubmissionsByProperties(true, true, false, 12) == 12,
                    "max pending override must be clamped to the resident frame slot count"
            );

            System.setProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, "bad");
            System.setProperty(RtRayTracingPipeline.FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY, "bad");
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties() == 3,
                    "invalid frame resource ring override should fall back to the default"
            );
            require(
                    RtRayTracingPipeline.maxPendingFrameSubmissionsByProperties(true, true, false, 12) == 3,
                    "invalid max pending override should fall back to the bounded visible producer default"
            );
        } finally {
            restoreProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, previousRingSize);
            restoreProperty(RtRayTracingPipeline.FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY, previousMaxPending);
        }
    }

    private static void keepsDescriptorGenerationProgressIndependentFromFrameBacklog() {
        require(
                RtRayTracingPipeline.descriptorSetCountForFrameSlots(24) == 48,
                "every output slot must own two immutable descriptor generations"
        );
        require(
                RtRayTracingPipeline.stageableDescriptorIndex(new long[]{7L, 7L}, 0) == 1,
                "an in-flight descriptor must leave the second generation writable"
        );
        require(
                RtRayTracingPipeline.stageableDescriptorIndex(new long[]{8L, 3L}, -1) == 1,
                "an idle descriptor bank should overwrite its oldest generation first"
        );
        require(
                RtRayTracingPipeline.frameBoundResourceRetirementGeneration(9L, 7L) == 6L,
                "resource retirement must stop before the oldest in-flight descriptor generation"
        );
        require(
                RtRayTracingPipeline.frameBoundResourceRetirementGeneration(9L, -1L) == 9L,
                "an empty frame queue should release every active descriptor generation"
        );
        require(
                expectFailure(() -> RtRayTracingPipeline.stageableDescriptorIndex(new long[]{1L}, 0))
                        instanceof IllegalArgumentException,
                "single-buffered descriptor ownership must be rejected"
        );
    }

    private static void forcesImmutableMaterialBuffersWhileFramesAreInFlight() {
        RtSceneMaterialTable.Snapshot previous = RtSceneMaterialTable.Snapshot.fromSectionMaterials(
                List.of(stressSectionMaterial(11, 4)),
                1L
        );
        RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromSectionMaterials(
                List.of(stressSectionMaterial(12, 4)),
                2L
        );
        RtSceneMaterialTable.MaterialBufferUploadPlan initial = RtSceneMaterialTable.materialBufferUploadPlan(
                RtSceneMaterialTable.Snapshot.empty(),
                previous,
                0L,
                0L,
                0L,
                0L
        );
        RtSceneMaterialTable.MaterialBufferUploadPlan immutable = RtSceneMaterialTable.materialBufferUploadPlan(
                previous,
                next,
                initial.requiredSectionBytes(),
                initial.requiredFaceBytes(),
                initial.requiredTextureRecordBytes(),
                initial.requiredTexturePixelBytes(),
                false
        );
        require(!immutable.inPlace(),
                "in-flight material generations must never be overwritten in place");
        require(immutable.materialBuffersChanged(),
                "in-flight material updates must publish a new immutable buffer generation");
        require(immutable.copiedPreviousBytes() > 0L,
                "immutable incremental uploads must preserve unchanged material records");
    }

    private static void gatesStableFrameReadinessBeforeBuildingActiveSceneView() {
        require(!VulkanRtDeviceContext.shouldEvaluateStableFramePath(true),
                "terrain work must enter the dirty scene scheduler without building stable-frame readiness");
        require(VulkanRtDeviceContext.shouldEvaluateStableFramePath(false),
                "terrain-clean frames must retain the full stable-frame readiness validation");
    }

    private static void keepsBoundDisplayGenerationLiveUntilConvergenceCadence() {
        require(VulkanRtDeviceContext.classifyDisplayLane(
                        true, true, false, false, false, false,
                        7L, 7L, 11L, 11L, 100L, 101L)
                        == VulkanRtDeviceContext.DisplayLaneDecision.ELIGIBLE,
                "the display lane classifier must expose its eligible result");
        require(VulkanRtDeviceContext.classifyDisplayLane(
                        false, false, true, true, true, true,
                        7L, 8L, 11L, 12L, 101L, 101L)
                        == VulkanRtDeviceContext.DisplayLaneDecision.TERRAIN_UNSAFE,
                "display-lane rejection classification must be mutually exclusive and priority ordered");
        require(VulkanRtDeviceContext.classifyDisplayLane(
                        true, true, false, true, true, true,
                        7L, 8L, 11L, 12L, 101L, 101L)
                        == VulkanRtDeviceContext.DisplayLaneDecision.PENDING_SCENE_BIND,
                "pending resource publication must outrank later structure and cadence failures");
        require(VulkanRtDeviceContext.classifyDisplayLane(
                        true, true, false, false, false, false,
                        7L, 8L, 11L, 12L, 100L, 101L)
                        == VulkanRtDeviceContext.DisplayLaneDecision.ELIGIBLE,
                "a newer dynamic successor must not starve the immutable bound display generation");
        require(VulkanRtDeviceContext.displayLaneEligible(
                        true, true, false, false, false, false,
                        7L, 7L, 11L, 11L, 100L, 101L),
                "a structure-stable bound scene may dispatch before the next convergence deadline");
        require(!VulkanRtDeviceContext.displayLaneEligible(
                        false, true, false, false, false, false,
                        7L, 7L, 11L, 11L, 100L, 101L),
                "terrain work must never be hidden behind the display lane");
        require(!VulkanRtDeviceContext.displayLaneEligible(
                        true, false, false, false, false, false,
                        7L, 7L, 11L, 11L, 100L, 101L),
                "the display lane requires an already-bound world TLAS");
        require(!VulkanRtDeviceContext.displayLaneEligible(
                        true, true, true, false, false, false,
                        7L, 7L, 11L, 11L, 100L, 101L),
                "interactive world updates must converge immediately");
        require(!VulkanRtDeviceContext.displayLaneEligible(
                        true, true, false, true, false, false,
                        7L, 7L, 11L, 11L, 100L, 101L),
                "a pending world bind must not be bypassed");
        require(!VulkanRtDeviceContext.displayLaneEligible(
                        true, true, false, false, true, false,
                        7L, 7L, 11L, 11L, 100L, 101L),
                "a pending material bind must not be bypassed");
        require(!VulkanRtDeviceContext.displayLaneEligible(
                        true, true, false, false, false, true,
                        7L, 7L, 11L, 11L, 100L, 101L),
                "a deferred world bind must not be bypassed");
        require(VulkanRtDeviceContext.displayLaneEligible(
                        true, true, false, false, false, false,
                        7L, 8L, 11L, 11L, 100L, 101L),
                "dynamic topology changes must converge in the background without suppressing display");
        require(VulkanRtDeviceContext.displayLaneEligible(
                        true, true, false, false, false, false,
                        7L, 7L, 11L, 12L, 100L, 101L),
                "dynamic geometry changes must converge in the background without suppressing display");
        require(!VulkanRtDeviceContext.displayLaneEligible(
                        true, true, false, false, false, false,
                        7L, 7L, 11L, 11L, 101L, 101L),
                "the convergence deadline must force one full scheduler pass");
    }

    private static void gatesPreBuildReadinessToRemovalSafetyChecks() {
        SectionKey key = new SectionKey(0, 4, 0);
        RendererFrameUpdate streaming = frameUpdateForBatch(
                sourceTaggedBatch(SceneUpdateBatch.sourceFlagsForChunkStreaming(), key),
                frameState(940L),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
        require(!VulkanRtDeviceContext.preBuildDispatchRequiresReadiness(streaming),
                "ordinary chunk streaming must not build the active RT view for a readiness value it never reads");

        RendererFrameUpdate removal = frameUpdateForBatch(
                streamingRemovalBatch(key),
                frameState(941L),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
        require(VulkanRtDeviceContext.preBuildDispatchRequiresReadiness(removal),
                "section removal must retain world-TLAS coverage validation before pre-build dispatch");
    }

    private static void separatesActiveViewMaterialRefreshFromTopologyRebuild() {
        require(RtSectionBlasCache.activeViewRefresh(7L, 7L, 11L, 11L, false)
                        == RtSectionBlasCache.ActiveViewRefresh.HIT,
                "unchanged active-view inputs must retain the immutable snapshot");
        require(RtSectionBlasCache.activeViewRefresh(7L, 7L, 11L, 12L, false)
                        == RtSectionBlasCache.ActiveViewRefresh.MATERIAL_ONLY,
                "material-only changes must refresh FarField material state without rebuilding admission topology");
        require(RtSectionBlasCache.activeViewRefresh(7L, 8L, 11L, 12L, false)
                        == RtSectionBlasCache.ActiveViewRefresh.TOPOLOGY,
                "geometry changes must rebuild active BLAS instances and coverage");
        require(RtSectionBlasCache.activeViewRefresh(7L, 7L, 11L, 12L, true)
                        == RtSectionBlasCache.ActiveViewRefresh.TOPOLOGY,
                "view changes must rebuild distance admission and coverage");

        SectionKey center = new SectionKey(0, 4, 0);
        RendererViewState first = new RendererViewState(13L, true, true, 0, 4, 0, List.of(center));
        RendererViewState revisionOnly = new RendererViewState(14L, true, true, 0, 4, 0, List.of(center));
        require(RtSectionBlasCache.sameAdmissionInputs(first, revisionOnly),
                "publication revision alone must not invalidate active-view admission");
        RendererViewState movedSection = new RendererViewState(15L, true, true, 1, 4, 0, List.of(center));
        require(!RtSectionBlasCache.sameAdmissionInputs(first, movedSection),
                "crossing a camera section boundary must recompute distance admission");
        RendererViewState changedVisibility = new RendererViewState(
                16L,
                true,
                true,
                0,
                4,
                0,
                List.of(center, new SectionKey(1, 4, 0))
        );
        require(!RtSectionBlasCache.sameAdmissionInputs(first, changedVisibility),
                "a changed authoritative visible set must recompute admission and coverage");
    }

    private static void auditsEveryPersistentTlasInputCacheMissCause() {
        RtSectionBlasCache.TlasBuildInput cachedInput = new RtSectionBlasCache.TlasBuildInput(
                1L,
                1L,
                List.of(),
                List.of(),
                RtSceneMaterialTable.Snapshot.empty(),
                0,
                0L,
                0L,
                0,
                0,
                0
        );
        Object activeView = new Object();
        require(RtSectionBlasCache.tlasBuildInputCurrent(
                        cachedInput, activeView, activeView,
                        3L, 3L, 5L, 5L, 7L, 7L, 11L, 11L,
                        13, 13, 17L, 17L, 19L, 19L),
                "unchanged persistent TLAS input fields must retain the cached immutable snapshot");

        Object successorView = new Object();
        int[] singleCauseMasks = {
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, successorView,
                        3L, 3L, 5L, 5L, 7L, 7L, 11L, 11L,
                        13, 13, 17L, 17L, 19L, 19L),
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, activeView,
                        3L, 4L, 5L, 5L, 7L, 7L, 11L, 11L,
                        13, 13, 17L, 17L, 19L, 19L),
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, activeView,
                        3L, 3L, 5L, 6L, 7L, 7L, 11L, 11L,
                        13, 13, 17L, 17L, 19L, 19L),
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, activeView,
                        3L, 3L, 5L, 5L, 7L, 8L, 11L, 11L,
                        13, 13, 17L, 17L, 19L, 19L),
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, activeView,
                        3L, 3L, 5L, 5L, 7L, 7L, 11L, 12L,
                        13, 13, 17L, 17L, 19L, 19L),
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, activeView,
                        3L, 3L, 5L, 5L, 7L, 7L, 11L, 11L,
                        13, 14, 17L, 17L, 19L, 19L),
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, activeView,
                        3L, 3L, 5L, 5L, 7L, 7L, 11L, 11L,
                        13, 13, 17L, 18L, 19L, 19L),
                RtSectionBlasCache.tlasBuildInputMissMask(
                        cachedInput, activeView, activeView,
                        3L, 3L, 5L, 5L, 7L, 7L, 11L, 11L,
                        13, 13, 17L, 17L, 19L, 20L)
        };
        int allCauseMask = 0;
        for (int causeMask : singleCauseMasks) {
            require(Integer.bitCount(causeMask) == 1,
                    "each persistent TLAS input invalidator must own exactly one audit bit");
            require((allCauseMask & causeMask) == 0,
                    "persistent TLAS input invalidators must not alias the same audit bit");
            allCauseMask |= causeMask;
        }
        int combinedMask = RtSectionBlasCache.tlasBuildInputMissMask(
                cachedInput, activeView, successorView,
                3L, 4L, 5L, 6L, 7L, 8L, 11L, 12L,
                13, 14, 17L, 18L, 19L, 20L
        );
        require(combinedMask == allCauseMask,
                "one cache miss must preserve every simultaneously changed TLAS input reason");
        require(Integer.bitCount(RtSectionBlasCache.tlasBuildInputMissMask(
                        null, activeView, successorView,
                        3L, 4L, 5L, 6L, 7L, 8L, 11L, 12L,
                        13, 14, 17L, 18L, 19L, 20L)) == 1,
                "a cold cache must report one cold-start reason instead of stale field comparisons");
    }

    private static void invalidatesSectionContentRevisionSnapshotOnEveryOwnershipChange() {
        Object view = new Object();
        Object successorView = new Object();
        require(RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, view, 3L, 3L, 5L, 5L, 7L, 7L),
                "unchanged active-view and resource generations must reuse the revision map");
        require(!RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, successorView, 3L, 3L, 5L, 5L, 7L, 7L),
                "a successor active-view identity must rebuild the revision map");
        require(!RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, view, 3L, 4L, 5L, 5L, 7L, 7L),
                "scene topology changes must rebuild the revision map");
        require(!RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, view, 3L, 3L, 5L, 6L, 7L, 7L),
                "BLAS geometry changes must rebuild the revision map");
        require(!RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, view, 3L, 3L, 5L, 5L, 7L, 8L),
                "material/content changes must rebuild the revision map");

        Map<SectionKey, Long> immutable = Map.of(new SectionKey(0, 4, 0), 9L);
        require(Map.copyOf(immutable) == immutable,
                "downstream Map.copyOf contracts must retain the cached JDK immutable map identity");
    }

    private static void canonicalizesRendererViewSectionsWithoutRepeatedSorting() {
        SectionKey first = new SectionKey(-1, 4, 0);
        SectionKey second = new SectionKey(0, 4, 0);
        List<SectionKey> canonical = RendererViewState.canonicalVisibleSections(List.of(first, second));
        require(canonical.equals(List.of(first, second)),
                "already canonical view sections must retain their stable order");
        List<SectionKey> normalized = RendererViewState.canonicalVisibleSections(
                List.of(second, first, second)
        );
        require(normalized.equals(List.of(first, second)),
                "non-canonical view sections must still be sorted and deduplicated");
    }

    private static void promotesReusableMaterialBufferPoolTowardCapacityHighWater() {
        RtSceneMaterialTable.MaterialBufferCapacity small =
                new RtSceneMaterialTable.MaterialBufferCapacity(64, 128, 64, 64);
        RtSceneMaterialTable.MaterialBufferCapacity medium =
                new RtSceneMaterialTable.MaterialBufferCapacity(128, 256, 64, 128);
        RtSceneMaterialTable.MaterialBufferCapacity large =
                new RtSceneMaterialTable.MaterialBufferCapacity(256, 512, 128, 256);
        require(
                RtSceneMaterialTable.reusablePoolReplacementIndex(List.of(small, medium), large) == 0,
                "a full pool must evict its smallest component-wise dominated generation"
        );
        require(
                RtSceneMaterialTable.reusablePoolReplacementIndex(List.of(medium, large), small) == -1,
                "a smaller retired generation must not evict a more reusable high-water generation"
        );
        RtSceneMaterialTable.MaterialBufferCapacity faceHeavy =
                new RtSceneMaterialTable.MaterialBufferCapacity(64, 1_024, 64, 64);
        RtSceneMaterialTable.MaterialBufferCapacity textureHeavy =
                new RtSceneMaterialTable.MaterialBufferCapacity(64, 128, 1_024, 64);
        require(
                RtSceneMaterialTable.reusablePoolReplacementIndex(List.of(textureHeavy), faceHeavy) == -1,
                "total bytes must not hide an incompatible texture-capacity regression"
        );
        require(
                RtSceneMaterialTable.reusablePoolReplacementIndex(List.of(large), large) == -1,
                "equal generations already provide the same reuse value and must not churn"
        );
        require(
                expectFailure(() -> new RtSceneMaterialTable.MaterialBufferCapacity(0, 1, 1, 1))
                        instanceof IllegalArgumentException,
                "zero-sized capacity metadata must be rejected"
        );
    }

    private static void declaresEveryPersistentMaterialBufferCopyRole() {
        int usage = RtSceneMaterialTable.materialStorageBufferUsageFlags();
        require((usage & VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT) != 0,
                "material generations must remain shader storage buffers");
        require((usage & VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT) != 0,
                "material generations must accept incremental staging uploads");
        require((usage & VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT) != 0,
                "material generations copied during resize must declare the Vulkan source role");
    }

    private static void appliesStableFrameBackpressureOnlyAtSubmissionCapacity() {
        require(
                !VulkanRtDeviceContext.shouldApplyStableFrameSubmissionBackpressure(true, true, 0L, 2L),
                "pending GPU work must not serialize a frame ring that still has submission capacity"
        );
        require(
                VulkanRtDeviceContext.shouldApplyStableFrameSubmissionBackpressure(false, true, 0L, 2L),
                "a saturated resident frame ring should apply bounded producer backpressure"
        );
        require(
                !VulkanRtDeviceContext.shouldApplyStableFrameSubmissionBackpressure(false, true, 2L, 2L),
                "stale pending work must keep polling the full scheduler instead of being hidden"
        );
        require(
                !VulkanRtDeviceContext.shouldApplyStableFrameSubmissionBackpressure(false, false, 0L, 2L),
                "an idle GPU queue must never trigger stable-frame backpressure"
        );
        require(
                expectFailure(() -> VulkanRtDeviceContext.shouldApplyStableFrameSubmissionBackpressure(
                        false,
                        true,
                        -1L,
                        2L
                )) instanceof IllegalArgumentException,
                "negative pending frame ages must be rejected"
        );
    }

    private static void gatesPresentationReadbackWithoutDisablingDiagnostics() {
        require(
                !RtRayTracingPipeline.shouldRequirePresentationEligibleForFrameDispatch(false, false, false, false),
                "background RT dispatch should keep its normal diagnostic cadence"
        );
        require(
                !RtRayTracingPipeline.shouldRequirePresentationEligibleForFrameDispatch(true, true, true, true),
                "explicit readback is a diagnostic override and must not be hidden behind presentation readiness"
        );
        require(
                RtRayTracingPipeline.shouldRequirePresentationEligibleForFrameDispatch(false, true, false, false),
                "presentation readback should wait for scene readiness instead of stalling every frame"
        );
        require(
                RtRayTracingPipeline.shouldRequirePresentationEligibleForFrameDispatch(false, false, true, false),
                "GPU shared presentation should wait for scene readiness without requiring CPU readback"
        );
        require(
                !RtRayTracingPipeline.shouldRequirePresentationEligibleForFrameDispatch(false, false, false, true),
                "render replacement must keep dispatching so RT output can recover instead of clearing to a blocked frame"
        );
        require(
                RtRayTracingPipeline.shouldDispatchPresentationGateProbe(1L, 60),
                "the first gated frame should still probe so diagnostics can discover scene output"
        );
        require(
                !RtRayTracingPipeline.shouldDispatchPresentationGateProbe(59L, 60),
                "gated presentation probes should be throttled between intervals"
        );
        require(
                RtRayTracingPipeline.shouldDispatchPresentationGateProbe(60L, 60),
                "gated presentation probes should periodically refresh readiness diagnostics"
        );
    }

    private static void keepsSharedFrameAvailableDuringBackBufferDispatch() {
        require(
                RtRayTracingPipeline.sharedFrameAvailable(false, false, 42L, true),
                "completed shared front buffer must remain presentable while a different back buffer dispatch is pending"
        );
        require(
                !RtRayTracingPipeline.sharedFrameAvailable(false, true, 42L, true),
                "shared frame must not present when the pending dispatch writes the same image"
        );
        require(
                !RtRayTracingPipeline.sharedFrameAvailable(false, false, -1L, true),
                "shared frame must not present before the first completed RT frame"
        );
        require(
                !RtRayTracingPipeline.sharedFrameAvailable(false, false, 42L, false),
                "shared frame must not present from non-exportable image memory"
        );
        require(
                !RtRayTracingPipeline.sharedFrameAvailable(true, false, 42L, true),
                "closed pipeline must not expose shared frame handles"
        );
    }

    private static void enforcesFrameSlotOwnershipTransitions() {
        RtRayTracingPipeline.FrameSlotState state = RtRayTracingPipeline.FrameSlotState.WRITABLE;
        state = RtRayTracingPipeline.transitionFrameSlotState(
                state,
                RtRayTracingPipeline.FrameSlotEvent.BEGIN_WRITE
        );
        require(state == RtRayTracingPipeline.FrameSlotState.WRITING,
                "writer acquisition must move a frame slot to WRITING");
        state = RtRayTracingPipeline.transitionFrameSlotState(
                state,
                RtRayTracingPipeline.FrameSlotEvent.COMPLETE_WRITE
        );
        require(state == RtRayTracingPipeline.FrameSlotState.COMPLETED,
                "GPU completion must move a frame slot to COMPLETED");
        state = RtRayTracingPipeline.transitionFrameSlotState(
                state,
                RtRayTracingPipeline.FrameSlotEvent.PRESENT
        );
        require(state == RtRayTracingPipeline.FrameSlotState.PRESENTED,
                "successful external blit must move a frame slot to PRESENTED");
        state = RtRayTracingPipeline.transitionFrameSlotState(
                state,
                RtRayTracingPipeline.FrameSlotEvent.RELEASE_PRESENTED_TO_WRITABLE
        );
        require(state == RtRayTracingPipeline.FrameSlotState.WRITABLE,
                "only replacement of the presented frame may return its slot to WRITABLE");
        require(
                expectFailure(() -> RtRayTracingPipeline.transitionFrameSlotState(
                        RtRayTracingPipeline.FrameSlotState.PRESENTED,
                        RtRayTracingPipeline.FrameSlotEvent.BEGIN_WRITE
                )) instanceof IllegalStateException,
                "a presented frame slot must never be reacquired as a writer"
        );
        require(
                expectFailure(() -> RtRayTracingPipeline.transitionFrameSlotState(
                        RtRayTracingPipeline.FrameSlotState.WRITABLE,
                        RtRayTracingPipeline.FrameSlotEvent.PRESENT
                )) instanceof IllegalStateException,
                "an uncompleted frame slot must never be published to the presenter"
        );
    }

    private static void retainsExportedSharedSlotsUntilPresentationAcknowledgement() {
        require(
                RtRayTracingPipeline.retainsCompletedFrameForSharedPresentation(false, true),
                "an exported shared slot must survive newer GPU completions until GL consumption is acknowledged"
        );
        require(
                RtRayTracingPipeline.retainsCompletedFrameForSharedPresentation(true, false),
                "the committed shared front must remain retained while later frames render"
        );
        require(
                !RtRayTracingPipeline.retainsCompletedFrameForSharedPresentation(false, false),
                "an unexported superseded completion should return to the writable ring"
        );
    }

    private static void snapshotsDispatchSectionKeysBeforeAsyncCompletion() {
        SectionKey dispatchedSection = new SectionKey(0, 4, 0);
        SectionKey laterStreamingSection = new SectionKey(40, 4, 40);
        Set<SectionKey> boundSections = new LinkedHashSet<>(Set.of(dispatchedSection));
        Set<SectionKey> dispatchSnapshot = RtRayTracingPipeline.snapshotFrameSectionKeys(boundSections);

        boundSections.clear();
        boundSections.add(laterStreamingSection);
        require(
                dispatchSnapshot.equals(Set.of(dispatchedSection)),
                "completed shared frame must retain the exact section keys bound at dispatch time"
        );
        RuntimeException mutationFailure = expectFailure(() -> dispatchSnapshot.add(laterStreamingSection));
        require(
                mutationFailure instanceof UnsupportedOperationException,
                "dispatch section-key snapshot must be immutable across asynchronous completion"
        );
    }

    private static void requiresExternalMemoryAndSemaphoreForSharedPresentation() {
        require(
                VulkanRtDeviceContext.sharedPresentationReady(true, true, true),
                "GPU shared presentation should be ready only when interop, memory, and semaphore probes all pass"
        );
        require(
                !VulkanRtDeviceContext.sharedPresentationReady(false, true, true),
                "GPU shared presentation must stay disabled when external interop is not a candidate"
        );
        require(
                !VulkanRtDeviceContext.sharedPresentationReady(true, false, true),
                "GPU shared presentation must stay disabled when Vulkan external memory is unavailable"
        );
        require(
                !VulkanRtDeviceContext.sharedPresentationReady(true, true, false),
                "GPU shared presentation must stay disabled when Vulkan external semaphore sync is unavailable"
        );
    }

    private static void tracksSharedFrameSyncHandleType() {
        require(
                RtRayTracingPipeline.sharedFrameSyncHandleType(0L, 0x10) == 0,
                "missing sync handle should clear the exported sync handle type"
        );
        require(
                RtRayTracingPipeline.sharedFrameSyncHandleType(1234L, 0x10) == 0x10,
                "present sync handle should preserve the exported semaphore handle type"
        );
        require(
                expectFailure(() -> RtRayTracingPipeline.sharedFrameSyncHandleType(1234L, 0))
                        instanceof IllegalArgumentException,
                "present sync handle without a handle type should be rejected"
        );
    }

    private static void disablesPerFrameExternalSemaphoresByDefault() {
        String previous = System.getProperty(RtRayTracingPipeline.FRAME_EXTERNAL_SEMAPHORE_ENABLED_PROPERTY);
        try {
            System.clearProperty(RtRayTracingPipeline.FRAME_EXTERNAL_SEMAPHORE_ENABLED_PROPERTY);
            require(
                    !RtRayTracingPipeline.externalFrameSemaphoreEnabled(),
                    "per-frame external semaphores should be opt-in while fence-satisfied shared frames are the stable path"
            );
            System.setProperty(RtRayTracingPipeline.FRAME_EXTERNAL_SEMAPHORE_ENABLED_PROPERTY, "true");
            require(
                    RtRayTracingPipeline.externalFrameSemaphoreEnabled(),
                    "explicit external semaphore property should enable focused interop validation runs"
            );
        } finally {
            restoreProperty(RtRayTracingPipeline.FRAME_EXTERNAL_SEMAPHORE_ENABLED_PROPERTY, previous);
        }
    }

    private static void resolvesFrameOutputExtentForPresentation() {
        RtRayTracingPipeline.FrameOutputConfig backgroundConfig =
                RtRayTracingPipeline.frameOutputConfig(0, 0, 1280 * 720, false);
        require(
                backgroundConfig.resolve(frameState(124L, 1920, 1080)).equals(new RtRayTracingPipeline.FrameOutputExtent(320, 180)),
                "background RT output should keep the conservative default extent"
        );

        RtRayTracingPipeline.FrameOutputConfig presentationConfig =
                RtRayTracingPipeline.frameOutputConfig(0, 0, 854 * 480, true);
        require(
                presentationConfig.initialExtent().equals(new RtRayTracingPipeline.FrameOutputExtent(854, 480)),
                "visible RT output should start from the high-FPS internal budget instead of the tiny diagnostic extent"
        );
        require(
                presentationConfig.resolve(frameState(125L, 1920, 1080)).equals(new RtRayTracingPipeline.FrameOutputExtent(853, 480)),
                "presentation output should downscale large render targets while CPU readback presentation is temporary"
        );
        require(
                presentationConfig.resolve(frameState(126L, 854, 480)).equals(new RtRayTracingPipeline.FrameOutputExtent(854, 480)),
                "presentation output should not upscale or distort a target already within budget"
        );

        String previousWidth = System.getProperty(RtRayTracingPipeline.FRAME_OUTPUT_WIDTH_PROPERTY);
        String previousHeight = System.getProperty(RtRayTracingPipeline.FRAME_OUTPUT_HEIGHT_PROPERTY);
        String previousMaxPixels = System.getProperty(RtRayTracingPipeline.FRAME_OUTPUT_MAX_PIXELS_PROPERTY);
        String previousPrimaryRayScale = System.getProperty(RtRayTracingPipeline.PRIMARY_RAY_UPSCALE_FACTOR_PROPERTY);
        try {
            System.clearProperty(RtRayTracingPipeline.FRAME_OUTPUT_WIDTH_PROPERTY);
            System.clearProperty(RtRayTracingPipeline.FRAME_OUTPUT_HEIGHT_PROPERTY);
            System.clearProperty(RtRayTracingPipeline.FRAME_OUTPUT_MAX_PIXELS_PROPERTY);
            System.clearProperty(RtRayTracingPipeline.PRIMARY_RAY_UPSCALE_FACTOR_PROPERTY);
            RtRayTracingPipeline.FrameOutputConfig defaultVisibleConfig =
                    RtRayTracingPipeline.frameOutputConfigByProperties(true);
            require(
                    defaultVisibleConfig.resolve(frameState(126L, 2560, 1494))
                            .equals(new RtRayTracingPipeline.FrameOutputExtent(2560, 1494)),
                    "default visible RT output must not blur 2560x1494 by silently downsampling"
            );
            require(
                    defaultVisibleConfig.resolve(frameState(127L, 5120, 2880))
                            .equals(new RtRayTracingPipeline.FrameOutputExtent(5120, 2880)),
                    "default visible RT output must follow high-resolution Minecraft targets without a hard-coded 4K cap"
            );
            require(
                    defaultVisibleConfig.primaryRayUpscaleFactor() == 1,
                    "visible primary rays must trace at native presentation resolution"
            );
            require(
                    defaultVisibleConfig.resolve(frameState(128L, 2560, 1440)).divideAndRoundUp(
                            defaultVisibleConfig.primaryRayUpscaleFactor()
                    ).equals(new RtRayTracingPipeline.FrameOutputExtent(2560, 1440)),
                    "2.5K visible RT must not downscale primary rays before presentation"
            );

            System.setProperty(RtRayTracingPipeline.PRIMARY_RAY_UPSCALE_FACTOR_PROPERTY, "4");
            require(
                    RtRayTracingPipeline.frameOutputConfigByProperties(true).primaryRayUpscaleFactor() == 1,
                    "visible RT must reject legacy downscale configuration"
            );
            require(
                    expectFailure(() -> RtRayTracingPipeline.frameOutputConfig(0, 0, 2560 * 1440, true, 2))
                            instanceof IllegalArgumentException,
                    "visible RT must reject explicit blurry primary-ray scaling"
            );
        } finally {
            restoreProperty(RtRayTracingPipeline.FRAME_OUTPUT_WIDTH_PROPERTY, previousWidth);
            restoreProperty(RtRayTracingPipeline.FRAME_OUTPUT_HEIGHT_PROPERTY, previousHeight);
            restoreProperty(RtRayTracingPipeline.FRAME_OUTPUT_MAX_PIXELS_PROPERTY, previousMaxPixels);
            restoreProperty(RtRayTracingPipeline.PRIMARY_RAY_UPSCALE_FACTOR_PROPERTY, previousPrimaryRayScale);
        }

        RtRayTracingPipeline.FrameOutputConfig highResolutionConfig =
                RtRayTracingPipeline.frameOutputConfig(0, 0, 3840 * 2160, true);
        require(
                highResolutionConfig.resolve(frameState(126L, 2560, 1494))
                        .equals(new RtRayTracingPipeline.FrameOutputExtent(2560, 1494)),
                "visible RT output should preserve native render-target resolution inside the default 4K-class budget"
        );

        RtRayTracingPipeline.FrameOutputConfig fixedFromWidth =
                RtRayTracingPipeline.frameOutputConfig(854, 0, 1280 * 720, true);
        require(
                fixedFromWidth.initialExtent().equals(new RtRayTracingPipeline.FrameOutputExtent(854, 480)),
                "single fixed width should infer the default 16:9 height"
        );
        require(
                fixedFromWidth.resolve(frameState(127L, 1920, 1080)).equals(new RtRayTracingPipeline.FrameOutputExtent(854, 480)),
                "explicit output size should take precedence over target-following"
        );
    }

    private static void summarizesRtFrameForegroundCoverage() {
        int background = RtSceneMaterialTable.missRgba8();
        byte[] bytes = new byte[3 * Integer.BYTES];
        putPixel(bytes, 0, background);
        putPixel(bytes, 1, background);
        putPixel(bytes, 2, rgba8(64, 128, 255, 255));

        RtFrameSnapshot snapshot = RtFrameSnapshot.capture(bytes, 3, 1, 5L, background);

        require(snapshot.backgroundPixels() == 2, "snapshot should count background pixels");
        require(snapshot.foregroundPixels() == 1, "snapshot should count foreground pixels");
        require(snapshot.uniqueSampledColors() >= 1, "snapshot should summarize sampled color diversity");
    }

    private static void defersSparseInitialWorldTlas() {
        RtSectionBlasCache.TlasBuildInput input = new RtSectionBlasCache.TlasBuildInput(
                9L,
                9L,
                List.of(new SectionKey(0, 0, 0)),
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                RtSceneMaterialTable.bootstrapSnapshot(),
                4,
                12L,
                2L,
                1,
                0,
                0
        );

        require(input.hasPendingSectionBuilds(), "test input should have pending backlog");
        require(input.instances().size() < 64, "test input should model sparse initial world data");
        require(
                RtWorldTlasCache.shouldDeferInitialBuild(
                        true,
                        input.instances().size(),
                        input.pendingSectionBuilds(),
                        64,
                        false
                ),
                "initial world TLAS should wait for enough sections while backlog exists"
        );
        require(
                !RtWorldTlasCache.shouldDeferInitialBuild(false, 1, 4, 64, false),
                "existing world TLAS should stay visible while later rebuilds are deferred"
        );
        require(
                !RtWorldTlasCache.shouldDeferInitialBuild(true, 1, 0, 64, false),
                "initial world TLAS should build sparse data when no backlog remains"
        );
        require(
                RtWorldTlasCache.shouldDeferInitialBuild(true, 64, 4, 64, false),
                "default initial world TLAS must not build throwaway revisions while RT BLAS backlog remains"
        );
        require(
                !RtWorldTlasCache.shouldDeferInitialBuild(true, 64, 4, 64, true),
                "diagnostic mode may build an initial streaming TLAS once the minimum useful section count is reached"
        );
    }

    private static void defersBackloggedStreamingWorldTlasWhenStreamingBuildsAreDisabled() {
        require(
                RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        120L,
                        520,
                        80,
                        1_000L,
                        2_000L,
                        96L,
                        64,
                        false
                ),
                "explicitly disabled streaming TLAS should wait while section BLAS backlog is still changing"
        );
        require(
                RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        220L,
                        520,
                        80,
                        1_000L,
                        2_000L,
                        96L,
                        64,
                        false
                ),
                "disabled streaming TLAS should ignore large revision deltas while backlog remains"
        );
        require(
                RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        120L,
                        600,
                        80,
                        1_000L,
                        2_000L,
                        96L,
                        64,
                        false
                ),
                "disabled streaming TLAS should ignore large instance deltas while backlog remains"
        );
        require(
                RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        120L,
                        520,
                        80,
                        2_000L,
                        2_000L,
                        96L,
                        64,
                        false
                ),
                "disabled streaming TLAS should ignore elapsed streaming intervals while backlog remains"
        );
        require(
                !RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        100L,
                        512,
                        0,
                        1_000L,
                        2_000L,
                        96L,
                        64,
                        false
                ),
                "drained backlog should always allow the final current TLAS rebuild"
        );
    }

    private static void coalescesBackloggedStreamingWorldTlasByDefault() {
        require(
                RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        120L,
                        520,
                        80,
                        1_000L,
                        2_000L,
                        96L,
                        64,
                        true
                ),
                "small streaming deltas should still coalesce while the interval has not elapsed"
        );
        require(
                !RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        220L,
                        520,
                        80,
                        1_000L,
                        2_000L,
                        96L,
                        64,
                        true
                ),
                "streaming TLAS may rebuild on large revision deltas before backlog drains"
        );
        require(
                !RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        120L,
                        600,
                        80,
                        1_000L,
                        2_000L,
                        96L,
                        64,
                        true
                ),
                "streaming TLAS may rebuild on large instance deltas before backlog drains"
        );
        require(
                !RtWorldTlasCache.shouldDeferStreamingRebuild(
                        100L,
                        512,
                        120L,
                        520,
                        80,
                        2_000L,
                        2_000L,
                        96L,
                        64,
                        true
                ),
                "streaming TLAS may rebuild after the streaming interval elapses"
        );
    }

    private static void doesNotCoalesceStableWorldTlasAcrossSectionMaterialRevision() {
        require(
                RtWorldTlasCache.shouldCoalesceStableUpdate(
                        true,
                        false,
                        100_000_000L,
                        42L,
                        42L,
                        7L,
                        7L,
                        1_000L,
                        2_000L
                ),
                "settled world TLAS may coalesce only when every renderer-owned revision is already built"
        );
        require(
                !RtWorldTlasCache.shouldCoalesceStableUpdate(
                        true,
                        false,
                        100_000_000L,
                        43L,
                        42L,
                        7L,
                        7L,
                        1_000L,
                        2_000L
                ),
                "section material/lighting/block edits must not be hidden behind the stable TLAS coalescer"
        );
        require(
                !RtWorldTlasCache.shouldCoalesceStableUpdate(
                        true,
                        false,
                        100_000_000L,
                        42L,
                        42L,
                        8L,
                        7L,
                        1_000L,
                        2_000L
                ),
                "dynamic scene edits must not be hidden behind the stable TLAS coalescer"
        );
        require(
                !RtWorldTlasCache.shouldCoalesceStableUpdate(
                        true,
                        false,
                        100_000_000L,
                        42L,
                        42L,
                        7L,
                        7L,
                        2_000L,
                        2_000L
                ),
                "stable TLAS coalescer must expire exactly at the configured next rebuild time"
        );
    }

    private static void predictsWorldTlasPresentationBlockBeforeSubmission() {
        RtSectionBlasCache.TlasBuildInput readyInput = new RtSectionBlasCache.TlasBuildInput(
                10L,
                10L,
                List.of(new SectionKey(0, 0, 0)),
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                RtSceneMaterialTable.bootstrapSnapshot(),
                0,
                0L,
                64L,
                1,
                0,
                0
        );
        require(
                RtSceneReadiness.READY_REASON.equals(RtWorldTlasCache.predictedFrameDispatchBlockReason(
                        readyInput,
                        RendererUpdateLoop.BacklogSnapshot.empty()
                )),
                "caught-up TLAS input should be predicted bindable"
        );

        RtSectionBlasCache.TlasBuildInput pendingRtInput = new RtSectionBlasCache.TlasBuildInput(
                11L,
                11L,
                List.of(new SectionKey(0, 0, 0)),
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                RtSceneMaterialTable.bootstrapSnapshot(),
                3,
                512L,
                64L,
                1,
                0,
                0
        );
        require(
                RtSceneReadiness.RT_SECTION_BUILDS_PENDING_REASON.equals(
                        RtWorldTlasCache.predictedFrameDispatchBlockReason(
                                pendingRtInput,
                                RendererUpdateLoop.BacklogSnapshot.empty()
                        )
                ),
                "pending RT BLAS work should be visible in TLAS bind prediction"
        );

        String rendererBacklogReason = RtWorldTlasCache.predictedFrameDispatchBlockReason(
                readyInput,
                new RendererUpdateLoop.BacklogSnapshot(1, 0, 0, 0, 4, 4, 4, 4, 4)
        );
        require(
                RtSceneReadiness.RENDERER_BACKLOG_PENDING_REASON.equals(rendererBacklogReason),
                "renderer-side section backlog should be visible before submitting a world TLAS rebuild"
        );
        require(
                !RtWorldTlasCache.shouldDeferPresentationBlockedRebuild(rendererBacklogReason),
                "background RT dispatch should still bind TLAS updates that are not yet safe for visual replacement"
        );

        String coverageGapReason = RtWorldTlasCache.predictedFrameDispatchBlockReason(
                readyInput,
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 4, 4, 4, 8, 8, 0L)
        );
        require(
                RtSceneReadiness.RT_SCENE_COVERAGE_GAP_REASON.equals(coverageGapReason),
                "coverage gaps should be visible before submitting a world TLAS rebuild"
        );
        require(
                !RtWorldTlasCache.shouldDeferPresentationBlockedRebuild(coverageGapReason),
                "coverage gaps should gate presentation, not background RT descriptor updates"
        );
        require(
                !RtWorldTlasCache.shouldDeferPresentationBlockedRebuild(RtSceneReadiness.RT_SECTION_BUILDS_PENDING_REASON),
                "RT BLAS backlog is handled by the dedicated initial/streaming backlog policies"
        );
    }

    private static void separatesStreamingTerrainFromInteractiveWorldTlasUrgency() {
        RendererUpdateLoop.BacklogSnapshot emptyBacklog = RendererUpdateLoop.BacklogSnapshot.empty();
        RendererUpdateLoop.BacklogSnapshot streamingBacklog =
                new RendererUpdateLoop.BacklogSnapshot(8, 0, 2, 0, 4, 4, 32, 16, 384, 64, 128, 0L);

        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, true, false, true, streamingBacklog),
                "interactive terrain edits must not steal the render thread while resource updates are backlogged"
        );
        require(
                VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, true, false, true, emptyBacklog),
                "interactive terrain edits should request a current world TLAS once renderer backlog is clear"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, false, true, false, streamingBacklog),
                "chunk streaming backlog must not force full TLAS/material churn every frame"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, false, true, false, emptyBacklog),
                "settled chunk streaming must still converge through the streaming coalescer, not the urgent edit path"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, true, true, true, streamingBacklog),
                "block mutations batched with chunk streaming must converge through the streaming coalescer"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, true, true, false, streamingBacklog),
                "far or oversized block mutation batches must not masquerade as direct player interaction"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(false, false, true, false, emptyBacklog),
                "non-topology streaming counters alone must not request urgent TLAS work"
        );

        RendererFrameState cameraNearOrigin = frameState(77L);
        require(
                VulkanRtDeviceContext.isInteractiveBlockMutationBatch(
                        sourceTaggedBatch(
                                SceneUpdateBatch.sourceFlagsForBlockMutation(),
                                new SectionKey(0, 0, 0)
                        ),
                        cameraNearOrigin,
                        2L,
                        12L
                ),
                "near-camera block mutation should be eligible for urgent visual freshness"
        );
        require(
                !VulkanRtDeviceContext.isInteractiveBlockMutationBatch(
                        sourceTaggedBatch(
                                SceneUpdateBatch.sourceFlagsForBlockMutation(),
                                new SectionKey(24, 4, 24)
                        ),
                        cameraNearOrigin,
                        2L,
                        12L
                ),
                "far block mutation should not trigger urgent world-scene binding"
        );
        require(
                !VulkanRtDeviceContext.isInteractiveBlockMutationBatch(
                        oversizedSourceTaggedBatch(SceneUpdateBatch.sourceFlagsForBlockMutation(), 16),
                        cameraNearOrigin,
                        2L,
                        12L
                ),
                "large block mutation bursts should converge through the streaming/coalescing path"
        );
    }

    private static void separatesDynamicSsboUpdatesFromWorldTlasUrgency() {
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForDynamicGeometry(false, 4L, 3L, 2L, 1L),
                "empty dynamic frames must not request world TLAS urgency"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForDynamicGeometry(true, 4L, 4L, 2L, 2L),
                "weather/environment scene revisions must not request TLAS urgency when dynamic BLAS revision is stable"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForDynamicGeometry(true, 4L, 4L, 2L, 2L),
                "transform-only MODEL animation must refit asynchronously without urgent visual blocking"
        );
        require(
                VulkanRtDeviceContext.shouldForceWorldTlasForDynamicGeometry(true, 5L, 4L, 2L, 2L),
                "dynamic MODEL topology changes should request a current world TLAS"
        );
        require(
                VulkanRtDeviceContext.shouldForceWorldTlasForDynamicGeometry(true, 4L, 4L, 3L, 2L),
                "completed dynamic MODEL BLAS changes should request a current world TLAS"
        );
        require(
                expectFailure(() -> VulkanRtDeviceContext.shouldForceWorldTlasForDynamicGeometry(
                        true, -1L, 0L, 0L, 0L
                ))
                        instanceof IllegalArgumentException,
                "negative dynamic TLAS revisions must be rejected"
        );
        require(
                expectFailure(() -> VulkanRtDeviceContext.shouldForceWorldTlasForDynamicGeometry(
                        true, 0L, 0L, 0L, -1L
                ))
                        instanceof IllegalArgumentException,
                "negative observed dynamic TLAS revisions must be rejected"
        );
    }

    private static void preservesCurrentWorldTlasForAcceptedInteractiveTerrainUpdate() {
        SectionKey key = new SectionKey(0, 0, 0);
        RendererFrameUpdate interactiveMutation = frameUpdateForBatch(
                sourceTaggedBatch(SceneUpdateBatch.sourceFlagsForBlockMutation(), key),
                frameState(930L),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
        require(
                VulkanRtDeviceContext.shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdate(
                        interactiveMutation,
                        2L,
                        12L
                ),
                "accepted nearby block/material mutations must enter the current-world TLAS gate before pre-build dispatch"
        );

        RtSceneReadiness previouslyCurrentReadiness = new RtSceneReadiness(
                true,
                1,
                1,
                0,
                1,
                0,
                0,
                false,
                0L,
                12L,
                7L,
                7L,
                false
        );
        require(
                !VulkanRtDeviceContext.shouldDispatchBeforeBuildBudget(interactiveMutation, previouslyCurrentReadiness),
                "accepted interactive material replacement must not dispatch a stale bound TLAS before BLAS/material convergence"
        );

        RendererFrameUpdate streamingMutation = frameUpdateForBatch(
                sourceTaggedBatch(SceneUpdateBatch.sourceFlagsForBlockMutation()
                        | SceneUpdateBatch.sourceFlagsForChunkStreaming(), key),
                frameState(931L),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
        require(
                !VulkanRtDeviceContext.shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdate(
                        streamingMutation,
                        2L,
                        12L
                ),
                "chunk-streaming batches must stay on the coalesced streaming lane even when they contain relight marks"
        );
    }

    private static void keepsBoundDynamicGenerationDispatchingDuringNextGenerationBuild() {
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(false, false, true, true, false, false),
                "first dynamic generation must not dispatch before any world TLAS is bound"
        );
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, false, true, true, false, false),
                "a terrain front must not impersonate the first pending dynamic generation"
        );
        require(
                VulkanRtDeviceContext.interactiveWorldSceneBindMustBlockDispatch(false, true),
                "an urgent first world bind must remain fail-closed before a committed front exists"
        );
        require(
                !VulkanRtDeviceContext.interactiveWorldSceneBindMustBlockDispatch(true, true),
                "an urgent next world bind must not starve the complete committed front"
        );
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, true, true, false, true),
                "pending next BLAS work must use the old-front display lane, not impersonate the target generation"
        );
        require(
                VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, false, true, true, true),
                "a fully bound dynamic generation must remain dispatchable"
        );
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, true, true, false, false),
                "a pending replacement generation must not bypass current-generation freshness"
        );
        require(
                VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, false, true, false, false, false),
                "a never-bound empty dynamic lane must not freeze a valid terrain-only world TLAS"
        );
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, false, false, false, false),
                "a clear generation must not combine an empty scene payload with the previously bound dynamic TLAS"
        );
        require(
                VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, false, false, true, true),
                "a clear generation may dispatch only after its mask-zero dynamic TLAS is bound"
        );
        require(
                VulkanRtDeviceContext.descriptorGenerationCanDispatch(true, true, true),
                "copy-on-write world and material uploads must not starve the active descriptor generation"
        );
        require(
                !VulkanRtDeviceContext.descriptorGenerationCanDispatch(true, false, true),
                "an in-place world upload must block dispatch through the descriptor that owns its target buffers"
        );
        require(
                !VulkanRtDeviceContext.descriptorGenerationCanDispatch(true, true, false),
                "an in-place material upload must block dispatch through the descriptor that owns its target buffers"
        );
        require(
                !VulkanRtDeviceContext.descriptorGenerationCanDispatch(false, true, true),
                "copy-on-write resources must not bypass the first-world descriptor bind"
        );
        require(
                RtRayTracingPipeline.committedFrontContinuityRequired(true, true, false),
                "GPU-shared render replacement must preserve the active descriptor generation during uploads"
        );
        require(
                RtRayTracingPipeline.committedFrontContinuityRequired(true, false, true),
                "GPU-shared visual output must preserve the active descriptor generation during uploads"
        );
        require(
                !RtRayTracingPipeline.committedFrontContinuityRequired(false, false, false),
                "offscreen throughput may use in-place material updates when no visible front is retained"
        );
    }

    private static void dispatchesForegroundFramesBeforeStreamingConvergenceWhenCoverageIsSafe() {
        RtSceneReadiness safeStreamingReadiness = new RtSceneReadiness(
                true,
                96,
                96,
                0,
                96,
                0,
                32,
                false,
                4096L,
                10_000L,
                30L,
                31L,
                true
        );
        RendererFrameUpdate safeStreamingRemoval = frameUpdateForBatch(
                streamingRemovalBatch(new SectionKey(8, 4, 8)),
                frameState(900L),
                new RendererUpdateLoop.BacklogSnapshot(0, 1, 0, 0, 4, 4, 32, 16, 384, 96, 128, 0L)
        );
        require(
                VulkanRtDeviceContext.shouldDispatchBeforeBuildBudget(safeStreamingRemoval, safeStreamingReadiness),
                "camera movement must dispatch from the last safe bound TLAS before streaming removal convergence"
        );
        require(
                VulkanRtDeviceContext.preBuildDispatchRequiresReadiness(safeStreamingRemoval),
                "removal batches must use the already published readiness contract instead of refreshing scheduler caches"
        );
        require(
                VulkanRtDeviceContext.isBoundWorldTlasSafeForForegroundStreaming(
                        safeStreamingRemoval,
                        safeStreamingReadiness
                ),
                "foreground streaming dispatch should be allowed when pending RT builds account for coverage"
        );

        RendererFrameUpdate uncoveredStreamingRemoval = frameUpdateForBatch(
                streamingRemovalBatch(new SectionKey(8, 4, 8)),
                frameState(901L),
                new RendererUpdateLoop.BacklogSnapshot(0, 1, 0, 0, 4, 4, 32, 16, 384, 96, 160, 0L)
        );
        require(
                !VulkanRtDeviceContext.shouldDispatchBeforeBuildBudget(
                        uncoveredStreamingRemoval,
                        safeStreamingReadiness
                ),
                "foreground dispatch must stay blocked when the last TLAS plus pending RT work cannot cover the view"
        );

        RendererFrameUpdate fullResync = frameUpdateForBatch(
                fullResyncBatch(),
                frameState(902L),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
        require(
                !VulkanRtDeviceContext.shouldDispatchBeforeBuildBudget(fullResync, safeStreamingReadiness),
                "full resync must remain fail-closed instead of presenting a possibly empty world"
        );
    }

    private static void keepsBackgroundConvergenceRunningUntilWorldTlasIsCurrent() {
        RendererUpdateLoop.BacklogSnapshot accountedStreamingBacklog =
                new RendererUpdateLoop.BacklogSnapshot(0, 0, 0, 0, 4, 4, 32, 16, 384, 96, 96, 0L);
        RendererFrameUpdate streamingPump = RendererFrameUpdate.empty(
                emptyBatch(),
                frameState(920L),
                accountedStreamingBacklog
        );
        RtSceneReadiness staleButUsefulStreamingReadiness = new RtSceneReadiness(
                true,
                96,
                96,
                0,
                32,
                0,
                64,
                false,
                4096L,
                10_000L,
                32L,
                96L,
                true
        );
        require(
                staleButUsefulStreamingReadiness.isStreamingFrameDispatchUseful(accountedStreamingBacklog),
                "test setup must model a stale-but-presentable streaming TLAS"
        );
        require(
                !VulkanRtDeviceContext.shouldDeferBackgroundConvergence(
                        streamingPump,
                        staleButUsefulStreamingReadiness,
                        true,
                        true,
                        10_000L,
                        32L,
                        1_000_000L,
                        750_000L
                ),
                "stale streaming frames must keep feeding BLAS/TLAS convergence instead of replaying a partial TLAS forever"
        );

        RtSceneReadiness currentReadyReadiness = new RtSceneReadiness(
                true,
                96,
                96,
                0,
                96,
                0,
                0,
                false,
                0L,
                10_000L,
                96L,
                96L,
                false
        );
        require(
                VulkanRtDeviceContext.shouldDeferBackgroundConvergence(
                        streamingPump,
                        currentReadyReadiness,
                        true,
                        true,
                        33L,
                        32L,
                        1_000_000L,
                        750_000L
                ),
                "current ready frames may protect foreground latency once scene convergence is no longer at risk"
        );
        require(
                VulkanRtDeviceContext.shouldDeferBackgroundConvergence(
                        streamingPump,
                        currentReadyReadiness,
                        true,
                        false,
                        0L,
                        32L,
                        751_000L,
                        750_000L
                ),
                "foreground elapsed-time budget should still throttle optional work after the world TLAS is current"
        );
        require(
                !VulkanRtDeviceContext.shouldDeferBackgroundConvergence(
                        streamingPump,
                        currentReadyReadiness,
                        true,
                        false,
                        0L,
                        32L,
                        749_000L,
                        750_000L
                ),
                "current ready frames should use any remaining foreground budget for bounded convergence work"
        );
        require(
                expectFailure(() -> VulkanRtDeviceContext.shouldDeferBackgroundConvergence(
                        streamingPump,
                        currentReadyReadiness,
                        true,
                        false,
                        -1L,
                        32L,
                        0L,
                        750_000L
                )) instanceof IllegalArgumentException,
                "negative pending-frame ages must be rejected before scheduler decisions"
        );
    }

    private static void keepsWorldTlasConvergenceOutOfForegroundBudgetStarvation() {
        RtSceneReadiness missingInitialTlas = new RtSceneReadiness(
                false,
                2773,
                2773,
                0,
                0,
                0,
                4,
                false,
                100_000L,
                4_000_000L,
                -1L,
                6966L,
                true
        );
        require(
                VulkanRtDeviceContext.shouldContinueForWorldTlasConvergence(missingInitialTlas, false, false),
                "initial RT world TLAS must keep converging even after the foreground BLAS budget is spent"
        );

        RtSceneReadiness stalePartialTlas = new RtSceneReadiness(
                true,
                2773,
                2773,
                0,
                66,
                0,
                4,
                false,
                100_000L,
                4_000_000L,
                96L,
                6966L,
                true
        );
        require(
                VulkanRtDeviceContext.shouldContinueForWorldTlasConvergence(stalePartialTlas, false, false),
                "stale partial RT world TLAS must not starve behind camera frame pacing"
        );

        RtSceneReadiness currentCoverageGap = new RtSceneReadiness(
                true,
                2773,
                2773,
                0,
                66,
                0,
                0,
                false,
                0L,
                4_000_000L,
                6966L,
                6966L,
                false
        );
        require(
                VulkanRtDeviceContext.shouldContinueForWorldTlasConvergence(currentCoverageGap, false, false),
                "current revision with far fewer built section instances than observed must keep rebuilding/binding"
        );

        RtSceneReadiness currentCompleteTlas = new RtSceneReadiness(
                true,
                2773,
                2773,
                0,
                2773,
                0,
                0,
                false,
                0L,
                4_000_000L,
                6966L,
                6966L,
                false
        );
        require(
                !VulkanRtDeviceContext.shouldContinueForWorldTlasConvergence(currentCompleteTlas, false, false),
                "fully converged RT world TLAS may return to foreground frame pacing"
        );
        require(
                VulkanRtDeviceContext.shouldContinueForWorldTlasConvergence(currentCompleteTlas, true, false),
                "pending world-scene descriptor bind must keep the scheduler polling until the new RT TLAS is bound"
        );
        require(
                VulkanRtDeviceContext.shouldContinueForWorldTlasConvergence(currentCompleteTlas, false, true),
                "deferred world-scene descriptor bind must keep the scheduler polling until the new RT TLAS is bound"
        );
        require(
                VulkanRtDeviceContext.shouldContinueForWorldTlasConvergence(
                        currentCompleteTlas,
                        false,
                        false,
                        true
                ),
                "unbound section-material revisions must keep the scheduler running until material-only upload binds"
        );
        RtSceneMaterialTable.SectionMaterial material = maskedSlotMaterial(64, 7, 11, 13);
        RtSceneMaterialTable.Snapshot boundMaterial = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(material),
                new int[]{0},
                material.faceCount(),
                41L,
                0x5150
        );
        require(
                VulkanRtDeviceContext.sectionMaterialRevisionOutranBoundSnapshot(42L, boundMaterial),
                "newer section material revision must block foreground-budget early return"
        );
        require(
                !VulkanRtDeviceContext.sectionMaterialRevisionOutranBoundSnapshot(41L, boundMaterial),
                "bound section material revision must not create false convergence work"
        );
        require(
                !VulkanRtDeviceContext.sectionMaterialRevisionOutranBoundSnapshot(
                        42L,
                        RtSceneMaterialTable.Snapshot.empty()
                ),
                "unbound worlds must not request material-only convergence"
        );
        expectFailure(() -> VulkanRtDeviceContext.sectionMaterialRevisionOutranBoundSnapshot(-1L, boundMaterial));
        require(
                VulkanRtDeviceContext.shouldRunWorldTlasScheduler(false, false),
                "world TLAS scheduler must run when no unbound world-scene update owns a live TLAS"
        );
        require(
                !VulkanRtDeviceContext.shouldRunWorldTlasScheduler(true, false),
                "pending material upload owns the latest world TLAS and must not be hidden behind another rebuild"
        );
        require(
                !VulkanRtDeviceContext.shouldRunWorldTlasScheduler(false, true),
                "deferred world-scene bind owns the latest world TLAS and must be submitted before another rebuild"
        );
        require(
                VulkanRtDeviceContext.shouldRunDynamicTlasScheduler(false),
                "dynamic TLAS scheduler must run when no descriptor transaction owns its unbound completion"
        );
        require(
                !VulkanRtDeviceContext.shouldRunDynamicTlasScheduler(true),
                "pending dynamic descriptor transaction must prevent its unbound TLAS from being replaced"
        );
    }

    private static void protectsBoundForegroundCoverageAcrossStreamingTlasUpdates() {
        SectionKey camera = new SectionKey(0, 4, 0);
        SectionKey neighbor = new SectionKey(1, 4, 0);
        Set<SectionKey> committedForeground = Set.of(camera, neighbor);

        require(
                VulkanRtDeviceContext.shouldProtectBoundWorldSceneCoverage(
                        true,
                        41L,
                        41L,
                        committedForeground,
                        Set.of(camera),
                        List.copyOf(committedForeground),
                        false
                ),
                "same-view streaming TLAS updates must not drop a committed foreground section"
        );
        require(
                VulkanRtDeviceContext.shouldProtectBoundWorldSceneCoverage(
                        true,
                        42L,
                        41L,
                        committedForeground,
                        Set.of(camera),
                        List.of(camera, new SectionKey(2, 4, 0)),
                        false
                ),
                "a newer view revision must not authorize a partial next foreground generation"
        );
        SectionKey newCamera = new SectionKey(40, 4, 40);
        Set<SectionKey> completeNewView = Set.of(newCamera, new SectionKey(41, 4, 40));
        require(
                !VulkanRtDeviceContext.shouldProtectBoundWorldSceneCoverage(
                        true,
                        43L,
                        41L,
                        committedForeground,
                        completeNewView,
                        List.copyOf(completeNewView),
                        false
                ),
                "a complete new camera view must atomically replace the previous foreground"
        );
        require(
                !VulkanRtDeviceContext.shouldProtectBoundWorldSceneCoverage(
                        true,
                        41L,
                        41L,
                        committedForeground,
                        Set.of(camera),
                        List.copyOf(committedForeground),
                        true
                ),
                "real chunk unloads must be allowed to remove obsolete foreground sections"
        );
        require(
                !VulkanRtDeviceContext.shouldProtectBoundWorldSceneCoverage(
                        true,
                        41L,
                        41L,
                        committedForeground,
                        committedForeground,
                        List.copyOf(committedForeground),
                        false
                ),
                "complete candidate coverage must atomically replace the committed foreground scene"
        );
        require(
                VulkanRtDeviceContext.hasResolvedWorldCoverageContraction(
                        false,
                        committedForeground,
                        Set.of(camera)
                ),
                "a completed non-backlogged TLAS contraction must retain deletion intent until bind"
        );
        require(
                !VulkanRtDeviceContext.hasResolvedWorldCoverageContraction(
                        true,
                        committedForeground,
                        Set.of(camera)
                ),
                "a backlogged candidate must retain foreground coverage protection"
        );
    }

    private static void defersStreamingWorldSceneMaterialUpload() {
        RendererUpdateLoop.BacklogSnapshot streamingBacklog =
                new RendererUpdateLoop.BacklogSnapshot(16, 0, 4, 0, 4, 4, 32, 16, 384, 128, 256, 0L);
        require(
                VulkanRtDeviceContext.isStreamingWorldSceneUpdate(false, RtSceneReadiness.RT_SECTION_BUILDS_PENDING_REASON),
                "non-ready world-scene bind reasons must use the streaming material-upload cadence"
        );
        require(
                VulkanRtDeviceContext.isStreamingWorldSceneUpdate(false, "worldTlasRevisionNotCurrent"),
                "stale world TLAS binds must use the streaming material-upload cadence even without pending build backlog"
        );
        require(
                !VulkanRtDeviceContext.isStreamingWorldSceneUpdate(false, RtSceneReadiness.READY_REASON),
                "ready world-scene binds should not be throttled as streaming updates"
        );
        require(
                VulkanRtDeviceContext.isStreamingWorldSceneUpdate(false, RtSceneReadiness.READY_REASON, 4_700_000, 100_000L),
                "large ready world-scene binds must still use streaming cadence to avoid full material uploads every frame"
        );
        require(
                !VulkanRtDeviceContext.isStreamingWorldSceneUpdate(false, RtSceneReadiness.READY_REASON, 64_000, 100_000L),
                "small ready world-scene binds may bypass the streaming cadence"
        );
        require(
                VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        true,
                        RendererUpdateLoop.BacklogSnapshot.empty(),
                        false,
                        100L,
                        200L,
                        0L,
                        8L
                ),
                "streaming TLAS material upload must honor the wall-clock bind window even after CPU backlog drains"
        );
        require(
                VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        true,
                        streamingBacklog,
                        false,
                        100L,
                        200L,
                        0L,
                        8L
                ),
                "streaming TLAS material upload may coalesce only while renderer work is still pending"
        );
        require(
                !VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        true,
                        RendererUpdateLoop.BacklogSnapshot.empty(),
                        false,
                        200L,
                        200L,
                        0L,
                        8L
                ),
                "streaming TLAS material upload must eventually submit after the bind interval"
        );
        require(
                !VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        false,
                        RendererUpdateLoop.BacklogSnapshot.empty(),
                        false,
                        100L,
                        200L,
                        0L,
                        8L
                ),
                "non-streaming world-scene updates should not be delayed by the streaming bind window"
        );
        require(
                VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        false,
                        streamingBacklog,
                        false,
                        200L,
                        100L,
                        0L,
                        8L
                ),
                "renderer backlog must defer full world-scene material upload"
        );
        require(
                !VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        true,
                        streamingBacklog,
                        false,
                        100L,
                        200L,
                        8L,
                        8L
                ),
                "streaming scene binds must submit after the max deferral budget even before the wall-clock window elapses"
        );
        require(
                VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        false,
                        RendererUpdateLoop.BacklogSnapshot.empty(),
                        true,
                        200L,
                        100L,
                        8L,
                        8L
                ),
                "descriptor-busy world-scene bind must not start another full upload"
        );
        require(
                !VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        true,
                        true,
                        streamingBacklog,
                        true,
                        100L,
                        200L,
                        8L,
                        8L
                ),
                "interactive world edits must be allowed to force a current material/TLAS bind"
        );
        require(
                !VulkanRtDeviceContext.shouldDeferWorldSceneMaterialUpload(
                        false,
                        false,
                        RendererUpdateLoop.BacklogSnapshot.empty(),
                        false,
                        100L,
                        200L,
                        0L,
                        8L
                ),
                "settled world-scene updates should bind normally"
        );
    }

    private static void submitsMaterialOnlyUploadForStableWorldTlasMaterialChanges() {
        RtSceneMaterialTable.SectionMaterial initial = maskedSlotMaterial(52, 7, 11, 13);
        RtSceneMaterialTable.SectionMaterial replacement = maskedSlotMaterial(52, 17, 11, 13);
        RtSceneMaterialTable.Snapshot bound = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(initial),
                new int[]{0},
                initial.faceCount(),
                100L,
                0xACDC
        );
        RtSceneMaterialTable.Snapshot sameLayoutChangedMaterial = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(replacement),
                new int[]{0},
                replacement.faceCount(),
                101L,
                0xACDC
        );
        RtSceneMaterialTable.Snapshot differentTlasLayout = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(replacement),
                new int[]{0},
                replacement.faceCount(),
                102L,
                0xBEEF
        );

        require(
                VulkanRtDeviceContext.shouldSubmitMaterialOnlyUpload(bound, sameLayoutChangedMaterial),
                "same-layout material slot changes must refresh the GPU material table without waiting for a TLAS rebuild"
        );
        require(
                !VulkanRtDeviceContext.shouldSubmitMaterialOnlyUpload(bound, bound.withCurrentTextureSnapshot()),
                "unchanged material snapshot must not submit a no-op material-only upload"
        );
        require(
                !VulkanRtDeviceContext.shouldSubmitMaterialOnlyUpload(bound, differentTlasLayout),
                "material-only upload must reject snapshots whose TLAS custom-index layout no longer matches the bound TLAS"
        );
        require(
                !VulkanRtDeviceContext.materialGenerationCanAdvanceWithoutUpload(bound, differentTlasLayout),
                "a layout mismatch must not publish a material revision before the matching TLAS descriptor generation"
        );
        require(
                VulkanRtDeviceContext.materialGenerationCanAdvanceWithoutUpload(bound, bound),
                "an identical material generation may advance its ownership token without a redundant upload"
        );
        require(
                !VulkanRtDeviceContext.materialGenerationIsDirty(7L, 11L, 13L, 7L, 11L, 13L),
                "unchanged generation tokens must bypass material snapshot construction"
        );
        require(
                VulkanRtDeviceContext.materialGenerationIsDirty(8L, 11L, 13L, 7L, 11L, 13L)
                        && VulkanRtDeviceContext.materialGenerationIsDirty(7L, 12L, 13L, 7L, 11L, 13L)
                        && VulkanRtDeviceContext.materialGenerationIsDirty(7L, 11L, 14L, 7L, 11L, 13L),
                "section, dynamic and texture generations must independently invalidate material upload state"
        );
    }

    private static void boundsFrameRecordingsAndGpuSubmissionsTogether() {
        require(
                RtRayTracingPipeline.hasFrameSubmissionCapacity(1, 1, 3, true),
                "one recording plus one GPU submission must leave one bounded frame slot"
        );
        require(
                !RtRayTracingPipeline.hasFrameSubmissionCapacity(2, 1, 3, true),
                "recording and submitted frames must share the same in-flight limit"
        );
        require(
                !RtRayTracingPipeline.hasFrameSubmissionCapacity(0, 0, 3, false),
                "capacity must reject dispatch when no frame slot is writable"
        );
    }

    private static void rejectsMaterialSnapshotBeforeAllocatingMismatchedTlasInputs() {
        require(
                RtWorldTlasCache.materialSnapshotRevisionsMatchBuiltGeometry(41L, 41L, 17L, 17L),
                "material-only snapshots may reuse a TLAS only when both geometry revisions match"
        );
        require(
                !RtWorldTlasCache.materialSnapshotRevisionsMatchBuiltGeometry(42L, 41L, 17L, 17L),
                "new section geometry must reject material-only snapshotting before TLAS instance allocation"
        );
        require(
                !RtWorldTlasCache.materialSnapshotRevisionsMatchBuiltGeometry(41L, 41L, 18L, 17L),
                "new dynamic geometry must reject material-only snapshotting before TLAS instance allocation"
        );
    }

    private static void blocksStableFrameFastPathWhenTextureCatalogAdvances() {
        RtSceneMaterialTable.SectionMaterial material = maskedSlotMaterial(64, 7, 11, 13);
        RtSceneMaterialTable.Snapshot bound = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(material),
                new int[]{0},
                material.faceCount(),
                120L,
                0x5150
        );
        long boundTextureRevision = bound.textureSnapshot().revision();

        require(
                !VulkanRtDeviceContext.textureCatalogRevisionOutranBoundMaterialSnapshot(
                        RtSceneMaterialTable.Snapshot.empty(),
                        boundTextureRevision + 1L
                ),
                "unbound worlds must not request material-only uploads for texture animation"
        );
        require(
                !VulkanRtDeviceContext.textureCatalogRevisionOutranBoundMaterialSnapshot(bound, boundTextureRevision),
                "stable material snapshots must stay eligible for the fast path when texture revision is current"
        );
        require(
                VulkanRtDeviceContext.textureCatalogRevisionOutranBoundMaterialSnapshot(bound, boundTextureRevision + 1L),
                "animated texture catalog revisions must block stable-frame fast path until material-only upload runs"
        );
        expectFailure(() -> VulkanRtDeviceContext.textureCatalogRevisionOutranBoundMaterialSnapshot(bound, -1L));
    }

    private static void doesNotResubmitUrgentWorldSceneWhileMaterialUploadIsPending() {
        require(
                VulkanRtDeviceContext.shouldSubmitUrgentWorldSceneBind(true, false, false),
                "direct interactive mutation must submit an urgent world-scene bind when descriptors are idle"
        );
        require(
                VulkanRtDeviceContext.shouldSubmitUrgentWorldSceneBind(false, true, false),
                "carried interactive urgency must submit once descriptors become idle"
        );
        require(
                !VulkanRtDeviceContext.shouldSubmitUrgentWorldSceneBind(true, false, true),
                "interactive mutation must not resubmit urgent TLAS/material work while a world-scene upload is pending"
        );
        require(
                !VulkanRtDeviceContext.shouldSubmitUrgentWorldSceneBind(false, true, true),
                "carried interactive urgency must wait for the current world-scene upload instead of rebuilding every frame"
        );
    }

    private static void clearsInteractiveUrgencyAfterMaterialOnlyConvergence() {
        RtSceneReadiness current = new RtSceneReadiness(
                true,
                1,
                1,
                0,
                1,
                0,
                0,
                false,
                0,
                2,
                9L,
                9L,
                false
        );
        require(
                VulkanRtDeviceContext.materialOnlyBindSettlesInteractiveUrgency(
                        current, false, false, 12L, 12L
                ),
                "current geometry plus a converged material-only upload must release interactive dispatch blocking"
        );
        require(
                !VulkanRtDeviceContext.materialOnlyBindSettlesInteractiveUrgency(
                        current, false, false, 13L, 12L
                ),
                "interactive urgency must remain while a newer material revision is still unbound"
        );
        require(
                !VulkanRtDeviceContext.materialOnlyBindSettlesInteractiveUrgency(
                        current, true, false, 12L, 12L
                ),
                "interactive urgency must remain while a world-scene bind is pending"
        );
    }

    private static void bindsCompletedStreamingWorldTlasSnapshotsForDispatch() {
        require(
                RtWorldTlasCache.completedWorldTlasIsBehindLatestRevision(10L, 11L),
                "completed async world TLAS should be marked stale when newer BLAS revisions already exist"
        );
        require(
                !RtWorldTlasCache.completedWorldTlasIsBehindLatestRevision(11L, 11L),
                "current async world TLAS completion should remain bindable"
        );
        require(
                !RtWorldTlasCache.completedWorldTlasIsBehindLatestRevision(12L, 11L),
                "a completion newer than the last observed revision should not be marked stale"
        );
        require(
                expectFailure(() -> RtWorldTlasCache.completedWorldTlasIsBehindLatestRevision(-1L, 11L))
                        instanceof IllegalArgumentException,
                "invalid completed TLAS revision should be rejected"
        );
    }

    private static void defersWorldTlasDescriptorMutationWhileFrameIsPending() {
        require(
                RtWorldTlasCache.shouldPollCompletedWorldTlasBuild(true),
                "completed world TLAS builds may be promoted when descriptors are not used by an in-flight frame"
        );
        require(
                RtWorldTlasCache.shouldPollCompletedWorldTlasBuild(false),
                "completed world TLAS builds must be collected even while descriptors are busy so build convergence is not blocked"
        );
        require(
                !RtWorldTlasCache.shouldDeferWorldTlasCompletionForDescriptor(false, true),
                "descriptor safety is enforced at bind time, not by leaving an async TLAS completion uncollected"
        );
        require(
                !RtWorldTlasCache.shouldDeferWorldTlasCompletionForDescriptor(false, false),
                "no pending world TLAS means there is no completion to retain"
        );
        require(
                !RtWorldTlasCache.shouldDeferWorldTlasCompletionForDescriptor(true, true),
                "safe descriptors should let completed world TLAS updates bind immediately"
        );
        require(
                RtWorldTlasCache.shouldDeferEmptyWorldTransitionForDescriptor(false, true),
                "live world TLAS must not be closed while an in-flight frame may still reference it"
        );
        require(
                !RtWorldTlasCache.shouldDeferEmptyWorldTransitionForDescriptor(false, false),
                "an already-empty world has no live TLAS descriptor hazard"
        );
        require(
                !RtWorldTlasCache.shouldDeferEmptyWorldTransitionForDescriptor(true, true),
                "empty-world transition may close live TLAS once descriptors are idle"
        );
    }

    private static void preservesLiveWorldTlasAcrossTransientEmptyInput() {
        RendererUpdateLoop.BacklogSnapshot idleBacklog = RendererUpdateLoop.BacklogSnapshot.empty();
        RendererUpdateLoop.BacklogSnapshot activeBacklog = new RendererUpdateLoop.BacklogSnapshot(
                1,
                0,
                0,
                0,
                4,
                4,
                4,
                4,
                4
        );

        require(
                RtWorldTlasCache.shouldDeferEmptyWorldTransition(true, false, idleBacklog, 1, 120, false),
                "live world TLAS should survive a transient empty BLAS snapshot"
        );
        require(
                RtWorldTlasCache.shouldDeferEmptyWorldTransition(true, true, idleBacklog, 120, 120, false),
                "pending async world TLAS build should keep the live TLAS bound"
        );
        require(
                RtWorldTlasCache.shouldDeferEmptyWorldTransition(true, false, activeBacklog, 120, 120, false),
                "renderer backlog should keep the live TLAS bound while scene extraction is catching up"
        );
        require(
                !RtWorldTlasCache.shouldDeferEmptyWorldTransition(true, false, idleBacklog, 120, 120, false),
                "stable empty input may transition to an empty world once all rebuild work is idle"
        );
        require(
                !RtWorldTlasCache.shouldDeferEmptyWorldTransition(false, true, activeBacklog, 1, 120, false),
                "without a live TLAS there is nothing to preserve from an empty input"
        );
        require(
                !RtWorldTlasCache.shouldDeferEmptyWorldTransition(true, true, activeBacklog, 1, 120, true),
                "explicit block mutation/removal must not be hidden behind transient-empty protection"
        );
    }

    private static void protectsOnlyLiveWorldTlasSectionRevisions() {
        require(
                RtWorldTlasCache.protectedSectionRevision(false, -1L, -1L, -1L) == Long.MAX_VALUE,
                "no live world TLAS should let retired section BLAS close immediately"
        );
        require(
                RtWorldTlasCache.protectedSectionRevision(false, -1L, -1L, 42L) == 42L,
                "pending async world TLAS must protect the section BLAS revision it was built from"
        );
        require(
                RtWorldTlasCache.protectedSectionRevision(true, 40L, 40L, -1L) == 40L,
                "current world TLAS must protect its built section BLAS revision"
        );
        require(
                RtWorldTlasCache.protectedSectionRevision(true, 57L, 40L, -1L) == 40L,
                "bound world TLAS must protect old section BLASes until descriptors switch to the newer built TLAS"
        );
        require(
                RtWorldTlasCache.protectedSectionRevision(true, 40L, 40L, 57L) == 40L,
                "overlapping current and pending world TLAS must protect the oldest live revision"
        );
        require(
                expectFailure(() -> RtWorldTlasCache.protectedSectionRevision(true, -1L, -1L, -1L))
                        instanceof IllegalArgumentException,
                "a live world TLAS without a built revision is invalid"
        );
        require(
                expectFailure(() -> RtWorldTlasCache.protectedSectionRevision(false, -1L, 40L, -1L))
                        instanceof IllegalArgumentException,
                "a bound world TLAS revision without a live TLAS is invalid"
        );
    }

    private static void keepsRetiredSectionBlasesBehindResourceRevisionBarrier() {
        require(
                !RtSectionBlasCache.retiredBlasIsReleasable(41L, 40L),
                "a BLAS must remain alive while any TLAS still references the preceding resource revision"
        );
        require(
                RtSectionBlasCache.retiredBlasIsReleasable(41L, 41L),
                "a BLAS may retire once every live TLAS resource revision reaches its replacement revision"
        );
        require(
                RtSectionBlasCache.retiredBlasIsReleasable(41L, Long.MAX_VALUE),
                "an idle renderer with no live TLAS references may drain all retired BLAS resources"
        );
        require(
                expectFailure(() -> RtSectionBlasCache.retiredBlasIsReleasable(-1L, 0L))
                        instanceof IllegalArgumentException,
                "negative BLAS retirement revisions must be rejected"
        );
    }

    private static void keepsInactiveFarFieldBlasesBehindSceneAndResourceBarriers() {
        require(
                !RtFarFieldBlasCache.retiredBlasIsReleasable(20L, 41L, 20L, 40L),
                "inactive FarField BLAS must remain live while an older scene TLAS can still reference it"
        );
        require(
                !RtFarFieldBlasCache.retiredBlasIsReleasable(20L, 41L, 19L, 41L),
                "inactive FarField BLAS must remain live while an older resource revision can reference it"
        );
        require(
                RtFarFieldBlasCache.retiredBlasIsReleasable(20L, 41L, 20L, 41L),
                "inactive FarField BLAS may retire only after both TLAS barriers advance"
        );
    }

    private static void selectsExternalMemoryTypeFromCompatibleDeviceLocalHeap() {
        int deviceLocal = 0x1;
        int hostVisible = 0x2;
        int[] memoryTypeFlags = {
                hostVisible,
                deviceLocal,
                deviceLocal | hostVisible
        };

        require(
                VulkanWin32ExternalMemoryProbe.selectMemoryTypeIndex(0b110, memoryTypeFlags, deviceLocal) == 1,
                "external memory probe should prefer the first compatible device-local heap"
        );
        require(
                VulkanWin32ExternalMemoryProbe.selectMemoryTypeIndex(0b001, memoryTypeFlags, deviceLocal) == -1,
                "external memory probe should reject incompatible required flags"
        );
        require(
                VulkanWin32ExternalMemoryProbe.selectMemoryTypeIndex(0b1000, memoryTypeFlags, 0) == -1,
                "external memory probe should reject bits outside the reported memory type array"
        );
    }

    private static void computesShaderBindingTableLayoutWithBaseAlignment() {
        RtRayTracingPipelineProperties properties = new RtRayTracingPipelineProperties(
                32,
                32,
                64,
                4096,
                2
        );

        RtRayTracingPipelineProperties.ShaderBindingTableLayout layout =
                properties.shaderBindingTableLayout(1, 2, 3, 0);

        require(layout.strideBytes() == 32, "SBT stride should align shader group handle size");
        require(layout.raygen().offsetBytes() == 0, "raygen region should start at the SBT base");
        require(layout.raygen().sizeBytes() == 32, "raygen region size mismatch");
        require(layout.miss().offsetBytes() == 64, "miss region must respect base alignment");
        require(layout.miss().sizeBytes() == 64, "miss region size mismatch");
        require(layout.hit().offsetBytes() == 128, "hit region must respect base alignment");
        require(layout.hit().sizeBytes() == 96, "hit region size mismatch");
        require(layout.callable().offsetBytes() == 256, "empty callable region should still expose an aligned offset");
        require(layout.callable().sizeBytes() == 0, "empty callable region should be zero sized");
        require(layout.totalBytes() == 256, "SBT total size should be aligned to base alignment");
        require(layout.baseAlignmentBytes() == 64, "SBT layout should retain base alignment for runtime address padding");

        byte[] handles = new byte[6 * 32];
        for (int group = 0; group < 6; group++) {
            handles[group * 32] = (byte) (group + 1);
        }
        RtRayTracingPipelineProperties.ShaderBindingTableData table =
                properties.packShaderGroupHandles(handles, 1, 2, 3, 0);
        byte[] bytes = table.bytes();
        require(bytes.length == 256, "packed SBT byte length mismatch");
        require(bytes[0] == 1, "raygen handle should be copied to raygen region");
        require(bytes[32] == 0, "raygen padding should stay zeroed");
        require(bytes[64] == 2, "first miss handle should be copied to miss region");
        require(bytes[96] == 3, "second miss handle should be copied to miss region");
        require(bytes[128] == 4, "first hit handle should be copied to hit region");
        require(bytes[160] == 5, "second hit handle should be copied to hit region");
        require(bytes[192] == 6, "third hit handle should be copied to hit region");
        bytes[0] = 99;
        require(table.bytes()[0] == 1, "SBT data accessor must not expose internal byte array");

        RuntimeException failure = expectFailure(() -> properties.shaderBindingTableLayout(0, 1, 1, 0));
        require(failure instanceof IllegalArgumentException, "SBT layout should reject missing raygen group");
        RuntimeException lengthFailure = expectFailure(() -> properties.packShaderGroupHandles(new byte[31], 1, 0, 0, 0));
        require(lengthFailure instanceof IllegalArgumentException, "SBT packer should reject wrong handle byte count");
    }

    private static void closesResourcesInReverseOrder() {
        RtResourceScope scope = new RtResourceScope();
        StringBuilder order = new StringBuilder();
        scope.retain("parent", () -> order.append("parent"));
        scope.retain("child", () -> order.append("child>"));

        scope.close();

        require(scope.closed(), "scope should report closed");
        require(scope.retainedCount() == 0, "scope should release all retained resources");
        require("child>parent".contentEquals(order), "scope should close resources in reverse retain order");
    }

    private static void closesAllResourcesWhenSomeCloseFails() {
        RtResourceScope scope = new RtResourceScope();
        StringBuilder order = new StringBuilder();
        scope.retain("first", () -> order.append("first"));
        scope.retain("failing", () -> {
            order.append("failing>");
            throw new Exception("boom");
        });
        scope.retain("last", () -> order.append("last>"));

        RuntimeException failure = expectFailure(scope::close);

        require("last>failing>first".contentEquals(order), "scope should keep closing after a failure");
        require(scope.retainedCount() == 0, "failed close should still drain retained resources");
        require(failure.getMessage().contains("failing"), "failure should name the failing resource");
    }

    private static void rejectsRetainAfterClose() {
        RtResourceScope scope = new RtResourceScope();
        scope.close();

        RuntimeException failure = expectFailure(() -> scope.retain("late", () -> {
        }));
        require(failure instanceof IllegalStateException, "retain after close should fail with IllegalStateException");
    }

    private static VanillaQuadLighting.LightSample stressVanillaLightSample(int seed, int x, int y, int z) {
        int value = seed
                ^ (x * 0x45D9_F3B)
                ^ (y * 0x119D_E1F3)
                ^ (z * 0x3449_BAAD);
        value ^= value >>> 16;
        int sky = (value >>> 20) & 0x0F;
        int block = (value >>> 7) & 0x0F;
        int emission = (value >>> 12) & 0x03;
        int shadeByte = 48 + ((value >>> 1) & 0xCF);
        int flags = SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
        if ((value & 0x05) != 0) {
            flags |= SectionVoxelSnapshot.FLAG_VANILLA_AO_TRANSLUCENT;
        }
        return new VanillaQuadLighting.LightSample((sky << 4) | block, emission, shadeByte, flags);
    }

    private static int[] expectedOriginalFullCubeFaceLighting(
            FaceDirection direction,
            int x,
            int y,
            int z,
            VanillaQuadLighting.LightSampler sampler
    ) {
        VanillaQuadLighting.LightSample source = sampler.sample(x, y, z);
        int baseX = x + direction.stepX();
        int baseY = y + direction.stepY();
        int baseZ = z + direction.stepZ();
        VanillaQuadLighting.LightSample center = sampleOrDefault(sampler, baseX, baseY, baseZ, source);

        FaceDirection[] corners = referenceCorners(direction);
        VanillaQuadLighting.LightSample side0 = sampleOrDefault(
                sampler,
                baseX + corners[0].stepX(),
                baseY + corners[0].stepY(),
                baseZ + corners[0].stepZ(),
                source
        );
        VanillaQuadLighting.LightSample side1 = sampleOrDefault(
                sampler,
                baseX + corners[1].stepX(),
                baseY + corners[1].stepY(),
                baseZ + corners[1].stepZ(),
                source
        );
        VanillaQuadLighting.LightSample side2 = sampleOrDefault(
                sampler,
                baseX + corners[2].stepX(),
                baseY + corners[2].stepY(),
                baseZ + corners[2].stepZ(),
                source
        );
        VanillaQuadLighting.LightSample side3 = sampleOrDefault(
                sampler,
                baseX + corners[3].stepX(),
                baseY + corners[3].stepY(),
                baseZ + corners[3].stepZ(),
                source
        );

        boolean translucent0 = sampleOrDefault(
                sampler,
                baseX + corners[0].stepX() + direction.stepX(),
                baseY + corners[0].stepY() + direction.stepY(),
                baseZ + corners[0].stepZ() + direction.stepZ(),
                VanillaQuadLighting.LightSample.TRANSLUCENT_AIR
        ).aoTranslucent();
        boolean translucent1 = sampleOrDefault(
                sampler,
                baseX + corners[1].stepX() + direction.stepX(),
                baseY + corners[1].stepY() + direction.stepY(),
                baseZ + corners[1].stepZ() + direction.stepZ(),
                VanillaQuadLighting.LightSample.TRANSLUCENT_AIR
        ).aoTranslucent();
        boolean translucent2 = sampleOrDefault(
                sampler,
                baseX + corners[2].stepX() + direction.stepX(),
                baseY + corners[2].stepY() + direction.stepY(),
                baseZ + corners[2].stepZ() + direction.stepZ(),
                VanillaQuadLighting.LightSample.TRANSLUCENT_AIR
        ).aoTranslucent();
        boolean translucent3 = sampleOrDefault(
                sampler,
                baseX + corners[3].stepX() + direction.stepX(),
                baseY + corners[3].stepY() + direction.stepY(),
                baseZ + corners[3].stepZ() + direction.stepZ(),
                VanillaQuadLighting.LightSample.TRANSLUCENT_AIR
        ).aoTranslucent();

        VanillaQuadLighting.LightSample corner02 = (!translucent2 && !translucent0)
                ? side0
                : sampleOrDefault(
                        sampler,
                        baseX + corners[0].stepX() + corners[2].stepX(),
                        baseY + corners[0].stepY() + corners[2].stepY(),
                        baseZ + corners[0].stepZ() + corners[2].stepZ(),
                        source
                );
        VanillaQuadLighting.LightSample corner03 = (!translucent3 && !translucent0)
                ? side0
                : sampleOrDefault(
                        sampler,
                        baseX + corners[0].stepX() + corners[3].stepX(),
                        baseY + corners[0].stepY() + corners[3].stepY(),
                        baseZ + corners[0].stepZ() + corners[3].stepZ(),
                        source
                );
        VanillaQuadLighting.LightSample corner12 = (!translucent2 && !translucent1)
                ? side0
                : sampleOrDefault(
                        sampler,
                        baseX + corners[1].stepX() + corners[2].stepX(),
                        baseY + corners[1].stepY() + corners[2].stepY(),
                        baseZ + corners[1].stepZ() + corners[2].stepZ(),
                        source
                );
        VanillaQuadLighting.LightSample corner13 = (!translucent3 && !translucent1)
                ? side0
                : sampleOrDefault(
                        sampler,
                        baseX + corners[1].stepX() + corners[3].stepX(),
                        baseY + corners[1].stepY() + corners[3].stepY(),
                        baseZ + corners[1].stepZ() + corners[3].stepZ(),
                        source
                );

        int[] expected = new int[4];
        int[] remap = referenceRemap(direction);
        float faceShade = expectedFaceShade(direction);
        expected[remap[0]] = referencePackVertex(
                referenceSmoothBlend(side3, side0, corner03, center),
                referenceAverageShade(side3, side0, corner03, center) * faceShade
        );
        expected[remap[1]] = referencePackVertex(
                referenceSmoothBlend(side2, side0, corner02, center),
                referenceAverageShade(side2, side0, corner02, center) * faceShade
        );
        expected[remap[2]] = referencePackVertex(
                referenceSmoothBlend(side2, side1, corner12, center),
                referenceAverageShade(side2, side1, corner12, center) * faceShade
        );
        expected[remap[3]] = referencePackVertex(
                referenceSmoothBlend(side3, side1, corner13, center),
                referenceAverageShade(side3, side1, corner13, center) * faceShade
        );
        return expected;
    }

    private static VanillaQuadLighting.LightSample sampleOrDefault(
            VanillaQuadLighting.LightSampler sampler,
            int x,
            int y,
            int z,
            VanillaQuadLighting.LightSample fallback
    ) {
        VanillaQuadLighting.LightSample sample = sampler.sample(x, y, z);
        return sample == null ? fallback : sample;
    }

    private static int referenceSmoothBlend(
            VanillaQuadLighting.LightSample first,
            VanillaQuadLighting.LightSample second,
            VanillaQuadLighting.LightSample third,
            VanillaQuadLighting.LightSample center
    ) {
        int neighbor1 = referenceLightCoords(first);
        int neighbor2 = referenceLightCoords(second);
        int neighbor3 = referenceLightCoords(third);
        int centerCoords = referenceLightCoords(center);
        if (referenceSky(centerCoords) > 2 || referenceBlock(centerCoords) > 2) {
            neighbor1 = referenceRepairSmoothNeighbor(neighbor1, centerCoords);
            neighbor2 = referenceRepairSmoothNeighbor(neighbor2, centerCoords);
            neighbor3 = referenceRepairSmoothNeighbor(neighbor3, centerCoords);
        }
        return ((neighbor1 + neighbor2 + neighbor3 + centerCoords) >>> 2) & 0x00FF_00FF;
    }

    private static int referenceRepairSmoothNeighbor(int neighbor, int center) {
        if (neighbor == 0) {
            return center;
        }
        if (referenceSky(neighbor) == 0) {
            return neighbor | (center & 0x00FF_0000);
        }
        return neighbor;
    }

    private static int referenceLightCoords(VanillaQuadLighting.LightSample sample) {
        int compactLight = sample.compactLight();
        int sky = (compactLight >>> 4) & 0x0F;
        int block = Math.max(compactLight & 0x0F, sample.lightEmission());
        return (block << 4) | (sky << 20);
    }

    private static int referenceBlock(int packedLightCoords) {
        return (packedLightCoords >>> 4) & 0x0F;
    }

    private static int referenceSky(int packedLightCoords) {
        return (packedLightCoords >>> 20) & 0x0F;
    }

    private static float referenceAverageShade(
            VanillaQuadLighting.LightSample first,
            VanillaQuadLighting.LightSample second,
            VanillaQuadLighting.LightSample third,
            VanillaQuadLighting.LightSample center
    ) {
        return (first.shadeByte() + second.shadeByte() + third.shadeByte() + center.shadeByte()) / (4.0F * 255.0F);
    }

    private static int referencePackVertex(int smoothLight, float shade) {
        int smoothBlock = Math.max(0, Math.min(240, smoothLight & 0xFF));
        int smoothSky = Math.max(0, Math.min(240, (smoothLight >>> 16) & 0xFF));
        int shadeByte = Math.max(0, Math.min(255, Math.round(originalClamp01(shade) * 255.0F)));
        return smoothBlock | (smoothSky << 8) | (shadeByte << 16);
    }

    private static FaceDirection[] referenceCorners(FaceDirection direction) {
        return switch (direction) {
            case NEGATIVE_Y -> new FaceDirection[]{
                    FaceDirection.NEGATIVE_X,
                    FaceDirection.POSITIVE_X,
                    FaceDirection.NEGATIVE_Z,
                    FaceDirection.POSITIVE_Z
            };
            case POSITIVE_Y -> new FaceDirection[]{
                    FaceDirection.POSITIVE_X,
                    FaceDirection.NEGATIVE_X,
                    FaceDirection.NEGATIVE_Z,
                    FaceDirection.POSITIVE_Z
            };
            case NEGATIVE_Z -> new FaceDirection[]{
                    FaceDirection.POSITIVE_Y,
                    FaceDirection.NEGATIVE_Y,
                    FaceDirection.POSITIVE_X,
                    FaceDirection.NEGATIVE_X
            };
            case POSITIVE_Z -> new FaceDirection[]{
                    FaceDirection.NEGATIVE_X,
                    FaceDirection.POSITIVE_X,
                    FaceDirection.NEGATIVE_Y,
                    FaceDirection.POSITIVE_Y
            };
            case NEGATIVE_X -> new FaceDirection[]{
                    FaceDirection.POSITIVE_Y,
                    FaceDirection.NEGATIVE_Y,
                    FaceDirection.NEGATIVE_Z,
                    FaceDirection.POSITIVE_Z
            };
            case POSITIVE_X -> new FaceDirection[]{
                    FaceDirection.NEGATIVE_Y,
                    FaceDirection.POSITIVE_Y,
                    FaceDirection.NEGATIVE_Z,
                    FaceDirection.POSITIVE_Z
            };
        };
    }

    private static int[] referenceRemap(FaceDirection direction) {
        return switch (direction) {
            case NEGATIVE_Y -> new int[]{0, 1, 2, 3};
            case POSITIVE_Y -> new int[]{2, 3, 0, 1};
            case NEGATIVE_Z, NEGATIVE_X -> new int[]{3, 0, 1, 2};
            case POSITIVE_Z -> new int[]{0, 1, 2, 3};
            case POSITIVE_X -> new int[]{1, 2, 3, 0};
        };
    }

    private static float expectedFaceShade(FaceDirection direction) {
        return switch (direction) {
            case NEGATIVE_Y -> 0.50F;
            case POSITIVE_Y -> 1.00F;
            case NEGATIVE_X, POSITIVE_X -> 0.60F;
            case NEGATIVE_Z, POSITIVE_Z -> 0.80F;
        };
    }

    private static VanillaLightmapState stressLightmapState(int frame) {
        float t = (frame & 255) / 255.0F;
        float wave = ((frame * 37) & 1023) / 1023.0F;
        return new VanillaLightmapState(
                frame + 1L,
                0.45F + 0.75F * t,
                0.80F + 0.65F * (1.0F - t),
                (frame & 7) / 7.0F,
                0.12F * wave,
                ((frame >>> 3) & 15) / 15.0F,
                ((frame >>> 5) & 31) / 31.0F,
                0.72F + 0.28F * t,
                0.44F + 0.36F * wave,
                0.30F + 0.32F * (1.0F - wave),
                0.55F + 0.40F * wave,
                0.62F + 0.30F * t,
                0.70F + 0.25F * (1.0F - t),
                0.025F + 0.060F * t,
                0.030F + 0.055F * wave,
                0.035F + 0.050F * (1.0F - wave),
                0.40F + 0.60F * t,
                0.48F + 0.45F * wave,
                0.62F + 0.35F * (1.0F - t)
        );
    }

    private static int expectedOriginalLightmapShaderRgba8(
            VanillaLightmapState state,
            int skyLight,
            int blockLight
    ) {
        float blockLevel = clampLightNibble(blockLight) / 15.0F;
        float skyLevel = clampLightNibble(skyLight) / 15.0F;
        float blockBrightness = originalLightmapBrightness(blockLevel) * state.blockFactor();
        float skyBrightness = originalLightmapBrightness(skyLevel) * state.skyFactor();

        float red = Math.max(state.ambientColorRed(), state.nightVisionColorRed() * state.nightVisionFactor());
        float green = Math.max(state.ambientColorGreen(), state.nightVisionColorGreen() * state.nightVisionFactor());
        float blue = Math.max(state.ambientColorBlue(), state.nightVisionColorBlue() * state.nightVisionFactor());

        red += state.skyLightColorRed() * skyBrightness;
        green += state.skyLightColorGreen() * skyBrightness;
        blue += state.skyLightColorBlue() * skyBrightness;

        float blockMix = 0.9F * originalParabolicMixFactor(blockLevel);
        red += originalMix(state.blockLightTintRed(), 1.0F, blockMix) * blockBrightness;
        green += originalMix(state.blockLightTintGreen(), 1.0F, blockMix) * blockBrightness;
        blue += originalMix(state.blockLightTintBlue(), 1.0F, blockMix) * blockBrightness;

        red = originalMix(red, red * 0.7F, state.bossOverlayWorldDarkeningFactor());
        green = originalMix(green, green * 0.6F, state.bossOverlayWorldDarkeningFactor());
        blue = originalMix(blue, blue * 0.6F, state.bossOverlayWorldDarkeningFactor());

        red = originalClamp01(red - state.darknessScale());
        green = originalClamp01(green - state.darknessScale());
        blue = originalClamp01(blue - state.darknessScale());

        float[] notGamma = originalNotGamma(red, green, blue);
        red = originalClamp01(originalMix(red, notGamma[0], state.brightnessFactor()));
        green = originalClamp01(originalMix(green, notGamma[1], state.brightnessFactor()));
        blue = originalClamp01(originalMix(blue, notGamma[2], state.brightnessFactor()));

        return originalQuantize(red)
                | (originalQuantize(green) << 8)
                | (originalQuantize(blue) << 16)
                | 0xff000000;
    }

    private static int expectedVanillaClosestHitShadedRgba8(
            VanillaLightmapState state,
            float[] baseColor,
            int direction,
            int lightEmission,
            int materialFlags,
            int packedMapColorAndLight
    ) {
        int packedLightmapRgba = 0xffffffff;
        if ((materialFlags & SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN) != 0) {
            int packedLight = (packedMapColorAndLight >>> 24) & 0xff;
            int skyLight = (packedLight >>> 4) & 0x0f;
            int blockLight = packedLight & 0x0f;
            int emissiveBlockLight = Math.round(originalClamp01(lightEmission / 15.0F) * 15.0F);
            packedLightmapRgba = expectedOriginalLightmapShaderRgba8(
                    state,
                    skyLight,
                    Math.max(blockLight, emissiveBlockLight)
            );
        }
        return shadedRgba8(baseColor, packedLightmapRgba, expectedVanillaFaceShade(direction));
    }

    private static int rtClosestHitShadedRgba8FromPackedScene(
            ByteBuffer dynamicSceneBuffer,
            float[] baseColor,
            int direction,
            int lightEmission,
            int materialFlags,
            int packedMapColorAndLight
    ) {
        int packedLightmapRgba = 0xffffffff;
        if ((materialFlags & SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN) != 0) {
            int packedLight = (packedMapColorAndLight >>> 24) & 0xff;
            int skyLight = (packedLight >>> 4) & 0x0f;
            int blockLight = packedLight & 0x0f;
            int emissiveBlockLight = Math.round(originalClamp01(lightEmission / 15.0F) * 15.0F);
            packedLightmapRgba = rtPackedLightmapRgba8(
                    dynamicSceneBuffer,
                    skyLight,
                    Math.max(blockLight, emissiveBlockLight)
            );
        }
        return shadedRgba8(baseColor, packedLightmapRgba, rtShaderFaceShade(direction));
    }

    private static int rtPackedLightmapRgba8(ByteBuffer dynamicSceneBuffer, int skyLight, int blockLight) {
        int tableIndex = clampLightNibble(skyLight) * VanillaLightmapLut.SIZE + clampLightNibble(blockLight);
        int lightmapPackedByteOffset = 12 * 16;
        int recordOffset = lightmapPackedByteOffset + (tableIndex >>> 2) * 16;
        return dynamicSceneBuffer.getInt(recordOffset + (tableIndex & 3) * Integer.BYTES);
    }

    private static int shadedRgba8(float[] baseColor, int packedLightmapRgba, float directionalShade) {
        float red = baseColor[0] * ((packedLightmapRgba & 0xff) / 255.0F) * directionalShade;
        float green = baseColor[1] * (((packedLightmapRgba >>> 8) & 0xff) / 255.0F) * directionalShade;
        float blue = baseColor[2] * (((packedLightmapRgba >>> 16) & 0xff) / 255.0F) * directionalShade;
        return originalQuantize(red)
                | (originalQuantize(green) << 8)
                | (originalQuantize(blue) << 16)
                | 0xff000000;
    }

    private static float expectedVanillaFaceShade(int direction) {
        return switch (direction) {
            case 2 -> 0.50F;
            case 3 -> 1.00F;
            case 0, 1 -> 0.60F;
            case 4, 5 -> 0.80F;
            default -> 0.70F;
        };
    }

    private static float rtShaderFaceShade(int direction) {
        return switch (direction) {
            case 2 -> 0.50F;
            case 3 -> 1.00F;
            case 0, 1 -> 0.60F;
            case 4, 5 -> 0.80F;
            default -> 0.70F;
        };
    }

    private static float originalLightmapBrightness(float level) {
        return level / (4.0F - 3.0F * level);
    }

    private static float originalParabolicMixFactor(float level) {
        float shaped = 2.0F * level - 1.0F;
        return shaped * shaped;
    }

    private static float[] originalNotGamma(float red, float green, float blue) {
        float maxComponent = Math.max(Math.max(red, green), blue);
        if (maxComponent <= 0.0F) {
            return new float[]{red, green, blue};
        }
        float maxInverted = 1.0F - maxComponent;
        float maxScaled = 1.0F - maxInverted * maxInverted * maxInverted * maxInverted;
        float scale = maxScaled / maxComponent;
        return new float[]{red * scale, green * scale, blue * scale};
    }

    private static float originalMix(float left, float right, float alpha) {
        return left * (1.0F - alpha) + right * alpha;
    }

    private static float originalClamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static int originalQuantize(float value) {
        return Math.max(0, Math.min(255, Math.round(originalClamp01(value) * 255.0F)));
    }

    private static int clampLightNibble(int value) {
        return Math.max(0, Math.min(15, value));
    }

    private static DynamicRenderScene particleScene(List<DynamicRenderScene.BillboardParticle> particles) {
        return new DynamicRenderScene(
                particles.isEmpty() ? 0L : 1L,
                List.of(),
                particles,
                List.of(),
                List.of(),
                List.of()
        );
    }

    private static DynamicRenderScene.BillboardParticle particleAt(double x, double y, double z, float size) {
        return new DynamicRenderScene.BillboardParticle(
                1L,
                DynamicRenderScene.ParticleKind.OPAQUE_BILLBOARD,
                x,
                y,
                z,
                size,
                0xFFFFFFFF,
                0,
                0x00F000F0,
                0.0F
        );
    }

    private static DynamicRenderScene representativeDynamicScene(long revision) {
        return new DynamicRenderScene(
                revision,
                List.of(new DynamicRenderScene.DynamicPrimitive(
                        1001L,
                        DynamicRenderScene.PrimitiveKind.ENTITY,
                        DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                        12.25D,
                        65.0D,
                        -7.5D,
                        90.0F,
                        0.0F,
                        0.0F,
                        0.9F,
                        21,
                        31,
                        0x00F000F0,
                        true,
                        "creeper"
                )),
                List.of(new DynamicRenderScene.BillboardParticle(
                        2001L,
                        DynamicRenderScene.ParticleKind.CUTOUT_BILLBOARD,
                        12.5D,
                        66.0D,
                        -7.25D,
                        0.18F,
                        0xCC88FF40,
                        41,
                        0x00E000E0,
                        0.25F
                )),
                List.of(new DynamicRenderScene.Beam(
                        3001L,
                        DynamicRenderScene.BeamKind.BEACON,
                        16.5D,
                        64.0D,
                        -8.5D,
                        16.5D,
                        256.0D,
                        -8.5D,
                        0.35F,
                        0x80AAFFFF,
                        51,
                        true
                )),
                List.of(new DynamicRenderScene.CelestialBody(
                        DynamicRenderScene.CelestialKind.SUN,
                        0.0F,
                        -1.0F,
                        0.0F,
                        0.035F,
                        0xFFFFF2CC,
                        61,
                        1.0F
                )),
                List.of(new DynamicRenderScene.SceneLight(
                        4001L,
                        DynamicRenderScene.LightKind.BLOCK_EMISSION,
                        12.0D,
                        65.0D,
                        -6.0D,
                        0.0F,
                        0.0F,
                        0.0F,
                        8.0F,
                        4.0F,
                        0xFFAA66,
                        false
                )),
                List.of(new DynamicRenderScene.WeatherColumn(
                        DynamicRenderScene.WeatherKind.RAIN,
                        13.0D,
                        -9.0D,
                        62.0F,
                        74.0F,
                        0.125F,
                        0.5F,
                        0x00F000F0,
                        0.75F
                )),
                new DynamicRenderScene.EnvironmentState(
                        true,
                        0.25F,
                        0.35F,
                        0.45F,
                        1.0F,
                        16.0F,
                        96.0F,
                        112.0F,
                        128.0F,
                        160.0F,
                        192.0F,
                        true,
                        0xCC8899AA,
                        128.0F,
                        12,
                        2,
                        1234L,
                        0.5F,
                        true
                )
        );
    }

    private static RendererFrameUpdate buildFrameUpdate(SectionKey key, int blockStateId) {
        SceneDatabase database = new SceneDatabase();
        database.replaceChunkSnapshot(new ChunkSnapshot(key.chunkKey(), key.y(), List.of(filledSection(key, blockStateId))));
        return frameUpdateForBatch(
                database.drainPendingUpdates(),
                RendererFrameState.unavailable(),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
    }

    private static RendererFrameUpdate frameUpdateForBatch(
            SceneUpdateBatch batch,
            RendererFrameState frameState,
            RendererUpdateLoop.BacklogSnapshot backlogSnapshot
    ) {
        SectionMaterialCache materialCache = new SectionMaterialCache();
        SectionGeometryCache geometryCache = new SectionGeometryCache();
        SectionMeshCache meshCache = new SectionMeshCache();
        SectionMaterialCache.ApplyResult material = materialCache.apply(batch);
        SectionGeometryCache.ApplyResult geometry = geometryCache.apply(
                material.encodedSections(),
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        SectionMeshCache.ApplyResult mesh = meshCache.apply(
                geometry.geometrySections(),
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        return new RendererFrameUpdate(batch, material, geometry, mesh, frameState, backlogSnapshot);
    }

    private static RendererFrameUpdate emptyFrameUpdate() {
        return RendererFrameUpdate.empty(emptyBatch());
    }

    private static SceneUpdateBatch emptyBatch() {
        return new SceneUpdateBatch(
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Map.of(),
                false,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L
        );
    }

    private static SceneUpdateBatch sourceTaggedBatch(int sourceFlags, SectionKey... sectionKeys) {
        Map<SectionKey, Integer> sectionSourceFlags = new LinkedHashMap<>();
        Set<SectionKey> dirtySections = new LinkedHashSet<>();
        Map<SectionKey, SectionVoxelSnapshot> snapshots = new LinkedHashMap<>();
        for (SectionKey key : sectionKeys) {
            dirtySections.add(key);
            sectionSourceFlags.put(key, sourceFlags);
            snapshots.put(key, filledSection(key, 90 + snapshots.size()));
        }

        Set<ChunkKey> dirtyChunks = new LinkedHashSet<>();
        for (SectionKey key : dirtySections) {
            dirtyChunks.add(key.chunkKey());
        }
        return new SceneUpdateBatch(
                dirtySections,
                dirtyChunks,
                Set.of(),
                Set.of(),
                snapshots,
                false,
                dirtySections.size(),
                (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0 ? 0L : 1L,
                (sourceFlags & SceneUpdateBatch.SOURCE_CHUNK_STREAMING) == 0 ? 0L : 1L,
                (sourceFlags & SceneUpdateBatch.SOURCE_CHUNK_STREAMING) == 0 ? 0L : 1L,
                0L,
                0L,
                0L,
                sourceFlags,
                sectionSourceFlags
        );
    }

    private static SceneUpdateBatch streamingRemovalBatch(SectionKey... sectionKeys) {
        Set<SectionKey> removedSections = new LinkedHashSet<>(List.of(sectionKeys));
        Set<ChunkKey> dirtyChunks = new LinkedHashSet<>();
        for (SectionKey key : removedSections) {
            dirtyChunks.add(key.chunkKey());
        }
        int flags = SceneUpdateBatch.sourceFlagsForRemoval(SceneUpdateBatch.sourceFlagsForChunkStreaming());
        return new SceneUpdateBatch(
                Set.of(),
                dirtyChunks,
                removedSections,
                Set.of(),
                Map.of(),
                false,
                0L,
                0L,
                1L,
                1L,
                0L,
                removedSections.size(),
                0L,
                flags
        );
    }

    private static SceneUpdateBatch fullResyncBatch() {
        return new SceneUpdateBatch(
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Map.of(),
                true,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                1L,
                SceneUpdateBatch.sourceFlagsForFullResync(0)
        );
    }

    private static SceneUpdateBatch oversizedSourceTaggedBatch(int sourceFlags, int sectionCount) {
        SectionKey[] keys = new SectionKey[sectionCount];
        for (int index = 0; index < sectionCount; index++) {
            keys[index] = new SectionKey(index % 4, 0, index / 4);
        }
        return sourceTaggedBatch(sourceFlags, keys);
    }

    private static VulkanRtCapabilityProbe.Result capability(boolean ready) {
        return capability(List.of(device(
                ready ? "Ready RT Device" : "Unsupported Device",
                NVIDIA_VENDOR_ID,
                1,
                VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU,
                ready
        )));
    }

    private static VulkanRtCapabilityProbe.Result capability(List<VulkanRtCapabilityProbe.DeviceReport> devices) {
        return new VulkanRtCapabilityProbe.Result(
                VK_API_VERSION_1_2,
                true,
                false,
                "ok",
                VK_SUCCESS,
                "",
                devices
        );
    }

    private static VulkanRtCapabilityProbe.DeviceReport device(
            String name,
            int vendorId,
            int deviceId,
            int deviceType,
            boolean ready
    ) {
        return new VulkanRtCapabilityProbe.DeviceReport(
                name,
                vendorId,
                deviceId,
                deviceType,
                VK_API_VERSION_1_2,
                ready,
                ready,
                ready,
                ready,
                ready,
                ready,
                ready,
                ready,
                ready,
                ready
        );
    }

    private static int makeApiVersion(int major, int minor, int patch) {
        return (major << 22) | (minor << 12) | patch;
    }

    private static SectionVoxelSnapshot filledSection(SectionKey key, int blockStateId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, blockStateId);
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static SectionTriangleMesh singleFaceMesh(SectionKey key, int blockStateId) {
        return new SectionTriangleMesh(
                key,
                new short[]{
                        0, 0, 0,
                        1, 0, 0,
                        1, 1, 0,
                        0, 1, 0,
                },
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{blockStateId},
                new byte[]{0},
                new byte[]{0}
        );
    }

    private static SectionTriangleMesh twoUpwardFaceMesh(SectionKey key, int lowerY, int upperY) {
        int scale = SectionTriangleMesh.POSITION_SCALE;
        return new SectionTriangleMesh(
                key,
                new short[]{
                        0, (short) (lowerY * scale), 0,
                        (short) scale, (short) (lowerY * scale), 0,
                        (short) scale, (short) (lowerY * scale), (short) scale,
                        0, (short) (lowerY * scale), (short) scale,
                        (short) scale, (short) (upperY * scale), (short) scale,
                        (short) (2 * scale), (short) (upperY * scale), (short) scale,
                        (short) (2 * scale), (short) (upperY * scale), (short) (2 * scale),
                        (short) scale, (short) (upperY * scale), (short) (2 * scale)
                },
                new int[]{0, 1, 2, 0, 2, 3, 4, 5, 6, 4, 6, 7},
                new int[]{1, 2},
                new byte[]{0, 0},
                new byte[]{
                        (byte) FaceDirection.POSITIVE_Y.ordinal(),
                        (byte) FaceDirection.POSITIVE_Y.ordinal()
                }
        );
    }

    private static SectionTriangleMesh copyMeshWithDirectionsAndCutout(
            SectionTriangleMesh mesh,
            byte[] faceDirections,
            byte[] faceAlphaCutoutFlags
    ) {
        return new SectionTriangleMesh(
                mesh.key(),
                mesh.vertexPositions(),
                mesh.indices(),
                mesh.faceBlockStateIds(),
                mesh.faceFluidAmounts(),
                faceDirections,
                mesh.faceMapColors(),
                mesh.faceVertexLighting0(),
                mesh.faceVertexLighting1(),
                mesh.faceVertexLighting2(),
                mesh.faceVertexLighting3(),
                mesh.faceLightEmissions(),
                mesh.faceMaterialFlags(),
                mesh.faceTextureIds(),
                mesh.faceUv0(),
                mesh.faceUv1(),
                mesh.faceUv2(),
                mesh.faceUv3(),
                mesh.faceTintFlags(),
                faceAlphaCutoutFlags
        );
    }

    private static SectionTriangleMesh copyMeshWithBlockStateIds(
            SectionTriangleMesh mesh,
            int[] faceBlockStateIds
    ) {
        return new SectionTriangleMesh(
                mesh.key(),
                mesh.vertexPositions(),
                mesh.indices(),
                faceBlockStateIds,
                mesh.faceFluidAmounts(),
                mesh.faceDirections(),
                mesh.faceMapColors(),
                mesh.faceVertexLighting0(),
                mesh.faceVertexLighting1(),
                mesh.faceVertexLighting2(),
                mesh.faceVertexLighting3(),
                mesh.faceLightEmissions(),
                mesh.faceMaterialFlags(),
                mesh.faceTextureIds(),
                mesh.faceUv0(),
                mesh.faceUv1(),
                mesh.faceUv2(),
                mesh.faceUv3(),
                mesh.faceTintFlags(),
                mesh.faceAlphaCutoutFlags()
        );
    }

    private static RendererFrameState frameState(long sequence) {
        return frameState(sequence, 640, 360);
    }

    private static RendererFrameState frameState(long sequence, int targetWidth, int targetHeight) {
        return frameState(sequence, targetWidth, targetHeight, CameraFluidMedium.air());
    }

    private static RendererFrameState frameState(
            long sequence,
            int targetWidth,
            int targetHeight,
            CameraFluidMedium cameraFluidMedium
    ) {
        return new RendererFrameState(
                sequence,
                true,
                targetWidth,
                targetHeight,
                1.0D,
                2.0D,
                3.0D,
                10.0F,
                20.0F,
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
                cameraFluidMedium,
                false,
                true
        );
    }

    private static RendererFrameState frameStateWithBasis(
            long sequence,
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ
    ) {
        return new RendererFrameState(
                sequence,
                true,
                640,
                360,
                1.0D,
                2.0D,
                3.0D,
                10.0F,
                20.0F,
                forwardX,
                forwardY,
                forwardZ,
                rightX,
                rightY,
                rightZ,
                upX,
                upY,
                upZ,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                false,
                true
        );
    }

    private static RendererFrameState frameStateWithBasisAndProjection(
            long sequence,
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ,
            float projection00,
            float projection11
    ) {
        return new RendererFrameState(
                sequence,
                true,
                1920,
                1080,
                1.0D,
                2.0D,
                3.0D,
                0.0F,
                0.0F,
                forwardX,
                forwardY,
                forwardZ,
                rightX,
                rightY,
                rightZ,
                upX,
                upY,
                upZ,
                projection00,
                projection11,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                false,
                true
        );
    }

    private static void assertSteepPitchRayIsFiniteAndBounded(SimulatedPlayerCamera camera, String message) {
        RendererFrameState frameState = camera.toFrameState();
        CameraRayMath.RayScale rayScale = CameraRayMath.rayScale(frameState, 1920, 1080);
        require(rayScale.horizontalFromProjection(), message + " should keep horizontal projection scale");
        require(rayScale.verticalFromProjection(), message + " should keep vertical projection scale");
        require(rayScale.horizontalTan() < 1.1F, message + " horizontal tan should stay bounded");
        require(rayScale.verticalTan() < 0.6F, message + " vertical tan should stay bounded");

        CameraRayMath.RayDirection center = CameraRayMath.screenRay(frameState, 0.0F, 0.0F, rayScale);
        CameraRayMath.RayDirection top = CameraRayMath.screenRay(frameState, 0.0F, 1.0F, rayScale);
        CameraRayMath.RayDirection bottom = CameraRayMath.screenRay(frameState, 0.0F, -1.0F, rayScale);
        float expectedSign = Math.signum(camera.pitchUpDegrees());
        require(expectedSign != 0.0F, message + " requires non-zero pitch");
        require(center.y() * expectedSign > 0.99F, message + " center ray should follow steep pitch");
        require(top.y() * expectedSign > 0.75F, message + " top ray should remain finite near steep pitch");
        require(bottom.y() * expectedSign > 0.75F, message + " bottom ray should remain finite near steep pitch");
    }

    private record SimulatedPlayerCamera(
            long sequence,
            double x,
            double y,
            double z,
            float yawRightDegrees,
            float pitchUpDegrees
    ) {
        private static final float PROJECTION_60_DEGREE_VERTICAL_M00 = 0.97427857F;
        private static final float PROJECTION_60_DEGREE_VERTICAL_M11 = 1.7320508F;

        private SimulatedPlayerCamera {
            require(sequence >= 0L, "simulated camera sequence must not be negative");
            require(Double.isFinite(x), "simulated camera x must be finite");
            require(Double.isFinite(y), "simulated camera y must be finite");
            require(Double.isFinite(z), "simulated camera z must be finite");
            require(Float.isFinite(yawRightDegrees), "simulated camera yaw must be finite");
            require(Float.isFinite(pitchUpDegrees), "simulated camera pitch must be finite");
            require(Math.abs(pitchUpDegrees) < 90.0F, "simulated camera pitch must stay inside the finite view cone");
        }

        private static SimulatedPlayerCamera fromYawRightAndPitch(
                long sequence,
                double x,
                double y,
                double z,
                float yawRightDegrees,
                float pitchUpDegrees
        ) {
            return new SimulatedPlayerCamera(sequence, x, y, z, yawRightDegrees, pitchUpDegrees);
        }

        private RendererFrameState toFrameState() {
            CameraBasis basis = basis();
            return new RendererFrameState(
                    sequence,
                    true,
                    1920,
                    1080,
                    x,
                    y,
                    z,
                    pitchUpDegrees,
                    yawRightDegrees,
                    basis.forwardX(),
                    basis.forwardY(),
                    basis.forwardZ(),
                    basis.rightX(),
                    basis.rightY(),
                    basis.rightZ(),
                    basis.upX(),
                    basis.upY(),
                    basis.upZ(),
                    PROJECTION_60_DEGREE_VERTICAL_M00,
                    PROJECTION_60_DEGREE_VERTICAL_M11,
                    1.0F,
                    0.0F,
                    -1.0F,
                    0.0F,
                    false,
                    true
            );
        }

        private SimulatedPosition moveForward(double distance) {
            CameraBasis basis = basis();
            return moveHorizontal(basis.forwardX(), basis.forwardZ(), distance);
        }

        private SimulatedPosition moveBackward(double distance) {
            CameraBasis basis = basis();
            return moveHorizontal(-basis.forwardX(), -basis.forwardZ(), distance);
        }

        private SimulatedPosition strafeRight(double distance) {
            CameraBasis basis = basis();
            return moveHorizontal(basis.rightX(), basis.rightZ(), distance);
        }

        private SimulatedPosition strafeLeft(double distance) {
            CameraBasis basis = basis();
            return moveHorizontal(-basis.rightX(), -basis.rightZ(), distance);
        }

        private SimulatedPlayerCamera turnRight(float degrees) {
            return new SimulatedPlayerCamera(sequence + 1L, x, y, z, yawRightDegrees + degrees, pitchUpDegrees);
        }

        private SimulatedPlayerCamera turnLeft(float degrees) {
            return turnRight(-degrees);
        }

        private SimulatedPlayerCamera withPitch(float pitchUpDegrees) {
            return new SimulatedPlayerCamera(sequence + 1L, x, y, z, yawRightDegrees, pitchUpDegrees);
        }

        private float forwardX() {
            return basis().forwardX();
        }

        private float rightX() {
            return basis().rightX();
        }

        private float rightZ() {
            return basis().rightZ();
        }

        private CameraBasis basis() {
            double yaw = Math.toRadians(yawRightDegrees);
            double pitch = Math.toRadians(pitchUpDegrees);
            float sinYaw = (float) Math.sin(yaw);
            float cosYaw = (float) Math.cos(yaw);
            float sinPitch = (float) Math.sin(pitch);
            float cosPitch = (float) Math.cos(pitch);

            float forwardX = sinYaw * cosPitch;
            float forwardY = sinPitch;
            float forwardZ = -cosYaw * cosPitch;
            float rightX = cosYaw;
            float rightY = 0.0F;
            float rightZ = sinYaw;
            float upX = rightY * forwardZ - rightZ * forwardY;
            float upY = rightZ * forwardX - rightX * forwardZ;
            float upZ = rightX * forwardY - rightY * forwardX;
            return CameraBasis.normalized(forwardX, forwardY, forwardZ, rightX, rightY, rightZ, upX, upY, upZ);
        }

        private SimulatedPosition moveHorizontal(float directionX, float directionZ, double distance) {
            require(Double.isFinite(distance), "simulated movement distance must be finite");
            double length = Math.sqrt(directionX * directionX + directionZ * directionZ);
            require(length > 1.0e-6D, "simulated horizontal movement direction must be non-zero");
            double scale = distance / length;
            return new SimulatedPosition(x + directionX * scale, y, z + directionZ * scale);
        }
    }

    private record CameraBasis(
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ
    ) {
        private static CameraBasis normalized(
                float forwardX,
                float forwardY,
                float forwardZ,
                float rightX,
                float rightY,
                float rightZ,
                float upX,
                float upY,
                float upZ
        ) {
            float forwardLength = vectorLength(forwardX, forwardY, forwardZ, "simulated camera forward");
            float rightLength = vectorLength(rightX, rightY, rightZ, "simulated camera right");
            float upLength = vectorLength(upX, upY, upZ, "simulated camera up");
            return new CameraBasis(
                    forwardX / forwardLength,
                    forwardY / forwardLength,
                    forwardZ / forwardLength,
                    rightX / rightLength,
                    rightY / rightLength,
                    rightZ / rightLength,
                    upX / upLength,
                    upY / upLength,
                    upZ / upLength
            );
        }

        private static float vectorLength(float x, float y, float z, String name) {
            float lengthSquared = x * x + y * y + z * z;
            require(Float.isFinite(lengthSquared) && lengthSquared > 1.0e-12F, name + " must be finite and non-zero");
            return (float) Math.sqrt(lengthSquared);
        }
    }

    private record SimulatedPosition(double x, double y, double z) {
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static long checkedStressBytes(int ints) {
        if (ints < 0) {
            throw new IllegalArgumentException("int count must not be negative");
        }
        return (long) ints * Integer.BYTES;
    }

    private static int checkedStressInt(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("stress value must not be negative");
        }
        return value;
    }

    private static SectionKey stressSectionKey(int id) {
        if (id < 0) {
            throw new IllegalArgumentException("stress section id must not be negative");
        }
        return new SectionKey(id & 0x3FF, (id >>> 10) & 0x3F, id >>> 16);
    }

    private static int stressMcDynamicFaceCount(
            int frame,
            int section,
            int salt,
            int minFaces,
            int maxFaces
    ) {
        if (minFaces <= 0 || maxFaces < minFaces) {
            throw new IllegalArgumentException("invalid MC dynamic face range");
        }
        int value = frame * 1_103_515_245 + section * 65_537 + salt * 4_099;
        value ^= value >>> 16;
        return minFaces + Math.floorMod(value, maxFaces - minFaces + 1);
    }

    private static long markTouchedMaterialSlot(
            int frame,
            int slot,
            int faceCount,
            int[] touchedFrames,
            int[] touchedFaces
    ) {
        if (slot < 0 || slot >= touchedFrames.length || touchedFrames.length != touchedFaces.length) {
            throw new IllegalArgumentException("invalid touched material slot table");
        }
        if (faceCount <= 0) {
            throw new IllegalArgumentException("faceCount must be positive");
        }
        long previousFacesThisFrame = touchedFrames[slot] == frame ? touchedFaces[slot] : 0L;
        touchedFrames[slot] = frame;
        touchedFaces[slot] = faceCount;
        return faceCount - previousFacesThisFrame;
    }

    private static int stressMaterialSlotLayoutHash(
            MaterialSlotAllocator materialSlots,
            SectionKey[] activeKeys
    ) {
        int result = 1;
        for (int index = 0; index < activeKeys.length; index++) {
            SectionKey key = Objects.requireNonNull(activeKeys[index], "active stress section key");
            Integer slot = materialSlots.slotFor(key);
            if (slot == null) {
                throw new AssertionError("missing material slot for active stress key " + key);
            }
            result = 31 * result + index;
            result = 31 * result + slot;
            result = 31 * result + key.x();
            result = 31 * result + key.y();
            result = 31 * result + key.z();
        }
        return result;
    }

    private static int[] stressTexturePixels(int texture, int frame, int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("texture size must be positive");
        }
        int[] pixels = new int[Math.multiplyExact(size, size)];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int value = texture * 1_103_515_245 + frame * 65_537 + x * 257 + y * 4_099;
                int red = 96 + ((value >>> 3) & 0x7F);
                int green = 24 + ((value >>> 11) & 0x7F);
                int blue = 8 + ((value >>> 19) & 0x3F);
                pixels[y * size + x] = rgba8(red, green, blue, 255);
            }
        }
        return pixels;
    }

    private static void putPixel(byte[] target, int pixelIndex, int rgba8) {
        int byteOffset = pixelIndex * Integer.BYTES;
        target[byteOffset] = (byte) rgba8;
        target[byteOffset + 1] = (byte) (rgba8 >>> 8);
        target[byteOffset + 2] = (byte) (rgba8 >>> 16);
        target[byteOffset + 3] = (byte) (rgba8 >>> 24);
    }

    private static RtSceneMaterialTable.SectionMaterial stressSectionMaterial(int seed, int faces) {
        return stressSectionMaterial(seed, faces, new int[0]);
    }

    private static RtSceneMaterialTable.SectionMaterial maskedSlotMaterial(
            int blockStateId,
            int firstMaskedTexture,
            int secondMaskedTexture,
            int opaqueTexture
    ) {
        int metadata = top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection.POSITIVE_Z.ordinal() << 8
                | (SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE << 24);
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);
        int[] records = new int[3 * TEST_INTS_PER_FACE_RECORD];
        System.arraycopy(singlePackedFaceRecord(blockStateId, metadata, 0, opaqueTexture, uv0, uv1, uv2, uv3),
                0, records, 0, TEST_INTS_PER_FACE_RECORD);
        System.arraycopy(singlePackedFaceRecord(blockStateId, metadata, 0, 0x4000_0000 | firstMaskedTexture, uv0, uv1, uv2, uv3),
                0, records, TEST_INTS_PER_FACE_RECORD, TEST_INTS_PER_FACE_RECORD);
        System.arraycopy(singlePackedFaceRecord(blockStateId, metadata, 0, 0x4000_0000 | secondMaskedTexture, uv0, uv1, uv2, uv3),
                0, records, 2 * TEST_INTS_PER_FACE_RECORD, TEST_INTS_PER_FACE_RECORD);
        return new RtSceneMaterialTable.SectionMaterial(records, 1);
    }

    private static int[] singlePackedFaceRecord(
            int blockStateId,
            int metadata,
            int mapColor,
            int textureInfo,
            int uv0,
            int uv1,
            int uv2,
            int uv3
    ) {
        int[] record = new int[TEST_INTS_PER_FACE_RECORD];
        record[0] = blockStateId;
        record[1] = metadata;
        record[2] = mapColor;
        record[3] = textureInfo;
        record[4] = uv0;
        record[5] = uv1;
        record[6] = uv2;
        record[7] = uv3;
        int direction = (metadata >>> 8) & 0xFF;
        FaceDirection faceDirection = direction >= 0 && direction < FaceDirection.values().length
                ? FaceDirection.values()[direction]
                : FaceDirection.POSITIVE_Y;
        int vertexLighting = VanillaQuadLighting.packFlatVertex(mapColor, faceDirection);
        record[8] = vertexLighting;
        record[9] = vertexLighting;
        record[10] = vertexLighting;
        record[11] = vertexLighting;
        return record;
    }

    private static RtSceneMaterialTable.SectionMaterial stressSectionMaterial(int seed, int faces, int[] textureIds) {
        if (faces <= 0) {
            throw new IllegalArgumentException("faces must be positive");
        }
        textureIds = Arrays.copyOf(Objects.requireNonNull(textureIds, "textureIds"), textureIds.length);
        int[] records = new int[faces * TEST_INTS_PER_FACE_RECORD];
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);
        for (int face = 0; face < faces; face++) {
            int offset = face * TEST_INTS_PER_FACE_RECORD;
            int value = seed * 1_103_515_245 + face * 12_345;
            int fluidAmount = (value >>> 3) & 7;
            int direction = face % 6;
            int lightEmission = (value >>> 11) & 15;
            int flags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                    | (fluidAmount == 0 ? 0 : SectionVoxelSnapshot.FLAG_LIQUID)
                    | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
            records[offset] = 10_000 + seed * 31 + face;
            records[offset + 1] = fluidAmount | (direction << 8) | (lightEmission << 16) | (flags << 24);
            records[offset + 2] = 0x303030 | ((value >>> 8) & 0x00C0C0C0);
            records[offset + 3] = textureIds.length == 0 ? 0 : textureIds[Math.floorMod(seed + face, textureIds.length)];
            records[offset + 4] = uv0;
            records[offset + 5] = uv1;
            records[offset + 6] = uv2;
            records[offset + 7] = uv3;
            int vertexLighting = VanillaQuadLighting.packVertex(
                    VanillaQuadLighting.SMOOTH_LIGHT_MAX,
                    VanillaQuadLighting.SMOOTH_LIGHT_MAX,
                    VanillaQuadLighting.cardinalShade(top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection.values()[direction])
            );
            records[offset + 8] = vertexLighting;
            records[offset + 9] = vertexLighting;
            records[offset + 10] = vertexLighting;
            records[offset + 11] = vertexLighting;
        }
        return new RtSceneMaterialTable.SectionMaterial(records);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0e-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void requireDirection(
            CameraRayMath.RayDirection actual,
            float expectedX,
            float expectedY,
            float expectedZ,
            String message
    ) {
        requireNear(actual.x(), expectedX, message + " x");
        requireNear(actual.y(), expectedY, message + " y");
        requireNear(actual.z(), expectedZ, message + " z");
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
