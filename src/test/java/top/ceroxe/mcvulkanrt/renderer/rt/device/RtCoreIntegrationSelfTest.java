package top.ceroxe.mcvulkanrt.renderer.rt.device;

import org.lwjgl.vulkan.VK10;
import com.mojang.blaze3d.pipeline.RenderTarget;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.FastInverseSqrt;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.SectionRevisionSnapshot;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapState;
import top.ceroxe.mcvulkanrt.renderer.orchestration.work.SectionWorkLane;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.*;
import top.ceroxe.mcvulkanrt.renderer.rt.device.*;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.material.*;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.*;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.*;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionEncodedSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.VanillaQuadLighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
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

/**
 * Covers only interactions that deliberately span subsystem boundaries.
 * Focused runtime, device, and pipeline contracts live beside their owners.
 */
public final class RtCoreIntegrationSelfTest {
    private static final int VK_SUCCESS = 0;
    private static final int VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU = 1;
    private static final int VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU = 2;
    private static final int VK_API_VERSION_1_2 = makeApiVersion(1, 2, 0);
    private static final int TEST_INTS_PER_SECTION_RECORD = 4;
    private static final int TEST_INTS_PER_FACE_RECORD = 12;
    private static final int NVIDIA_VENDOR_ID = 0x10DE;
    private static final int AMD_VENDOR_ID = 0x1002;
    private static final int INTEL_VENDOR_ID = 0x8086;

    private RtCoreIntegrationSelfTest() {
    }

