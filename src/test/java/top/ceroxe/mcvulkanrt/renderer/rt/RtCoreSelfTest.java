package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.FastInverseSqrt;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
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
        rejectsInvalidDynamicRenderSceneInputs();
        disablesUnsupportedCapability();
        disablesWhenNativeBackendFails();
        closesRetainedNativeBackendResources();
        disablesWhenNativeBackendUpdateFailsAndClosesResources();
        pumpsReadyBackendOnEmptyFrames();
        throttlesBackendSummaryOnEmptyFramePumps();
        forwardsFrameStateToReadyBackendOnEmptyFrames();
        forwardsLatestFrameSnapshotFromReadyBackend();
        forwardsLatestSharedFrameSequenceFromReadyBackend();
        forwardsRuntimeActivityFromReadyBackend();
        forwardsSceneReadinessFromReadyBackend();
        prefersNvidiaDiscreteRtDevice();
        rejectsIntegratedRtDeviceForProduction();
        queuesSectionBlasBuildsWithBackpressure();
        evictsOldPendingSectionBlasBuildsWhenQueueBudgetIsExceeded();
        adaptsSectionBlasBuildBudgetToFrameCost();
        keepsAsyncSectionBlasLatencyOutOfSubmissionBudget();
        keepsDefaultStreamingBudgetsAlignedWithRtWorldLoading();
        packsSectionMaterialRecordsForClosestHitLookup();
        keepsSplitAlphaCutoutMaterialRecordsAlignedWithGeometrySegments();
        keepsShaderFaceLookupLocalToSplitGeometrySegments();
        keepsEmissiveFluidsOutOfWaterTintFallback();
        keepsTranslucentLiquidClosestHitDataDriven();
        keepsMaskedEmittersOutOfFullWhiteEmissivePath();
        bakesVanillaLightmapLutFromOriginalShaderFormula();
        keepsClosestHitShaderOnVanillaLightmapOnly();
        appliesCameraFluidMediumInRaygen();
        tracksMaterialSnapshotSignatureWithoutRetainingUploadedPayload();
        exposesStreamingSectionMaterialsWithoutPackedRecordRoundTrip();
        separatesMaterialUploadSignatureFromTlasInstanceLayout();
        keepsStableMaterialSlotsIncrementalAcrossSparseUpdates();
        growsMaterialSlotsWithSlackForMcDynamicFaceChurn();
        meetsThousandFpsMcDynamicMaterialSlotChurnStressGate();
        meetsThousandFpsMaterialStreamingStressGate();
        meetsThousandFpsVanillaLightmapParityStressGate();
        meetsThousandFpsVanillaQuadLightingParityStressGate();
        meetsThousandFpsRtClosestHitVanillaLightingParityStressGate();
        rejectsMismatchedTlasMaterialSnapshots();
        packsDynamicSceneWithStableLayout();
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
        gatesPresentationReadbackWithoutDisablingDiagnostics();
        keepsSharedFrameAvailableDuringBackBufferDispatch();
        requiresExternalMemoryAndSemaphoreForSharedPresentation();
        tracksSharedFrameSyncHandleType();
        disablesPerFrameExternalSemaphoresByDefault();
        resolvesFrameOutputExtentForPresentation();
        summarizesRtFrameForegroundCoverage();
        defersSparseInitialWorldTlas();
        defersBackloggedStreamingWorldTlasWhenStreamingBuildsAreDisabled();
        coalescesBackloggedStreamingWorldTlasByDefault();
        predictsWorldTlasPresentationBlockBeforeSubmission();
        separatesStreamingTerrainFromInteractiveWorldTlasUrgency();
        doesNotResubmitUrgentWorldSceneWhileMaterialUploadIsPending();
        defersStreamingWorldSceneMaterialUpload();
        bindsCompletedStreamingWorldTlasSnapshotsForDispatch();
        defersWorldTlasDescriptorMutationWhileFrameIsPending();
        preservesLiveWorldTlasAcrossTransientEmptyInput();
        protectsOnlyLiveWorldTlasSectionRevisions();
        selectsExternalMemoryTypeFromCompatibleDeviceLocalHeap();
        computesShaderBindingTableLayoutWithBaseAlignment();
        closesResourcesInReverseOrder();
        closesAllResourcesWhenSomeCloseFails();
        rejectsRetainAfterClose();
        System.out.println("RtCoreSelfTest passed");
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

    private static void keepsDefaultStreamingBudgetsAlignedWithRtWorldLoading() {
        top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget budget =
                top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget.DEFAULT;
        require(budget.maxCpuBuildsInFlight() >= 96,
                "default CPU section build budget should keep RTX-class RT upload queues fed");
        require(budget.maxCompletedBuildsWaiting() >= 64,
                "default completed-build queue should absorb worker bursts without stalling submissions");
        require(budget.maxCpuBuildsInFlight() >= 192,
                "default CPU section build budget should absorb normal chunk-stream bursts on RTX-class hardware");
        require(budget.maxCompletedBuildsWaiting() >= 128,
                "default completed-build queue should avoid throttling healthy worker bursts too early");
        require(budget.maxRtPendingMeshSections() >= 8192,
                "default RT pending mesh section budget should tolerate sustained world-load bursts");
        require(budget.maxRtPendingMeshBytes() >= 384L * 1024L * 1024L,
                "default RT pending mesh byte budget should avoid dropping normal view-distance bursts");
        require(budget.maxRtCachedMeshSections() >= 8192,
                "default RT BLAS section cache should cover normal terrain streaming without churn");
        require(budget.maxRtCachedBlasBytes() >= 1024L * 1024L * 1024L,
                "default RT BLAS byte cache should spend RTX-class GPU memory instead of rebuilding loaded sections");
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
        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material));

        require(parts.size() == 2, "mixed alpha mesh should become opaque and any-hit geometry segments");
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
                    source.contains("baseColor = mix(liquidTint, baseColor, detailWeight);"),
                    "closest-hit shader must combine fluid tint and texture detail through data-driven alpha"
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
        long start = System.nanoTime();
        for (int frame = 0; frame < frames; frame++) {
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
                expectedDirtyFaces += markTouchedMaterialSlot(frame, slot, faces, touchedFrames, touchedFaces);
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
                expectedDirtyFaces += markTouchedMaterialSlot(frame, slot, faces, touchedFrames, touchedFaces);
            }

            RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                    materialSlots.sectionMaterials(),
                    materialSlots.firstFacesArray(),
                    materialSlots.faceCapacity(),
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
            totalDirtySectionRecords += diff.dirtySectionRecords();
            totalDirtyFaces += diff.dirtyFaceRecords();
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
            long start = System.nanoTime();
            for (int frame = 0; frame < frames; frame++) {
                for (int mutation = 0; mutation < mutationsPerFrame; mutation++) {
                    int slot = Math.floorMod(frame * 97 + mutation * 131, sectionSlots);
                    materials.set(slot, stressSectionMaterial(
                            100_000 + frame * mutationsPerFrame + mutation,
                            facesPerSection,
                            textureIds
                    ));
                }
                for (int mutation = 0; mutation < textureMutationsPerFrame; mutation++) {
                    int texture = Math.floorMod(frame * 37 + mutation * 17, dynamicTextureCount);
                    textureScope.replaceTexturePixels(
                            textureIds[texture],
                            stressTexturePixels(texture, frame + 1, dynamicTextureSize)
                    );
                }
                RtSceneMaterialTable.Snapshot next = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                        materials,
                        firstFaces,
                        faceCapacity,
                        frame + 2L,
                        frame + 2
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
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                empty,
                0,
                0L,
                0L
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
        require(localLightColorBytes + 64 * 16 == packed.length,
                "dynamic scene packed byte size drifted without updating test offsets");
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
                                0x00000021,
                                11,
                                0x00F000F0,
                                true,
                                "model-entity"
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
                                0.75F,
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
        require(mesh.primitiveCount() == 1, "only MODEL primitives should enter dynamic BLAS");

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
        requireNear(buffer.getFloat(primitivePositionBytes + 12), 0.75F, "analytic primitive radius mismatch");
        require(buffer.getInt(primitiveColorBytes) == 0xFF3366CC, "analytic primitive color mismatch");
        require(
                buffer.getInt(primitiveColorBytes + 4) == DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR.ordinal(),
                "analytic primitive geometry kind mismatch"
        );
        require(
                buffer.getInt(primitiveColorBytes + 8) == DynamicRenderScene.PrimitiveKind.DROPPED_ITEM.ordinal(),
                "analytic primitive kind mismatch"
        );
    }

    private static void packsFrameUniformsWithStableLayout() {
        byte[] uniforms = RtRayTracingPipeline.packFrameUniforms(
                frameState(123L),
                320,
                180,
                0
        );
        require(uniforms.length == 96, "frame uniform byte size must match shader std430 layout");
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
                    "GPU shared presentation should reuse completed shared frames instead of forcing every-frame cross-API semaphore churn"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(false, true, false, true)
                            == RtRayTracingPipeline.DEFAULT_VISUAL_EXPERIMENT_FRAME_DISPATCH_INTERVAL,
                    "GPU shared render replacement should dispatch every frame so visible RT output is not artificially throttled"
            );
            require(
                    RtRayTracingPipeline.frameDispatchIntervalByProperties(false, false, true, true)
                            == RtRayTracingPipeline.DEFAULT_VISUAL_EXPERIMENT_FRAME_DISPATCH_INTERVAL,
                    "GPU shared visual experiments should dispatch every frame for live diagnostics"
            );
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
        try {
            System.clearProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY);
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

            System.setProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, "64");
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties() == 24,
                    "frame resource ring override should allow heavy GPU-resident gates without runaway allocation"
            );

            System.setProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, "bad");
            require(
                    RtRayTracingPipeline.frameResourceRingSizeByProperties() == 3,
                    "invalid frame resource ring override should fall back to the default"
            );
        } finally {
            restoreProperty(RtRayTracingPipeline.FRAME_RESOURCE_RING_SIZE_PROPERTY, previousRingSize);
        }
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
                presentationConfig.initialExtent().equals(new RtRayTracingPipeline.FrameOutputExtent(1280, 720)),
                "visible RT output should not start from the tiny diagnostic extent"
        );
        require(
                presentationConfig.resolve(frameState(125L, 1920, 1080)).equals(new RtRayTracingPipeline.FrameOutputExtent(853, 480)),
                "presentation output should downscale large render targets while CPU readback presentation is temporary"
        );
        require(
                presentationConfig.resolve(frameState(126L, 854, 480)).equals(new RtRayTracingPipeline.FrameOutputExtent(854, 480)),
                "presentation output should not upscale or distort a target already within budget"
        );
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
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                RtSceneMaterialTable.bootstrapSnapshot(),
                4,
                12L,
                2L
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

    private static void predictsWorldTlasPresentationBlockBeforeSubmission() {
        RtSectionBlasCache.TlasBuildInput readyInput = new RtSectionBlasCache.TlasBuildInput(
                10L,
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                RtSceneMaterialTable.bootstrapSnapshot(),
                0,
                0L,
                64L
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
                List.of(RtAccelerationStructure.TlasInstance.identity(1L)),
                RtSceneMaterialTable.bootstrapSnapshot(),
                3,
                512L,
                64L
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
                !RtWorldTlasCache.shouldPollCompletedWorldTlasBuild(false),
                "completed world TLAS builds must not be promoted while a frame may still read old descriptors"
        );
        require(
                RtWorldTlasCache.shouldDeferWorldTlasCompletionForDescriptor(false, true),
                "pending world TLAS completion should be retained until descriptor updates are safe"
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
                ))
        );
    }

    private static RendererFrameUpdate buildFrameUpdate(SectionKey key, int blockStateId) {
        SceneDatabase database = new SceneDatabase();
        SectionMaterialCache materialCache = new SectionMaterialCache();
        SectionGeometryCache geometryCache = new SectionGeometryCache();
        SectionMeshCache meshCache = new SectionMeshCache();
        database.replaceChunkSnapshot(new ChunkSnapshot(key.chunkKey(), key.y(), List.of(filledSection(key, blockStateId))));

        SceneUpdateBatch batch = database.drainPendingUpdates();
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
        return new RendererFrameUpdate(batch, material, geometry, mesh);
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
