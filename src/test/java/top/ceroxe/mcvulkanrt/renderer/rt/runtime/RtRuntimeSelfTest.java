package top.ceroxe.mcvulkanrt.renderer.rt.runtime;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanBindingProbe;
import top.ceroxe.mcvulkanrt.diagnostics.MinecraftGpuInteropProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Exercises only the runtime facade's capability and backend-failure state machine.
 * Scene extraction, Vulkan ownership, and pipeline dispatch are deliberately outside
 * this boundary so a runtime failure has a small, reproducible test surface.
 */
public final class RtRuntimeSelfTest {
    private static final int VK_SUCCESS = 0;
    private static final int VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU = 2;
    private static final int VK_API_VERSION_1_2 = makeApiVersion(1, 2, 0);
    private static final int NVIDIA_VENDOR_ID = 0x10DE;

    private RtRuntimeSelfTest() {
    }

    public static void main(String[] args) {
        ignoresUpdatesBeforeCapabilityGate();
        acceptsUpdatesAfterCapabilityGate();
        disablesUnsupportedCapability();
        forwardsViewObservedBeforeBackendInitialization();
        disablesWhenNativeBackendFails();
        preservesDiagnosticFailureAcrossUnavailableFallbacks();
        preservesDiagnosticFailureAcrossSummaryRefresh();
        preservesProbeFailureClassification();
        closesRetainedNativeBackendResources();
        pumpsReadyBackendOnEmptyFrames();
        System.out.println("RtRuntimeSelfTest passed");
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
        StringBuilder closed = new StringBuilder();
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> {
            scope.retain("partially opened backend", () -> closed.append("closed"));
            throw new IllegalStateException("backend boom");
        });
        rtCore.acceptCapability(capability(true));
        rtCore.acceptFrameUpdate(buildFrameUpdate(new SectionKey(10, 11, 12), 100));