    public static void main(String[] args) {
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
        keepsBlasCapacityBoundedUnderAuthoritativeVisibility();
        retainsAdaptiveBlasBatchForIncompleteForegroundCoverage();
        countsOnlyAuthoritativeViewCoverageAsUncovered();
        preservesAllResidentAdmissionForNativeDiagnostics();
        buildsBoundedFarFieldProxyFromAuthoritativeFaces();
        defersFarFieldProxyUntilEverySourceMeshIsPublished();
        preservesFarFieldCutoutAndCoverageContracts();
        rejectsInvalidDynamicRenderSceneInputs();
        disablesWhenNativeBackendUpdateFailsAndClosesResources();
        throttlesBackendSummaryOnEmptyFramePumps();
        throttlesBackendSummaryOnChangedFramePumps();
        forwardsFrameStateToReadyBackendOnEmptyFrames();
        forwardsLatestFrameSnapshotFromReadyBackend();
        forwardsLatestSharedFrameSequenceFromReadyBackend();
        forwardsSharedFramePresentationAcknowledgement();
        forwardsLastPresentedVulkanFrameReplay();
        forwardsRuntimeActivityFromReadyBackend();
        forwardsSceneReadinessFromReadyBackend();
        queuesSectionBlasBuildsWithBackpressure();
        keepsOneSectionBlasBuildOwnerAcrossViewRevisions();
        treatsEquivalentRemeshAsSameSourceGeneration();
        preservesFirstCompletedBlasAcrossPureNeighborSuccessor();
        keepsPendingSectionCapacityBoundedToResidentWindow();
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
        resolvesStableDynamicMaterialNamespaceInEveryHitShader();
        keepsEmissiveFluidsOutOfWaterTintFallback();
        keepsTranslucentLiquidClosestHitDataDriven();
        keepsShaderTextureSamplingInSpriteLocalHalfOpenDomain();
        preservesBoundedMultilayerMaterialComposition();
        keepsRenderReplacementOutsideVanillaLoadingReleasePath();
        keepsMaskedEmittersOutOfFullWhiteEmissivePath();
        bakesVanillaLightmapLutFromOriginalShaderFormula();
        keepsClosestHitShaderOnVanillaLightmapOnly();
        appliesCameraFluidMediumInRaygen();
        intersectsWeatherColumnsAsCameraFacingBillboards();
        boundsDynamicShaderLoopsByUploadedCounts();
        meetsThousandFpsVanillaLightmapParityStressGate();
        meetsThousandFpsVanillaQuadLightingParityStressGate();
        meetsThousandFpsRtClosestHitVanillaLightingParityStressGate();
        rejectsMismatchedTlasMaterialSnapshots();
        packsDynamicSceneWithStableLayout();
        packsBlockDecalsWithStableLayout();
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
        forcesImmutableMaterialBuffersWhileFramesAreInFlight();
        gatesStableFrameReadinessBeforeBuildingActiveSceneView();
        keepsCommittedFrontRenderingDuringSuccessorConvergence();
        readsPreBuildGpuBacklogForStreaming();
        separatesActiveViewMaterialRefreshFromTopologyRebuild();
        retainsPresentedFrontInPhysicalAdmissionUntilAcknowledged();
        defersEmptySuccessorRetirementUntilPresentationReleasesCommittedFront();
        excludesPresentationOwnedSectionsFromBlasCacheEviction();
        replacesFullActiveWindowDespitePendingSourceOwnership();
        auditsEveryPersistentTlasInputCacheMissCause();
        requiresMonotonicAuthoritativeWorldViewPromotion();
        invalidatesSectionContentRevisionSnapshotOnContentOwnershipChange();
        canonicalizesRendererViewSectionsWithoutRepeatedSorting();
        publishesActiveMembershipAsSingleKeyDeltas();
        promotesReusableMaterialBufferPoolTowardCapacityHighWater();
        declaresEveryPersistentMaterialBufferCopyRole();
        summarizesRtFrameForegroundCoverage();
        defersSparseInitialWorldTlas();
        defersBackloggedStreamingWorldTlasWhenStreamingBuildsAreDisabled();
        coalescesBackloggedStreamingWorldTlasByDefault();
        doesNotCoalesceStableWorldTlasAcrossSectionMaterialRevision();
        predictsWorldTlasPresentationBlockBeforeSubmission();
        separatesStreamingTerrainFromInteractiveWorldTlasUrgency();
        keepsBoundDynamicGenerationDispatchingDuringNextGenerationBuild();
        preservesCurrentWorldTlasForAcceptedInteractiveTerrainUpdate();
        prioritizesTerrainBuildsBeforeStreamingFrames();
        keepsBackgroundConvergenceRunningUntilWorldTlasIsCurrent();
        keepsWorldTlasConvergenceOutOfForegroundBudgetStarvation();
        rejectsDynamicBindFromStaleScenePublication();
        doesNotResubmitUrgentWorldSceneWhileMaterialUploadIsPending();
        clearsInteractiveUrgencyAfterMaterialOnlyConvergence();
        submitsMaterialOnlyUploadForStableWorldTlasMaterialChanges();
        rejectsMaterialSnapshotBeforeAllocatingMismatchedTlasInputs();
        blocksStableFrameFastPathWhenTextureCatalogAdvances();
        defersStreamingWorldSceneMaterialUpload();
        handlesCompletedStreamingWorldTlasByFreshnessAndUrgency();
        protectsBoundForegroundCoverageAcrossStreamingTlasUpdates();
        defersWorldTlasDescriptorMutationWhileFrameIsPending();
        preservesLiveWorldTlasAcrossTransientEmptyInput();
        protectsOnlyLiveWorldTlasSectionRevisions();
        keepsRetiredSectionBlasesBehindResourceRevisionBarrier();
        keepsInactiveFarFieldBlasesBehindSceneAndResourceBarriers();
        selectsExternalMemoryTypeFromCompatibleDeviceLocalHeap();
        System.out.println("RtCoreIntegrationSelfTest passed");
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

    private static void keepsBlasCapacityBoundedUnderAuthoritativeVisibility() {
        RtSectionBlasCache.PendingBuildQueue queue = new RtSectionBlasCache.PendingBuildQueue(4096, Long.MAX_VALUE);
        for (int index = 0; index < 32_768; index++) {
            queue.enqueue(singleFaceMesh(new SectionKey(index, 4, 0), index + 1));
        }
        require(queue.sectionCapacity() == 4096,
                "full Minecraft authority must not resize the bounded native build queue");
        require(queue.size() == 4096,
                "native pending residency must remain inside the configured working-set budget");
        require(queue.evictedSections() == 32_768L - 4096L,
                "off-window source work must yield slots instead of accumulating toward authority size");
    }

    private static void retainsAdaptiveBlasBatchForIncompleteForegroundCoverage() {
        RtSectionBlasCache.AdaptiveBuildBudget.Limits adaptive =
                new RtSectionBlasCache.AdaptiveBuildBudget.Limits(20, 480_000L);
        require(
                RtSectionBlasCache.foregroundBootstrapLimits(adaptive, 128, 3_072_000L, true)
                        .equals(adaptive),
                "initial authoritative coverage must retain the measured adaptive frame budget"
        );
        require(
                RtSectionBlasCache.foregroundBootstrapLimits(adaptive, 128, 3_072_000L, false).equals(adaptive),
                "steady-state BLAS work must retain the adaptive frame budget"
        );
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
                0x00F0_00F0,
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
        require(warmupWest == warmupEast,
                "incomplete exact BLAS warm-up must keep one immutable proxy topology across camera movement");
        require(planner.cachedPlanHits() == 2L && planner.cachedPlanMisses() == 3L,
                "only source or Base-availability generations may invalidate persistent warm-up admission");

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
        require(planner.cachedPlanHits() == 3L && planner.cachedPlanMisses() == 3L,
                "camera position and yaw must both reuse the resident-generation admission");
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
                Map.of(sourceKey, farFieldSource(sourceMesh))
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

    private static void defersFarFieldProxyUntilEverySourceMeshIsPublished() {
        SectionKey firstSource = new SectionKey(0, 0, 0);
        SectionKey secondSource = new SectionKey(1, 0, 0);
        RtSectionInstanceAdmission.FarFieldCell cell = new RtSectionInstanceAdmission.FarFieldCell(
                new RtSectionInstanceAdmission.FarFieldCellKey(0, 0, 2),
                List.of(firstSource, secondSource),
                0L
        );
        SectionTriangleMesh firstMesh = twoUpwardFaceMesh(firstSource, 1, 5);
        SectionTriangleMesh secondMesh = twoUpwardFaceMesh(secondSource, 1, 5);
        RtSectionSourcePublication releasedIdentity = farFieldSource(firstMesh).withoutPayload();

        require(!RtFarFieldBlasCache.sourcePublicationsCoverCell(
                        cell, Map.of(firstSource, farFieldSource(firstMesh))
                ),
                "a FarField cell must remain deferred while any asynchronously published source mesh is absent");
        require(RtFarFieldBlasCache.sourcePublicationsCoverCell(
                        cell,
                        Map.of(
                                firstSource, farFieldSource(firstMesh),
                                secondSource, farFieldSource(secondMesh)
                        )
                ),
                "a FarField cell may build only after one coherent source-mesh snapshot covers every source section");
        require(!releasedIdentity.hasPayload()
                        && releasedIdentity.hasFarFieldPayload()
                        && releasedIdentity.geometryGeneration() == 1L
                        && releasedIdentity.materialGeneration() == 1L,
                "releasing heavy Base payload must preserve one coherent compact FarField generation");
        require(RtFarFieldBlasCache.sourcePublicationsCoverCell(
                        new RtSectionInstanceAdmission.FarFieldCell(
                                cell.key(), List.of(firstSource), cell.distanceSquared()
                        ),
                        Map.of(firstSource, releasedIdentity)
                ),
                "a released Base publication must remain independently buildable by FarField");
        require(releasedIdentity.requireFarFieldSource().faceCount() <= 96,
                "FarField source retention must remain bounded independently of exact mesh complexity");
        require(expectFailure(() -> new RtSectionSourcePublication(
                        firstMesh, null, 1L, 1L
                )) instanceof IllegalArgumentException,
                "source mesh and material payload lanes must never publish independently");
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
                Map.of(sourceKey, farFieldSource(sourceMesh))
        );

        require(proxy.faceCount() == 2, "different directional proxy buckets must remain independent");
        require(proxy.secondGeometryFaceOffset() == 1,
                "mixed FarField proxy geometry must place cutout faces after the opaque prefix");
        require(proxy.geometryParts().size() == 2
                        && proxy.geometryParts().get(0).opaque()
                        && !proxy.geometryParts().get(1).opaque(),
                "FarField BLAS geometry parts must preserve opaque and any-hit ownership");
        RtSceneMaterialTable.SectionMaterial material =
                RtSceneMaterialTable.SectionMaterial.fromFarFieldProxy(
                        proxy, Map.of(sourceKey, farFieldSource(sourceMesh))
                );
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

    private static RtSectionSourcePublication farFieldSource(SectionTriangleMesh mesh) {
        return new RtSectionSourcePublication(
                mesh,
                RtSceneMaterialTable.SectionMaterial.fromMesh(mesh),
                1L,
                1L
        );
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

        int[] failedSequenceObservations = {0};
        GuardedRtCore failing = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public long latestSharedFrameSequence() {
                throw new IllegalStateException(
                        failedSequenceObservations[0]++ == 0 ? "sequence boom first" : "sequence boom latest"
                );
            }

            @Override
            public String summary() {
                return "nativeBackend=failingSharedSequenceProbe";
            }
        });
        failing.acceptCapability(capability(true));
        failing.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch(), frameState(45L)));

        require(failing.latestSharedFrameSequence() == -1L, "shared frame sequence failure should be guarded");
        require(failing.latestSharedFrameSequence() == -1L, "repeated shared frame sequence failure should be guarded");
        String failureSummary = failing.summary().backendSummary();
        require(
                failureSummary.contains("backendFailure{count=2"),
                "repeated guarded failures must retain a monotonic failure count"
        );
        require(
                failureSummary.contains("first=OBSERVATION/latestSharedFrameSequence:java.lang.IllegalStateException:sequence boom first"),
                "failure snapshot must retain the first observation root cause"
        );
        require(
                failureSummary.contains("latest=OBSERVATION/latestSharedFrameSequence:java.lang.IllegalStateException:sequence boom latest"),
                "failure snapshot must publish the latest observation root cause"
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

    private static void forwardsLastPresentedVulkanFrameReplay() {
        boolean[] replayed = {false};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public boolean presentLastPresentedToMinecraftVulkanTarget(RenderTarget mainTarget) {
                replayed[0] = true;
                return true;
            }

            @Override
            public String summary() {
                return "nativeBackend=lastPresentedReplayProbe";
            }
        });
        require(!rtCore.presentLastPresentedToMinecraftVulkanTarget(null),
                "not-ready RT core must not replay a presented Vulkan frame");
        rtCore.acceptCapability(capability(true));
        require(rtCore.presentLastPresentedToMinecraftVulkanTarget(null),
                "ready RT core must forward the retained Vulkan-frame replay");
        require(replayed[0], "retained Vulkan-frame replay must reach the native presentation owner");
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
        SectionKey interactive = new SectionKey(39, 4, 40);
        queue.enqueue(singleFaceMesh(background, 6), SectionWorkLane.BACKGROUND);
        queue.enqueue(singleFaceMesh(foreground, 7), SectionWorkLane.FOREGROUND);
        queue.enqueue(singleFaceMesh(interactive, 8), SectionWorkLane.INTERACTIVE);
        SectionTriangleMesh prioritized = queue.pollNext(0, 0L, 8, Long.MAX_VALUE);
        require(prioritized != null && prioritized.key().equals(interactive),
                "interactive topology must preempt ordinary foreground streaming work");
        SectionTriangleMesh foregroundPolled = queue.pollNext(0, 0L, 8, Long.MAX_VALUE);
        require(foregroundPolled != null && foregroundPolled.key().equals(foreground),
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

        RtSectionBlasCache.PendingBuildQueue prioritizedQueue =
                new RtSectionBlasCache.PendingBuildQueue(2, Long.MAX_VALUE);
        prioritizedQueue.enqueue(singleFaceMesh(first, 1), SectionWorkLane.FOREGROUND);
        prioritizedQueue.enqueue(singleFaceMesh(second, 2), SectionWorkLane.BACKGROUND);
        prioritizedQueue.enqueue(singleFaceMesh(third, 3), SectionWorkLane.BACKGROUND);
        require(prioritizedQueue.contains(first),
                "successor foreground must survive background lookahead overflow");
        require(!prioritizedQueue.contains(second),
                "pending overflow must evict background before the successor foreground");
        require(prioritizedQueue.contains(third), "newest background source generation must be retained");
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

    private static void keepsPendingSectionCapacityBoundedToResidentWindow() {
        RtSectionBlasCache.PendingBuildQueue queue = new RtSectionBlasCache.PendingBuildQueue(4, Long.MAX_VALUE);
        require(queue.initialSectionCapacity() == 4,
                "the configured native queue budget must remain authoritative");
        require(queue.sectionCapacity() == 4,
                "resident source arrivals must not grow the fixed working-set budget");
        for (int index = 0; index < 786; index++) {
            queue.enqueue(singleFaceMesh(new SectionKey(index, 4, 0), index + 1));
        }
        require(queue.size() == 4,
                "only the bounded build frontier may remain queued");
        require(queue.evictedSections() == 782L,
                "older off-frontier work must yield its queue slot deterministically");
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
        require(foregroundLimits.maxBuilds() == 16,
                "one foreground BLAS recording must remain a preemptible bounded page");
        require(foregroundLimits.maxTriangles() == 384_000L,
                "foreground priority must not create an unbounded single Vulkan command recording");
        RtSectionBlasCache.AdaptiveBuildBudget.Limits interactiveLimits =
                RtSectionBlasCache.submissionLimits(frameLimits, true, true);
        require(interactiveLimits.maxBuilds() == 1,
                "one block-mutation BLAS must own an independently preemptible recording page");
        require(interactiveLimits.maxTriangles() == 96_000L,
                "interactive BLAS pages must not absorb ordinary camera-coverage work");
        RtSectionBlasCache.AdaptiveBuildBudget.Limits backgroundLimits =
                RtSectionBlasCache.submissionLimits(frameLimits, false);
        require(backgroundLimits.maxBuilds() == 32,
                "background BLAS batches must amortize promoted lookahead recording without consuming foreground capacity");
        require(backgroundLimits.maxTriangles() == 384_000L,
                "background BLAS batches must bound single-queue work while avoiding an 8-section convergence ceiling");

        RtSectionBlasCache.AdaptiveBuildBudget.Limits alreadySmall =
                new RtSectionBlasCache.AdaptiveBuildBudget.Limits(4, 48_000L);
        require(RtSectionBlasCache.submissionLimits(alreadySmall, true).equals(alreadySmall),
                "foreground latency policy must never inflate a reduced frame budget");
        require(RtSectionBlasCache.backgroundCapacity(12) == 3,
                "background BLAS work must occupy at most one quarter of in-flight batch ownership");
        require(RtSectionBlasCache.backgroundBatchCapacity(12) == 2,
                "lookahead must retain both 32-section batches needed by one immutable successor");
        require(RtSectionBlasCache.backgroundBatchCapacity(1) == 1,
                "single-slot devices must preserve a valid bounded background window");
        require(RtSectionBlasCache.effectiveSubmissionWindow(12, 1) == 12,
                "one ordered Vulkan queue must retain independently recorded foreground batches");
        require(RtSectionBlasCache.effectiveSubmissionWindow(12, 3) == 12,
                "the BLAS submission window must retain configured recording capacity across queue counts");
        require(RtSectionBlasCache.effectiveSubmissionWindow(2, 3) == 2,
                "the configured submission ceiling must remain authoritative on wider devices");
        require(RtSectionBlasCache.gpuSubmissionWindow(1) == 1,
                "one ordered Vulkan queue must retain only one non-preemptible BLAS page");
        require(RtSectionBlasCache.gpuSubmissionWindow(3) == 3,
                "independent ordered queues may each retain one submitted BLAS page");
        require(expectFailure(() -> RtSectionBlasCache.submissionLimits(frameLimits, false, true))
                        instanceof IllegalArgumentException,
                "interactive submission must never bypass foreground ownership");
        require(VulkanRtDeviceContext.requestedQueueCount(1) == 1,
                "single-queue devices must retain one ordered RHI queue");
        require(VulkanRtDeviceContext.requestedQueueCount(8) == 1,
                "build and frame work must share one queue until cross-queue GPU dependencies exist");
        require(RtSectionBlasCache.backgroundCapacity(512) == 128,
                "background section retention must leave deterministic foreground capacity");
        require(RtSectionBlasCache.remainingBackgroundCapacity(512, 96) == 32,
                "the second lookahead batch must consume only the remaining background section reservation");
        require(RtSectionBlasCache.remainingBackgroundCapacity(512, 128) == 0,
                "background admission must stop exactly at its reserved section boundary");
        require(expectFailure(() -> RtSectionBlasCache.remainingBackgroundCapacity(512, -1))
                        instanceof IllegalArgumentException,
                "background section admission must reject corrupt negative retained accounting");
        require(RtSectionBlasCache.backgroundCapacity(1_073_741_824L) == 268_435_456L,
                "background source retention must leave deterministic foreground byte capacity");
        require(RtSectionBlasCache.remainingBackgroundCapacity(1_073_741_824L, 251_658_240L)
                        == 16_777_216L,
                "large lookahead meshes must be clipped to the remaining background byte reservation");
        require(RtSectionBlasCache.remainingBackgroundCapacity(1_073_741_824L, 268_435_456L) == 0L,
                "background admission must stop exactly at its reserved byte boundary");
        require(expectFailure(() -> RtSectionBlasCache.remainingBackgroundCapacity(1_073_741_824L, -1L))
                        instanceof IllegalArgumentException,
                "background byte admission must reject corrupt negative retained accounting");
        require(RtSectionBlasCache.backgroundCapacity(1) == 1,
                "single-slot devices must retain background forward progress");
        require(RtSectionBlasCache.compareBuildSubmissionPriority(true, 9L, false, 1L) < 0,
                "new authoritative-view requests must outrank older unstarted background recording");
        require(RtSectionBlasCache.compareBuildSubmissionPriority(false, 1L, false, 2L) < 0,
                "equal-priority BLAS requests must retain deterministic FIFO ownership");
        require(RtSectionBlasCache.submissionLimits(
                new RtSectionBlasCache.AdaptiveBuildBudget.Limits(128, 3_072_000L),
                true
        ).equals(new RtSectionBlasCache.AdaptiveBuildBudget.Limits(16, 384_000L)),
                "foreground priority must use bounded preemptible recording pages");
        require(RtSectionBlasCache.submissionLimits(
                new RtSectionBlasCache.AdaptiveBuildBudget.Limits(128, 3_072_000L),
                false
        ).equals(new RtSectionBlasCache.AdaptiveBuildBudget.Limits(32, 384_000L)),
                "background throughput pages must remain bounded independently of frame admission");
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
        require(!RtSectionBlasCache.shouldApplyCompletedBuildResults(true, false),
                "completed initial-front BLAS results must honor the frame budget");
        require(!RtSectionBlasCache.shouldApplyCompletedBuildResults(false, false),
                "steady-state BLAS application must continue honoring the foreground frame budget");
        require(RtSectionBlasCache.shouldApplyCompletedBuildResults(false, true),
                "available steady-state budget must continue applying completed BLAS results");
    }

    private static void keepsDefaultStreamingBudgetsAlignedWithRtWorldLoading() {
        top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget budget =
                top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget.DEFAULT;
        require(budget.maxCpuBuildsInFlight() >= 24 && budget.maxCpuBuildsInFlight() <= 128,
                "heap-aware CPU build queue must feed the foreground without retaining a streamed world");
        require(budget.maxCompletedBuildsWaiting() >= 16 && budget.maxCompletedBuildsWaiting() <= 96,
                "heap-aware completed queue must absorb a bounded worker burst");
        require(budget.maxRtPendingMeshSections() >= 128 && budget.maxRtPendingMeshSections() <= 1024,
                "heap-aware RT pending queue must remain view-scale");
        require(budget.maxRtPendingMeshBytes() >= 64L * 1024L * 1024L
                        && budget.maxRtPendingMeshBytes() <= 512L * 1024L * 1024L,
                "heap-aware RT pending bytes must preserve Minecraft generation headroom");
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
                new int[]{top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 0.0F)},
                new int[]{top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 0.0F)},
                new int[]{top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 1.0F)},
                new int[]{top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 1.0F)},
                new byte[]{1},
                new byte[]{0}
        );

        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material));

        require(material.meshBackedPublication(),
                "new terrain generations must stream packed records from immutable mesh lanes without a full int array");
        RtSceneMaterialTable.SectionMaterial detachedMaterial = material.detachedPublication();
        require(!detachedMaterial.meshBackedPublication(),
                "crossing into persistent material ownership must sever the source mesh reference");
        require(detachedMaterial.equals(material)
                        && detachedMaterial.hashCode() == material.hashCode()
                        && Arrays.equals(detachedMaterial.faceRecords(), material.faceRecords()),
                "detaching a material publication must preserve identity content, hash, and packed face bytes");
        require(detachedMaterial.detachedPublication() == detachedMaterial,
                "detaching an already compact publication must be allocation-free");
        require(material.matchesMesh(mesh),
                "packed section material must recognize its exact source mesh without allocating a replacement");
        require(material.faceRecordHash() == RtSceneMaterialTable.SectionMaterial.meshRecordHash(mesh),
                "allocation-free mesh fingerprint must exactly match the packed material record hash");
        int[] changedRecords = material.faceRecords();
        changedRecords[3] ^= 1;
        require(!new RtSceneMaterialTable.SectionMaterial(changedRecords).matchesMesh(mesh),
                "material reuse must reject any packed texture-generation change");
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
        require(snapshot.faceRecords()[4] == top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 0.0F),
                "first vertex UV should be stored in the second material uvec4");
        require(snapshot.faceRecords()[5] == top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 0.0F),
                "second vertex UV should be stored in the second material uvec4");
        require(snapshot.faceRecords()[6] == top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 1.0F),
                "third vertex UV should be stored in the second material uvec4");
        require(snapshot.faceRecords()[7] == top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 1.0F),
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
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 0.0F)
                },
                new int[]{
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 0.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 0.0F)
                },
                new int[]{
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(1.0F, 1.0F)
                },
                new int[]{
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 1.0F),
                        top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(0.0F, 1.0F)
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
        for (int partition = 0; partition < 2; partition++) {
            FloatBuffer streamedPositions = FloatBuffer.allocate(mesh.faceCount() * 4 * 3);
            IntBuffer streamedIndices = IntBuffer.allocate(mesh.faceCount() * 6);
            int sourceCursor = mesh.writeBlasGeometryFaces(
                    true,
                    partition == 1,
                    0,
                    mesh.faceCount(),
                    0,
                    streamedPositions,
                    streamedIndices
            );
            require(sourceCursor == mesh.faceCount(), "streaming BLAS partition must consume the mesh once");
            float[] actualPositions = Arrays.copyOf(streamedPositions.array(), streamedPositions.position());
            int[] actualIndices = Arrays.copyOf(streamedIndices.array(), streamedIndices.position());
            require(Arrays.equals(actualPositions, geometryPositions.get(partition)),
                    "streaming BLAS vertices drifted from immutable mesh partition semantics");
            require(Arrays.equals(actualIndices, geometryIndices.get(partition)),
                    "streaming BLAS indices drifted from immutable mesh partition semantics");
        }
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

    private static void resolvesStableDynamicMaterialNamespaceInEveryHitShader() {
        for (String shaderPath : List.of(
                "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit",
                "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rahit"
        )) {
            try {
                String source = Files.readString(Path.of(shaderPath));
                require(source.contains("const uint DYNAMIC_MATERIAL_INDEX_BIT = 0x00800000u;"),
                        shaderPath + " must recognize the CPU-side 24-bit namespace marker");
                require(source.contains("uint resolveMaterialIndex(uint customIndex)"),
                        shaderPath + " must resolve stable dynamic indices at material lookup time");
                require(source.contains("uint terrainMaterialCount = uint(max(frame.environmentTime.w, 0.0));"),
                        shaderPath + " must use the descriptor generation's terrain material count");
                boolean resolvesInline = source.contains(
                        "sectionRecords.sections[resolveMaterialIndex(gl_InstanceCustomIndexEXT)]"
                );
                boolean resolvesBeforeLookup = source.contains(
                        "uint materialIndex = resolveMaterialIndex(gl_InstanceCustomIndexEXT);"
                ) && source.contains("sectionRecords.sections[materialIndex]");
                require(resolvesInline || resolvesBeforeLookup,
                        shaderPath + " must resolve the dynamic marker before indexing section records");
                require(!source.contains("sectionRecords.sections[gl_InstanceCustomIndexEXT]"),
                        shaderPath + " must never index section records with the raw instance custom index");
            } catch (IOException ex) {
                throw new AssertionError("failed to read dynamic material namespace shader: " + shaderPath, ex);
            }
        }
    }

    private static int[] filledUvs(int count, float u, float v) {
        int[] uvs = new int[count];
        Arrays.fill(uvs, top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.packUv16(u, v));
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

    private static void preservesBoundedMultilayerMaterialComposition() {
        try {
            String raygen = Files.readString(
                    Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rgen")
            );
            String closestHit = Files.readString(
                    Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit")
            );
            String miss = Files.readString(
                    Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rmiss")
            );
            String anyHit = Files.readString(
                    Path.of("src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rahit")
            );
            require(raygen.contains("const uint MAX_TRANSPARENCY_LAYERS = 12u;")
                            && raygen.contains("for (uint layer = 0u; layer < MAX_TRANSPARENCY_LAYERS; layer++)"),
                    "raygen translucency traversal must be explicitly bounded");
            require(raygen.contains("RtPayload terrainSample = payload;")
                            && raygen.contains("RtPayload dynamicSample = payload;")
                            && raygen.contains("analyticColorAlpha = shadeDynamicScene("),
                    "raygen must depth-merge terrain TLAS, dynamic TLAS, and analytic feature samples");
            require(raygen.contains("BLEND_PREMULTIPLIED_ALPHA")
                            && raygen.contains("BLEND_ADDITIVE")
                            && raygen.contains("BLEND_LIGHTNING")
                            && raygen.contains("BLEND_INVERT")
                            && raygen.contains("BLEND_MULTIPLY"),
                    "raygen must retain every renderer-owned vanilla blend equation");
            require(raygen.contains("for (int layer = int(layerCount) - 1; layer >= 0; layer--)"),
                    "non-commutative vanilla blend equations must compose back-to-front");
            require(raygen.contains("const uint WORLD_VISIBILITY_MASK = 0x7fu;")
                            && raygen.contains("const uint OVERLAY_VISIBILITY_MASK = 0x80u;")
                            && raygen.contains("uint overlayCount = 0u;"),
                    "see-through text must use a dedicated TLAS visibility lane and final overlay composition");
            require(closestHit.contains("float tintAlpha = dynamicFace")
                            && closestHit.contains("float outlineAlpha = outlineEnabled")
                            && closestHit.contains("payload.blendMode = dynamicFace"),
                    "closest-hit must export exact dynamic alpha, outline, and blend metadata");
            require(raygen.contains("struct RtPayload")
                            && closestHit.contains("struct RtPayload")
                            && miss.contains("struct RtPayload")
                            && anyHit.contains("struct RtPayload"),
                    "all ray stages must agree on the structured payload ABI");
        } catch (IOException ex) {
            throw new AssertionError("failed to read multilayer material shader sources", ex);
        }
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
        String sectionCompileMixin =
                "src/main/java/top/ceroxe/mcvulkanrt/mixin/SectionRenderDispatcherCompileTaskMixin.java";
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
            require(
                    levelExtractorSource.contains("RtStableEntitySubmission.submitFrustumExcludedEntities("),
                    "LevelExtractor must supplement vanilla's moving raster-frustum entity list for RT"
            );
            String stableEntitySource = Files.readString(Path.of(
                    "src/main/java/top/ceroxe/mcvulkanrt/bridge/RtStableEntitySubmission.java"
            ));
            require(
                    stableEntitySource.contains("RenderObservationHooks.capturesDynamicWorldFacts()")
                            && stableEntitySource.contains("RenderObservationHooks.dynamicEntityTerrainReady(")
                            && !stableEntitySource.contains("if (!RenderObservationHooks.renderReplacementOwnsWorldTail())"),
                    "dynamic entity production must use RT scene lifetime and committed terrain coverage, not the later vanilla-tail cancellation decision"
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
            int fastTailDecision = levelRendererSource.indexOf(
                    "RenderObservationHooks.decideWorldPassBeforeVanillaFrameGraph",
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
            int fastTailOcclusion = levelRendererSource.indexOf(
                    "sectionOcclusionGraph().update(",
                    fastTailCompile
            );
            int fastTailSourcePump = levelRendererSource.indexOf(
                    "RenderObservationHooks.pumpRtBootstrap()",
                    fastTailOcclusion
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
                            && fastTailDecision > fastTail
                            && fastTailCompile > fastTailDecision
                            && fastTailSourcePump > fastTailCompile
                            && fastTailDrain > fastTailSourcePump
                            && fastTailPop > fastTailDrain
                            && countOccurrences(fastTailSource, "mcvulkanrt$compileSections(cameraRenderState)") == 1
                            && fastTailOcclusion > fastTailCompile
                            && fastTailSourcePump > fastTailOcclusion
                            && !fastTailSource.contains("playerReady.run()")
                            && fastTailCancel > fastTailPop
                            && !levelRendererSource.contains("mcvulkanrt$runRtOwnedFastTail")
                            && countOccurrences(levelRendererSource, "RenderObservationHooks.pumpRtBootstrap") == 2
                            && !fastTailSource.contains("uploadTerrainBuffersToGpu();")
                            && !levelRendererSource.contains("runVanillaPlayerCompiledSectionCallback"),
                    "RT fast-tail must preserve Minecraft's immutable-region compile and visibility producers, then skip frame graph, terrain upload, player callback, and second presentation ownership"
            );

            String sectionCompileSource = Files.readString(Path.of(sectionCompileMixin));
            int ownershipDecision = sectionCompileSource.indexOf(
                    "RenderObservationHooks.renderReplacementOwnsWorldTail()"
            );
            int metadataCompile = sectionCompileSource.indexOf("mcvulkanrt$compileRtOwnedMetadata(");
            int vanillaCompile = sectionCompileSource.indexOf("compiler.compile(");
            require(
                    ownershipDecision >= 0
                            && metadataCompile > ownershipDecision
                            && vanillaCompile > metadataCompile
                            && sectionCompileSource.contains("VisGraph visibility = new VisGraph()")
                            && sectionCompileSource.contains("visibility.setOpaque(cursor)")
                            && sectionCompileSource.contains("results.blockEntities.add(blockEntity)")
                            && sectionCompileSource.contains("results.visibilitySet = visibility.resolve()")
                            && countOccurrences(sectionCompileSource, "compiler.compile(") == 1,
                    "RT-owned section compile must preserve visibility and block-entity metadata while bypassing exactly one vanilla raster tessellation call"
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
                    source.contains("composedColor = applyCameraMediumFog(composedColor, firstHitT);"),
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

    private static void meetsThousandFpsVanillaLightmapParityStressGate() {
        final int frames = 4096;
        final long minimumFps = 500L;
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
                "VanillaLightmapParityStressGate below 500 FPS: fps="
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
        final long minimumFps = 500L;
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
                "VanillaQuadLightingParityStressGate below 500 FPS: fps="
                        + simulatedFps
                        + ", frames=" + frames
                        + ", probesPerDirection=" + probesPerDirection
                        + ", comparisons=" + comparisons
        );
    }

    private static void meetsThousandFpsRtClosestHitVanillaLightingParityStressGate() {
        final int frames = 2048;
        final int surfacesPerFrame = 256;
        final long minimumFps = 500L;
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
                "RtClosestHitVanillaLightingParityStressGate below 500 FPS: fps="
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
        int particleRotationBytes = particleColorBytes + 256 * 16;
        int particleUvBytes = particleRotationBytes + 256 * 16;
        int particleLifecycleBytes = particleUvBytes + 256 * 16;
        int beamStartBytes = particleLifecycleBytes + 256 * 16;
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
        int blockDecalInfoBytes = weatherColumnMetaBytes + 256 * 16;
        int blockDecalBoundsMinBytes = blockDecalInfoBytes + 16;
        int blockDecalBoundsMaxBytes = blockDecalBoundsMinBytes + 16;
        int blockDecalBytes = blockDecalBoundsMaxBytes + 16;
        int blockDecalOffsetBytes = blockDecalBytes + 128 * 16;
        int particleTileInfoBytes = blockDecalOffsetBytes + 128 * 16;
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
        requireNear(buffer.getFloat(particleRotationBytes), particle.rotationX(), "particle rotation x mismatch");
        requireNear(buffer.getFloat(particleRotationBytes + 4), particle.rotationY(), "particle rotation y mismatch");
        requireNear(buffer.getFloat(particleRotationBytes + 8), particle.rotationZ(), "particle rotation z mismatch");
        requireNear(buffer.getFloat(particleRotationBytes + 12), particle.rotationW(), "particle rotation w mismatch");
        requireNear(buffer.getFloat(particleUvBytes), particle.u0(), "particle atlas u0 mismatch");
        requireNear(buffer.getFloat(particleUvBytes + 4), particle.u1(), "particle atlas u1 mismatch");
        requireNear(buffer.getFloat(particleUvBytes + 8), particle.v0(), "particle atlas v0 mismatch");
        requireNear(buffer.getFloat(particleUvBytes + 12), particle.v1(), "particle atlas v1 mismatch");
        requireNear(buffer.getFloat(particleLifecycleBytes), particle.ageFraction(), "particle age mismatch");
        requireNear(buffer.getFloat(particleLifecycleBytes + 4), particle.lifecycleAlpha(), "particle alpha mismatch");
        requireNear(buffer.getFloat(particleLifecycleBytes + 8), particle.packedLight(), "particle packed light mismatch");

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
        require(buffer.getInt(beamColorBytes + 8) == beam.textureKey(), "beam texture mismatch");
        require(buffer.getInt(beamColorBytes + 12) == beam.packedLight(), "beam packed light mismatch");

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

    private static void packsBlockDecalsWithStableLayout() {
        DynamicRenderScene base = representativeDynamicScene(92L);
        DynamicRenderScene scene = new DynamicRenderScene(
                base.revision(),
                base.primitives(),
                base.particles(),
                base.beams(),
                base.celestialBodies(),
                base.lights(),
                base.weatherColumns(),
                base.environmentState(),
                base.lightmapState(),
                base.modelInstances(),
                List.of(new DynamicRenderScene.BlockDecal(
                        -17, 65, 42, 0.125F, 0.0F, -0.25F, 37, 6
                ))
        );
        byte[] packed = RtRayTracingPipeline.packDynamicScene(scene);
        ByteBuffer buffer = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        int headerBytes = (12 + VanillaLightmapLut.PACKED_UVEC4_RECORDS) * 16;
        int environmentBytes = headerBytes
                + 8 * 2 * 16
                + 64 * 2 * 16
                + 256 * 5 * 16
                + 32 * 3 * 16
                + 64 * 2 * 16;
        int weatherMetaBytes = environmentBytes + 5 * 16 + 256 * 2 * 16;
        int blockDecalInfoBytes = weatherMetaBytes + 256 * 16;
        int blockDecalBoundsMinBytes = blockDecalInfoBytes + 16;
        int blockDecalBoundsMaxBytes = blockDecalBoundsMinBytes + 16;
        int blockDecalBytes = blockDecalBoundsMaxBytes + 16;
        int blockDecalOffsetBytes = blockDecalBytes + 128 * 16;
        require(buffer.getInt(blockDecalInfoBytes) == 1,
                "dynamic scene ABI must publish the active block decal count");
        require(buffer.getInt(blockDecalInfoBytes + 4) == 127,
                "dynamic scene ABI must publish the power-of-two hash mask");
        require(buffer.getInt(blockDecalBoundsMinBytes) == -18
                        && buffer.getInt(blockDecalBoundsMinBytes + 4) == 64
                        && buffer.getInt(blockDecalBoundsMinBytes + 8) == 41,
                "block decal ABI must publish conservative minimum lookup bounds");
        require(buffer.getInt(blockDecalBoundsMaxBytes) == -16
                        && buffer.getInt(blockDecalBoundsMaxBytes + 4) == 66
                        && buffer.getInt(blockDecalBoundsMaxBytes + 8) == 43,
                "block decal ABI must publish conservative maximum lookup bounds");
        int decalSlot = -1;
        for (int slot = 0; slot < 128; slot++) {
            int slotBytes = blockDecalBytes + slot * 16;
            if (buffer.getInt(slotBytes) == -17
                    && buffer.getInt(slotBytes + 4) == 65
                    && buffer.getInt(slotBytes + 8) == 42) {
                decalSlot = slot;
                break;
            }
        }
        require(decalSlot >= 0, "block decal ABI must publish the hashed terrain coordinate");
        int decalBytes = blockDecalBytes + decalSlot * 16;
        int decalOffsetBytes = blockDecalOffsetBytes + decalSlot * 16;
        require(buffer.getInt(decalBytes) == -17
                        && buffer.getInt(decalBytes + 4) == 65
                        && buffer.getInt(decalBytes + 8) == 42
                        && buffer.getInt(decalBytes + 12) == 37,
                "block decal ABI must preserve signed world coordinates and texture identity");
        requireNear(buffer.getFloat(decalOffsetBytes), 0.125F,
                "block decal ABI offset x mismatch");
        requireNear(buffer.getFloat(decalOffsetBytes + 8), -0.25F,
                "block decal ABI offset z mismatch");
        requireNear(buffer.getFloat(decalOffsetBytes + 12), 6.0F,
                "block decal ABI progress mismatch");

        try {
            String shader = Files.readString(Path.of(
                    "src/main/resources/assets/mcvulkanrt/shaders/bootstrap.rchit"
            ));
            require(shader.contains("if (!dynamicFace && dynamicScene.blockDecalInfo.x != 0u)"),
                    "terrain decals must be evaluated only on terrain closest-hit surfaces");
            require(shader.contains("2.0 * baseColor * texel.rgb"),
                    "crumbling decals must retain vanilla's DST_COLOR/SRC_COLOR multiply equation");
            require(shader.contains("worldPosition - vec3(decal.xyz) - modelOffset"),
                    "terrain decal UVs must remove the vanilla block-model offset before sheeted projection");
            require(shader.contains("blockDecals[128]") && shader.contains("blockDecalOffsets[128]"),
                    "block decals must use bounded scene records rather than duplicate coplanar geometry");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed to inspect terrain decal shader", ex);
        }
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
        List<RtRayTracingPipeline.UploadRange> bounded =
                RtRayTracingPipeline.dynamicSceneDirtyUploadRangesWithinCandidates(
                        committed,
                        current,
                        true,
                        List.of(new RtRayTracingPipeline.UploadRange(48, 16))
                );
        require(bounded.equals(List.of(new RtRayTracingPipeline.UploadRange(48, 16))),
                "bounded frame ABI diff must ignore inactive records outside packer-owned ranges");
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

        int[] dynamicFaceRecords = mesh.faceRecords();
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
        RendererFrameState timedFrameState = frameState(
                123L,
                320,
                180,
                CameraFluidMedium.air(),
                RendererFrameEnvironment.from(environment)
        );
        byte[] timedUniforms = RtRayTracingPipeline.packFrameUniforms(
                timedFrameState, 320, 180, 0
        );
        ByteBuffer timedBuffer = ByteBuffer.wrap(timedUniforms).order(ByteOrder.LITTLE_ENDIAN);
        requireNear(timedBuffer.getFloat(96), 1234.0F, "frame uniform must carry environment game time");
        requireNear(timedBuffer.getFloat(100), environment.partialTicks(),
                "frame uniform must carry partial ticks");
        requireNear(timedBuffer.getFloat(104), environment.fogAlpha(),
                "frame uniform must carry fog alpha");
        requireNear(timedBuffer.getFloat(108), 0.0F,
                "legacy frame packing must default the terrain material count to zero");

        int terrainMaterialCount = 4_552;
        byte[] terrainUniforms = RtRayTracingPipeline.packFrameUniforms(
                timedFrameState, 320, 180, 0, terrainMaterialCount
        );
        ByteBuffer terrainBuffer = ByteBuffer.wrap(terrainUniforms).order(ByteOrder.LITTLE_ENDIAN);
        requireNear(terrainBuffer.getFloat(108), terrainMaterialCount,
                "environmentTime.w must carry the bound terrain-only material count");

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

    private static void keepsCommittedFrontRenderingDuringSuccessorConvergence() {
        require(RtCommittedFrontPolicy.classify(true, true, true)
                        == RtCommittedFrontPolicy.Decision.ELIGIBLE,
                "successor BLAS, TLAS, material, and descriptor work must not freeze a valid committed front");
        require(RtCommittedFrontPolicy.classify(true, true, true)
                        == RtCommittedFrontPolicy.Decision.ELIGIBLE,
                "dynamic camera and entity state must retain bounded publication during terrain convergence");
        require(RtCommittedFrontPolicy.classify(false, true, true)
                        == RtCommittedFrontPolicy.Decision.TERRAIN_INVALIDATED,
                "terrain-invalidating updates must not be hidden behind stale committed geometry");
        require(RtCommittedFrontPolicy.classify(true, false, true)
                        == RtCommittedFrontPolicy.Decision.NO_COMMITTED_WORLD,
                "continuity requires an already committed world TLAS");
        require(RtCommittedFrontPolicy.classify(true, true, true)
                        == RtCommittedFrontPolicy.Decision.ELIGIBLE,
                "interactive successor work must not revoke the immutable front without explicit removal");
        require(RtCommittedFrontPolicy.classify(true, true, false)
                        == RtCommittedFrontPolicy.Decision.CONVERGED,
                "the convergence-only path must yield to normal frame production once current");
    }

    private static void readsPreBuildGpuBacklogForStreaming() {
        SectionKey key = new SectionKey(0, 4, 0);
        RendererFrameUpdate streaming = frameUpdateForBatch(
                sourceTaggedBatch(SceneUpdateBatch.sourceFlagsForChunkStreaming(), key),
                frameState(940L),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
        require(VulkanRtDeviceContext.preBuildDispatchRequiresReadiness(streaming),
                "ordinary chunk streaming must inspect GPU backlog before ordering ray dispatch ahead of BLAS work");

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

    private static void invalidatesSectionContentRevisionSnapshotOnContentOwnershipChange() {
        Object view = new Object();
        Object successorView = new Object();
        require(RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, view, 3L, 3L, 5L, 5L),
                "unchanged active-view and resource generations must reuse the revision map");
        require(!RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, successorView, 3L, 3L, 5L, 5L),
                "a successor active-view identity must rebuild the revision map");
        require(!RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, view, 3L, 4L, 5L, 5L),
                "scene topology changes must rebuild the revision map");
        require(!RtSectionBlasCache.sectionContentRevisionSnapshotCurrent(
                        view, view, 3L, 3L, 5L, 6L),
                "BLAS geometry changes must rebuild the revision map");

        SectionKey first = new SectionKey(-1, 4, 0);
        SectionKey second = new SectionKey(0, 4, 0);
        LinkedHashMap<SectionKey, Long> mutable = new LinkedHashMap<>();
        mutable.put(second, 11L);
        mutable.put(first, 9L);
        SectionRevisionSnapshot immutable = SectionRevisionSnapshot.copyOf(mutable);
        require(SectionRevisionSnapshot.copyOf(immutable) == immutable,
                "every downstream owner must retain the same immutable revision publication");
        require(immutable.keySet() == immutable.membership()
                        && SectionRevisionSnapshot.select(immutable.membership(), immutable) == immutable,
                "canonical membership and revisions must remain one identity-coupled publication");
        require(SectionRevisionSnapshot.select(immutable.sectionKeys(), immutable) == immutable,
                "BLAS and foreground publications with identical canonical coverage must share one revision array");
        require(SectionRevisionSnapshot.select(Set.copyOf(immutable.sectionKeys()), immutable, Long.MIN_VALUE)
                        == immutable,
                "set-based foreground coverage must retain the matching BLAS revision publication");
        require(List.copyOf(immutable.keySet()).equals(List.of(first, second)),
                "revision publication order must match canonical section coverage");
        require(immutable.get(first) == 9L && immutable.get(second) == 11L,
                "primitive revision storage must preserve every source revision");
        require(SectionRevisionSnapshot.select(immutable.membership(), mutable, immutable) == immutable,
                "stable coverage and revisions must reuse the complete revision publication");
        mutable.put(first, 10L);
        SectionRevisionSnapshot sparseUpdate = SectionRevisionSnapshot.select(
                immutable.membership(),
                mutable,
                immutable
        );
        require(sparseUpdate != immutable
                        && sparseUpdate.membership() == immutable.membership()
                        && sparseUpdate.get(first) == 10L
                        && sparseUpdate.get(second) == 11L,
                "a sparse content change must retain membership identity and update only its revision value");
        require(SectionRevisionSnapshot.select(
                        immutable.membership(), mutable, sparseUpdate) == sparseUpdate,
                "a settled sparse revision generation must become the zero-allocation publication identity");
        RtCore.SharedFrameState sharedFrame = RtCore.SharedFrameState.trustedFrozen(
                17L,
                immutable.membership(),
                RendererViewState.minecraft(3L, immutable.membership()),
                immutable
        );
        require(sharedFrame.sectionKeys() == immutable.membership()
                        && sharedFrame.sectionContentRevisions() == immutable,
                "pending and shared frames must retain one membership-plus-revision publication identity");
        SectionRevisionSnapshot changedRevision = SectionRevisionSnapshot.copyOf(Map.of(first, 10L, second, 11L));
        require(SectionRevisionSnapshot.select(changedRevision.sectionKeys(), changedRevision) == changedRevision,
                "a changed source revision must publish its newer immutable generation");
        SectionRevisionSnapshot reducedCoverage = SectionRevisionSnapshot.select(
                List.of(first), changedRevision
        );
        require(reducedCoverage != changedRevision && reducedCoverage.equals(Map.of(first, 10L)),
                "coverage contraction must publish a distinct revision generation without retaining removed sections");
        require(expectFailure(() -> immutable.put(first, 12L)) instanceof UnsupportedOperationException,
                "section revision publication must reject mutation");
    }

    private static void requiresMonotonicAuthoritativeWorldViewPromotion() {
        SectionKey section = new SectionKey(4, 5, 6);
        RendererViewState current = new RendererViewState(
                23L,
                true,
                true,
                4,
                5,
                6,
                List.of(section)
        );
        RendererViewState successor = new RendererViewState(
                24L,
                true,
                true,
                4,
                5,
                6,
                List.of(section)
        );
        require(RtScenePublication.worldViewPromotionAllowed(current, successor),
                "a completed authoritative successor must advance publication metadata");
        require(!RtScenePublication.worldViewPromotionAllowed(current, current),
                "the stable front must not manufacture a publication every frame");
        require(!RtScenePublication.worldViewPromotionAllowed(successor, current),
                "an older view generation must never replace the current publication");
        require(!RtScenePublication.worldViewPromotionAllowed(
                        current,
                        RendererViewState.allResident()
                ),
                "a non-authoritative diagnostic view must never promote world metadata");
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
        RendererViewState firstView = RendererViewState.minecraft(1L, normalized);
        RendererViewState successor = RendererViewState.minecraft(2L, firstView.visibleSectionKeys());
        require(successor.visibleSectionMembership() == firstView.visibleSectionMembership(),
                "an already-published canonical key view must retain its packed membership identity");
    }

    private static void publishesActiveMembershipAsSingleKeyDeltas() {
        SectionKey high = new SectionKey(4, 2, 9);
        SectionKey low = new SectionKey(-3, 7, 1);
        PackedSectionMembership empty = PackedSectionMembership.empty();
        PackedSectionMembership first = empty.withAdded(high);
        PackedSectionMembership second = first.withAdded(low);

        require(first.size() == 1 && first.contains(high),
                "single-key membership add must publish the installed active BLAS");
        require(second.size() == 2 && second.contains(high) && second.contains(low),
                "successive active BLAS additions must preserve the prior immutable generation");
        require(second.orderedKeys().get(0).equals(low),
                "single-key membership successors must retain canonical section order");
        require(second.withAdded(high) == second,
                "duplicate active BLAS installation must not allocate another publication");

        PackedSectionMembership contracted = second.without(high);
        require(contracted.size() == 1 && contracted.contains(low) && !contracted.contains(high),
                "single-key membership removal must retire only the selected active BLAS");
        require(contracted.without(high) == contracted,
                "removing an absent active BLAS must preserve publication identity");
        require(contracted.without(low) == empty,
                "retiring the final active BLAS must converge to the shared empty publication");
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

    private static void retainsPresentedFrontInPhysicalAdmissionUntilAcknowledged() {
        SectionKey committedOnly = new SectionKey(0, 4, 0);
        SectionKey sharedMember = new SectionKey(1, 4, 0);
        SectionKey successorOnly = new SectionKey(2, 4, 0);
        RendererViewState logicalSuccessor = new RendererViewState(
                152L,
                true,
                true,
                2,
                4,
                0,
                List.of(sharedMember, successorOnly)
        );

        RendererViewState beforePresentationAck = RtSectionBlasCache.physicalAdmissionView(
                logicalSuccessor,
                Set.of(committedOnly, sharedMember)
        );
        require(logicalSuccessor.visibleSectionKeys().equals(List.of(sharedMember, successorOnly)),
                "physical retention must not mutate the logical successor generation");
        require(beforePresentationAck == logicalSuccessor,
                "native admission must use the successor's fixed slot window without unioning the GPU-owned front");
        require(beforePresentationAck.revision() == logicalSuccessor.revision()
                        && beforePresentationAck.cameraSectionX() == logicalSuccessor.cameraSectionX(),
                "physical admission must preserve the successor's generation and camera priority");

        RendererViewState afterPresentationAck = RtSectionBlasCache.physicalAdmissionView(
                logicalSuccessor,
                Set.of(sharedMember, successorOnly)
        );
        require(afterPresentationAck == logicalSuccessor,
                "once presentation owns the successor, old committed-only sections must retire immediately");
    }

    private static void defersEmptySuccessorRetirementUntilPresentationReleasesCommittedFront() {
        require(
                RtSectionBlasCache.deferEmptySectionRemoval(true, true),
                "a zero-triangle successor must retain the active committed BLAS until presentation advances"
        );
        require(
                !RtSectionBlasCache.deferEmptySectionRemoval(false, true),
                "an empty section with no active BLAS has no committed native resource to retain"
        );
        require(
                !RtSectionBlasCache.deferEmptySectionRemoval(true, false),
                "an active BLAS must retire once it is absent from the presentation-owned generation"
        );
        require(
                !RtSectionBlasCache.deferEmptySectionRemoval(
                        true,
                        true,
                        SceneUpdateBatch.sourceFlagsForBlockMutation()
                ),
                "digging the last block must remove its active BLAS instead of waiting on its own committed front"
        );
    }

    private static void excludesPresentationOwnedSectionsFromBlasCacheEviction() {
        SectionKey retained = new SectionKey(0, 4, 0);
        SectionKey currentBuild = new SectionKey(1, 4, 0);
        SectionKey background = new SectionKey(2, 4, 0);
        require(
                RtSectionBlasCache.firstEvictableSection(
                        List.of(retained, currentBuild, background),
                        currentBuild,
                        Set.of(retained),
                        Set.of(retained, currentBuild)
                ).equals(background),
                "BLAS pressure must skip both the active build and presentation-owned generation"
        );
        require(
                RtSectionBlasCache.firstEvictableSection(
                        List.of(retained, currentBuild),
                        currentBuild,
                        Set.of(retained),
                        Set.of(currentBuild)
                ).equals(retained),
                "a front member absent from the successor must release its active slot even while a newer build owns source work"
        );
    }

    private static void replacesFullActiveWindowDespitePendingSourceOwnership() {
        int capacity = 4096;
        int replacementCount = 64;
        LinkedHashSet<SectionKey> active = new LinkedHashSet<>(capacity);
        LinkedHashSet<SectionKey> successor = new LinkedHashSet<>(capacity);
        LinkedHashSet<SectionKey> presentedFront = new LinkedHashSet<>(capacity);
        for (int index = 0; index < capacity; index++) {
            SectionKey key = new SectionKey(index, 4, 0);
            active.add(key);
            presentedFront.add(key);
            if (index >= replacementCount) {
                successor.add(key);
            }
        }
        for (int index = 0; index < replacementCount; index++) {
            successor.add(new SectionKey(capacity + index, 4, 0));
        }

        for (int replacement = 0; replacement < replacementCount; replacement++) {
            SectionKey protectedBuild = new SectionKey(capacity + replacement, 4, 0);
            SectionKey evicted = RtSectionBlasCache.firstEvictableSection(
                    active,
                    protectedBuild,
                    presentedFront,
                    successor
            );
            require(evicted != null && !successor.contains(evicted),
                    "a full active window must evict only an old-front slot outside the successor");
            active.remove(evicted);
            active.add(protectedBuild);
        }
        require(active.equals(successor),
                "a 4096-slot active window must converge after replacing 64 old-front slots");
        require(RtSectionBlasCache.activeSlotsToReleaseForSuccessor(4096, 4096, 64) == 64,
                "a full active window must reserve every missing successor slot before BLAS completion");
        require(RtSectionBlasCache.activeSlotsToReleaseForSuccessor(4096, 4060, 64) == 28,
                "existing free slots must reduce proactive retirement exactly");
        require(RtSectionBlasCache.activeSlotsToReleaseForSuccessor(4096, 4000, 64) == 0,
                "a window with enough vacancies must retain all reusable active BLAS entries");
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
                VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, true, false, true, streamingBacklog),
                "a ready interactive terrain target must not wait for unrelated renderer backlog"
        );
        require(
                VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, true, false, true, emptyBacklog),
                "interactive terrain edits should request a current world TLAS once renderer backlog is clear"
        );
        require(
                VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, false, false, false, emptyBacklog),
                "an isolated section removal must urgently contract the bound terrain TLAS"
        );
        require(
                !VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(
                        true,
                        false,
                        false,
                        false,
                        streamingBacklog
                ),
                "section removal must wait for renderer ownership to settle before contracting the terrain TLAS"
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
                VulkanRtDeviceContext.shouldForceWorldTlasForTerrainMutation(true, true, true, true, streamingBacklog),
                "a nearby block mutation must retain its urgent lane when Minecraft coalesces chunk streaming"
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
        require(
                VulkanRtDeviceContext.isInteractiveBlockMutationBatch(
                        sourceTaggedBatch(
                                SceneUpdateBatch.sourceFlagsForBlockMutation()
                                        | SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                                new SectionKey(0, 0, 0)
                        ),
                        cameraNearOrigin,
                        2L,
                        12L
                ),
                "per-section block mutation identity must survive a mixed streaming batch"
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
                VulkanRtDeviceContext.shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdate(
                        streamingMutation,
                        2L,
                        12L
                ),
                "a mixed batch must preserve the committed front until its nearby mutation target is rebuilt"
        );
    }

    private static void keepsBoundDynamicGenerationDispatchingDuringNextGenerationBuild() {
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(false, false, true, false, false),
                "first dynamic generation must not dispatch before any world TLAS is bound"
        );
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, false, true, false, false),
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
                VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, true, true, true),
                "a fully bound dynamic generation must remain dispatchable"
        );
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, true, false, false),
                "a pending replacement generation must not bypass current-generation freshness"
        );
        require(
                VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, false, false, false, false),
                "a never-bound empty dynamic lane must not freeze a valid terrain-only world TLAS"
        );
        require(
                !VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, false, false, false),
                "a clear generation must not combine an empty scene payload with the previously bound dynamic TLAS"
        );
        require(
                VulkanRtDeviceContext.boundDynamicGenerationCanDispatch(true, true, false, true, true),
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
                !VulkanRtDeviceContext.descriptorGenerationCanDispatch(true, true, true, false),
                "an in-place dynamic material upload must block the descriptor that owns its target buffers"
        );
        require(
                !VulkanRtDeviceContext.descriptorGenerationCanDispatch(false, true, true),
                "copy-on-write resources must not bypass the first-world descriptor bind"
        );
        require(
                !RtDescriptorTransactionPolicy.allowInPlaceMaterialUpload(true, true),
                "a committed scene successor must preserve immutable copy-on-write material buffers"
        );
        require(
                RtDescriptorTransactionPolicy.allowInPlaceMaterialUpload(false, true),
                "bootstrap may use in-place upload when no descriptor-visible front exists"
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

    private static void prioritizesTerrainBuildsBeforeStreamingFrames() {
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
                !VulkanRtDeviceContext.shouldDispatchBeforeBuildBudget(safeStreamingRemoval, safeStreamingReadiness),
                "pending terrain BLAS work must enter the ordered GPU queue before another full-resolution ray dispatch"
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
        RtSceneReadiness tlasStillConvergingReadiness = new RtSceneReadiness(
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
                30L,
                31L,
                false
        );
        require(
                !VulkanRtDeviceContext.shouldDispatchBeforeBuildBudget(
                        safeStreamingRemoval,
                        tlasStillConvergingReadiness
                ),
                "world TLAS convergence must retain queue priority after the last section BLAS completes"
        );
        RtSceneReadiness convergedStreamingReadiness = new RtSceneReadiness(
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
                31L,
                31L,
                false
        );
        RendererFrameUpdate convergedStreamingRemoval = frameUpdateForBatch(
                streamingRemovalBatch(new SectionKey(8, 4, 8)),
                frameState(900L),
                new RendererUpdateLoop.BacklogSnapshot(0, 1, 0, 0, 4, 4, 32, 16, 384, 96, 96, 0L)
        );
        require(
                VulkanRtDeviceContext.shouldDispatchBeforeBuildBudget(
                        convergedStreamingRemoval,
                        convergedStreamingReadiness
                ),
                "a fully converged bound world must resume normal foreground dispatch"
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
        SectionKey newlyResident = new SectionKey(2, 4, 0);
        SectionKey stillBuilding = new SectionKey(3, 4, 0);
        require(
                !VulkanRtDeviceContext.shouldProtectBoundWorldSceneCoverage(
                        true,
                        42L,
                        41L,
                        committedForeground,
                        Set.of(camera, neighbor, newlyResident),
                        List.of(camera, neighbor, newlyResident, stillBuilding),
                        false
                ),
                "a monotonic coverage expansion must publish even while later foreground BLAS work remains"
        );
        require(
                !VulkanRtDeviceContext.coverageContractionAuthorized(0L, 0L),
                "an unproven set contraction must not acquire deletion authority"
        );
        require(
                VulkanRtDeviceContext.coverageContractionAuthorized(2L, 1L),
                "a newer explicit removal generation must authorize its asynchronous TLAS contraction"
        );
        require(
                !VulkanRtDeviceContext.coverageContractionAuthorized(2L, 2L),
                "a bound removal generation must not authorize later unrelated contractions"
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
                VulkanRtDeviceContext.dynamicTlasCanReuseBoundMaterialSnapshot(bound, bound),
                "equivalent dynamic material must publish a completed TLAS without a no-op material upload"
        );
        require(
                !VulkanRtDeviceContext.dynamicTlasCanReuseBoundMaterialSnapshot(bound, differentTlasLayout),
                "matching material records with another custom-index layout must remain an atomic update"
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

    private static void rejectsDynamicBindFromStaleScenePublication() {
        require(
                !VulkanRtDeviceContext.capturedDescriptorGenerationIsStale(7L, 7L),
                "a metadata-only publication successor must retain an in-flight dynamic transaction"
        );
        require(
                VulkanRtDeviceContext.capturedDescriptorGenerationIsStale(7L, 8L),
                "a descriptor successor must invalidate an in-flight dynamic TLAS/material transaction"
        );
        expectFailure(() -> VulkanRtDeviceContext.capturedDescriptorGenerationIsStale(0L, 7L));
        expectFailure(() -> VulkanRtDeviceContext.capturedDescriptorGenerationIsStale(7L, 0L));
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

    private static void handlesCompletedStreamingWorldTlasByFreshnessAndUrgency() {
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
        require(
                RtWorldTlasCache.shouldDiscardStaleWorldTlasCompletion(true, false, true),
                "a stale streaming completion must not publish another obsolete material/descriptor generation"
        );
        require(
                !RtWorldTlasCache.shouldDiscardStaleWorldTlasCompletion(true, true, true),
                "an urgent interactive completion must remain bindable despite unrelated later streaming revisions"
        );
        require(
                !RtWorldTlasCache.shouldDiscardStaleWorldTlasCompletion(true, false, false),
                "the first usable world TLAS must preserve bootstrap liveness even when its input is already stale"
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
        // Preserve the target path's float evaluation order. Summing integer
        // channels before one division is algebraically equivalent but can land
        // one ULP higher, which becomes a different byte after Vanilla truncation.
        return (first.shadeByte() / 255.0F
                + second.shadeByte() / 255.0F
                + third.shadeByte() / 255.0F
                + center.shadeByte() / 255.0F) * 0.25F;
    }

    private static int referencePackVertex(int smoothLight, float shade) {
        int smoothBlock = Math.max(0, Math.min(240, smoothLight & 0xFF));
        int smoothSky = Math.max(0, Math.min(240, (smoothLight >>> 16) & 0xFF));
        // Target-Jar ARGB.scaleRGB(float) narrows the scaled channel with an int cast.
        // The independent stress oracle must preserve that truncation instead of
        // manufacturing a one-byte mismatch through Math.round.
        int shadeByte = Math.max(0, Math.min(255, (int) (originalClamp01(shade) * 255.0F)));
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
                        0x00E0_00E0,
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
        return frameState(
                sequence,
                targetWidth,
                targetHeight,
                cameraFluidMedium,
                RendererFrameEnvironment.unknown()
        );
    }

    private static RendererFrameState frameState(
            long sequence,
            int targetWidth,
            int targetHeight,
            CameraFluidMedium cameraFluidMedium,
            RendererFrameEnvironment frameEnvironment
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
                frameEnvironment,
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
