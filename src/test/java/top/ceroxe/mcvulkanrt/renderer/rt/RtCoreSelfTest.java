package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionEncodedSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RtCoreSelfTest {
    private static final int VK_SUCCESS = 0;
    private static final int VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU = 1;
    private static final int VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU = 2;
    private static final int VK_API_VERSION_1_2 = makeApiVersion(1, 2, 0);
    private static final int NVIDIA_VENDOR_ID = 0x10DE;
    private static final int AMD_VENDOR_ID = 0x1002;
    private static final int INTEL_VENDOR_ID = 0x8086;

    private RtCoreSelfTest() {
    }

    public static void main(String[] args) {
        ignoresUpdatesBeforeCapabilityGate();
        acceptsUpdatesAfterCapabilityGate();
        disablesUnsupportedCapability();
        disablesWhenNativeBackendFails();
        closesRetainedNativeBackendResources();
        disablesWhenNativeBackendUpdateFailsAndClosesResources();
        pumpsReadyBackendOnEmptyFrames();
        forwardsFrameStateToReadyBackendOnEmptyFrames();
        forwardsLatestFrameSnapshotFromReadyBackend();
        prefersNvidiaDiscreteRtDevice();
        rejectsIntegratedRtDeviceForProduction();
        queuesSectionBlasBuildsWithBackpressure();
        evictsOldPendingSectionBlasBuildsWhenQueueBudgetIsExceeded();
        adaptsSectionBlasBuildBudgetToFrameCost();
        keepsDefaultRtPendingMeshSectionBudgetAlignedWithStreaming();
        packsSectionMaterialRecordsForClosestHitLookup();
        rejectsMismatchedTlasMaterialSnapshots();
        packsFrameUniformsWithStableLayout();
        enablesReadbackWhenPresentationNeedsCpuFrames();
        resolvesFrameOutputExtentForPresentation();
        summarizesRtFrameForegroundCoverage();
        defersSparseInitialWorldTlas();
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
        require(initial.maxBuilds() == 8, "adaptive budget should start at the configured max build count");
        require(initial.maxTriangles() == 96_000L, "adaptive budget should start at the configured triangle max");

        budget.recordBuild(8_000_000L, true);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits reduced = budget.currentLimits();
        require(reduced.maxBuilds() == 4, "slow BLAS builds should reduce per-frame build count");
        require(reduced.maxTriangles() == 48_000L, "slow BLAS builds should reduce per-frame triangle count");

        budget.recordBuild(1_000_000L, true);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits recovered = budget.currentLimits();
        require(recovered.maxBuilds() == 6, "fast backlogged builds should recover build count quickly without overshooting");
        require(recovered.maxTriangles() > reduced.maxTriangles(), "fast backlogged builds should recover triangle count");

        budget.recordIdle(false);
        RtSectionBlasCache.AdaptiveBuildBudget.Limits reset = budget.currentLimits();
        require(reset.maxBuilds() == 8, "idle budget should reset build count");
        require(reset.maxTriangles() == 96_000L, "idle budget should reset triangle count");
    }

    private static void keepsDefaultRtPendingMeshSectionBudgetAlignedWithStreaming() {
        top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget budget =
                top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget.DEFAULT;
        require(budget.maxRtPendingMeshSections() >= 8192,
                "default RT pending mesh section budget should tolerate sustained world-load bursts");
        require(budget.maxRtPendingMeshBytes() >= 384L * 1024L * 1024L,
                "default RT pending mesh byte budget should avoid dropping normal view-distance bursts");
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
                new byte[]{3}
        );

        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        RtSceneMaterialTable.Snapshot snapshot = RtSceneMaterialTable.Snapshot.fromSectionMaterials(List.of(material));

        require(material.faceCount() == 1, "single-face mesh should produce one material face");
        require(material.estimatedBytes() == 8, "face material record should be two packed ints");
        require(snapshot.sectionCount() == 1, "snapshot should contain one section range");
        require(snapshot.faceCount() == 1, "snapshot should contain one face record");
        require(snapshot.sectionRecords()[0] == 0, "first section face offset should be zero");
        require(snapshot.sectionRecords()[1] == 1, "first section face count should be one");
        require(snapshot.faceRecords()[0] == 12345, "block state id should be stored verbatim");
        require(snapshot.faceRecords()[1] == (7 | (3 << 8)), "fluid and direction should share the metadata word");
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
        require(buffer.getLong(80) == 123L, "frame sequence should be stored after frameInfo");
    }

    private static void enablesReadbackWhenPresentationNeedsCpuFrames() {
        require(
                !RtRayTracingPipeline.shouldEnableFrameReadback(false, false, false),
                "background RT dispatch should not force CPU readback when no presentation path needs it"
        );
        require(
                RtRayTracingPipeline.shouldEnableFrameReadback(true, false, false),
                "explicit readback property should enable frame snapshots"
        );
        require(
                RtRayTracingPipeline.shouldEnableFrameReadback(false, true, false),
                "presentation bridge requires CPU snapshots until shared-image presentation exists"
        );
        require(
                RtRayTracingPipeline.shouldEnableFrameReadback(false, false, true),
                "render replacement requires CPU snapshots until shared-image presentation exists"
        );
    }

    private static void resolvesFrameOutputExtentForPresentation() {
        RtRayTracingPipeline.FrameOutputConfig backgroundConfig =
                RtRayTracingPipeline.frameOutputConfig(0, 0, 1280 * 720, false);
        require(
                backgroundConfig.resolve(frameState(124L, 1920, 1080)).equals(new RtRayTracingPipeline.FrameOutputExtent(320, 180)),
                "background RT output should keep the conservative default extent"
        );

        RtRayTracingPipeline.FrameOutputConfig presentationConfig =
                RtRayTracingPipeline.frameOutputConfig(0, 0, 1280 * 720, true);
        require(
                presentationConfig.resolve(frameState(125L, 1920, 1080)).equals(new RtRayTracingPipeline.FrameOutputExtent(1280, 720)),
                "presentation output should follow the render target within the pixel budget"
        );
        require(
                presentationConfig.resolve(frameState(126L, 854, 480)).equals(new RtRayTracingPipeline.FrameOutputExtent(854, 480)),
                "presentation output should not upscale or distort a target already within budget"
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
        int background = rgba8(8, 14, 28, 255);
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
                        64
                ),
                "initial world TLAS should wait for enough sections while backlog exists"
        );
        require(
                !RtWorldTlasCache.shouldDeferInitialBuild(false, 1, 4, 64),
                "existing world TLAS should stay visible while later rebuilds are deferred"
        );
        require(
                !RtWorldTlasCache.shouldDeferInitialBuild(true, 1, 0, 64),
                "initial world TLAS should build sparse data when no backlog remains"
        );
        require(
                !RtWorldTlasCache.shouldDeferInitialBuild(true, 64, 4, 64),
                "initial world TLAS should build once the minimum useful section count is reached"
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

    private static int rgba8(int red, int green, int blue, int alpha) {
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static void putPixel(byte[] target, int pixelIndex, int rgba8) {
        int byteOffset = pixelIndex * Integer.BYTES;
        target[byteOffset] = (byte) rgba8;
        target[byteOffset + 1] = (byte) (rgba8 >>> 8);
        target[byteOffset + 2] = (byte) (rgba8 >>> 16);
        target[byteOffset + 3] = (byte) (rgba8 >>> 24);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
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