        require(rtCore.state() == RtCore.State.DISABLED_BACKEND_FAILURE, "backend init failure should disable rt core");
        require(rtCore.summary().acceptedFrameUpdates() == 0L, "failed backend must not accept frame updates");
        require(rtCore.summary().backendSummary().contains("BACKEND_INITIALIZATION/acceptCapability"),
                "backend init failure must retain its classified root cause in the stable summary");
        require("closed".contentEquals(closed), "failed backend initialization must close retained native resources");
    }

    private static void preservesDiagnosticFailureAcrossUnavailableFallbacks() {
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public RtCore.NativeFrameTiming nativeFrameTiming() {
                throw new IllegalStateException("timing observation boom");
            }

            @Override
            public String summary() {
                return "nativeBackend=observation-test";
            }
        });
        rtCore.acceptCapability(capability(true));

        require(rtCore.nativeFrameTiming() == RtCore.NativeFrameTiming.unavailable(),
                "failed observation must still honor the non-blocking unavailable timing contract");
        String summary = rtCore.summary().backendSummary();
        require(summary.contains("OBSERVATION/nativeFrameTiming"),
                "unavailable timing fallback must expose the classified diagnostic failure");
        require(summary.contains("timing observation boom"),
                "unavailable timing fallback must retain the first failure message");
    }

    private static void preservesDiagnosticFailureAcrossSummaryRefresh() {
        int[] summaries = {0};
        GuardedRtCore rtCore = new GuardedRtCore((capability, scope) -> new GuardedRtCore.NativeBackend() {
            @Override
            public void acceptFrameUpdate(RendererFrameUpdate update) {
            }

            @Override
            public String summary() {
                if (summaries[0]++ == 0) {
                    return "nativeBackend=initial-summary";
                }
                throw new IllegalStateException("summary refresh boom");
            }
        });
        rtCore.acceptCapability(capability(true));
        rtCore.refreshDiagnosticSummary();

        String summary = rtCore.summary().backendSummary();
        require(summary.contains("nativeBackend=initial-summary"),
                "failed refresh must not replace the last known healthy backend summary");
        require(summary.contains("DIAGNOSTIC/refreshDiagnosticSummary"),
                "failed refresh must be retained as a classified diagnostic failure");
        require(summary.contains("summary refresh boom"),
                "failed refresh must retain its failure message");
    }

    private static void preservesProbeFailureClassification() {
        VulkanBindingProbe.ProbeStatus bindingFailure = new VulkanBindingProbe.ProbeStatus(
                "VK10.VK_API_VERSION_1_0", false, "java.lang.UnsatisfiedLinkError", "missing vulkan binding"
        );
        VulkanBindingProbe.Result bindings = new VulkanBindingProbe.Result(
                false,
                false,
                false,
                bindingFailure,
                new VulkanBindingProbe.ProbeStatus("acceleration", false, "", ""),
                new VulkanBindingProbe.ProbeStatus("pipeline", false, "", "")
        );
        require(bindings.api10Status().failed(), "binding probe must preserve a failed class link distinctly from false visibility");
        require(bindings.summary().contains("UnsatisfiedLinkError"),
                "binding probe summary must retain the linkage failure class");

        MinecraftGpuInteropProbe.CaptureStatus interopFailure = new MinecraftGpuInteropProbe.CaptureStatus(
                MinecraftGpuInteropProbe.State.FAILED,
                "captureActiveMinecraftGpuBackend",
                "java.lang.IllegalAccessException",
                "backend field inaccessible"
        );
        MinecraftGpuInteropProbe.Result interop = new MinecraftGpuInteropProbe.Result(
                false, null, null, null, null, "IllegalAccessException: backend field inaccessible", interopFailure
        );
        require(interop.captureStatus().failed(), "interop probe must expose a capture failure instead of generic unavailability");
        require(interop.summary().contains("captureActiveMinecraftGpuBackend"),
                "interop probe summary must retain the failed capture operation");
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
        rtCore.acceptFrameUpdate(RendererFrameUpdate.empty(emptyBatch()));

        require(backendPumps[0] == 1, "ready backend should be pumped even when the scene has no new changes");
        require(rtCore.summary().acceptedFrameUpdates() == 0L, "empty backend pumps must not inflate accepted update telemetry");
    }

    private static RendererFrameUpdate buildFrameUpdate(SectionKey key, int blockStateId) {
        SceneDatabase database = new SceneDatabase();
        database.replaceChunkSnapshot(new ChunkSnapshot(key.chunkKey(), key.y(), List.of(filledSection(key, blockStateId))));
        SceneUpdateBatch batch = database.drainPendingUpdates();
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
        return new RendererFrameUpdate(
                batch,
                material,
                geometry,
                mesh,
                top.ceroxe.mcvulkanrt.renderer.RendererFrameState.unavailable(),
                RendererUpdateLoop.BacklogSnapshot.empty()
        );
    }

    private static SceneUpdateBatch emptyBatch() {
        return new SceneUpdateBatch(
                Set.of(), Set.of(), Set.of(), Set.of(), Map.of(), false,
                0L, 0L, 0L, 0L, 0L, 0L, 0L
        );
    }

    private static SectionVoxelSnapshot filledSection(SectionKey key, int blockStateId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, blockStateId);
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static VulkanRtCapabilityProbe.Result capability(boolean ready) {
        return new VulkanRtCapabilityProbe.Result(
                VK_API_VERSION_1_2, true, false, "ok", VK_SUCCESS, "",
                List.of(new VulkanRtCapabilityProbe.DeviceReport(
                        ready ? "Ready RT Device" : "Unsupported Device",
                        NVIDIA_VENDOR_ID,
                        1,
                        VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU,
                        VK_API_VERSION_1_2,
                        ready, ready, ready, ready, ready, ready, ready, ready, ready, ready
                ))
        );
    }

    private static int makeApiVersion(int major, int minor, int patch) {
        return (major << 22) | (minor << 12) | patch;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
