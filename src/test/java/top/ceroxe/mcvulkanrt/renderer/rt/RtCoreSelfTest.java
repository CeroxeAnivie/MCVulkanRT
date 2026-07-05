package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionEncodedSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.List;

public final class RtCoreSelfTest {
    private static final int VK_SUCCESS = 0;
    private static final int VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU = 2;
    private static final int VK_API_VERSION_1_2 = makeApiVersion(1, 2, 0);

    private RtCoreSelfTest() {
    }

    public static void main(String[] args) {
        ignoresUpdatesBeforeCapabilityGate();
        acceptsUpdatesAfterCapabilityGate();
        disablesUnsupportedCapability();
        disablesWhenNativeBackendFails();
        closesRetainedNativeBackendResources();
        disablesWhenNativeBackendUpdateFailsAndClosesResources();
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

    private static VulkanRtCapabilityProbe.Result capability(boolean ready) {
        VulkanRtCapabilityProbe.DeviceReport device = new VulkanRtCapabilityProbe.DeviceReport(
                ready ? "Ready RT Device" : "Unsupported Device",
                0x10DE,
                1,
                VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU,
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
        return new VulkanRtCapabilityProbe.Result(
                VK_API_VERSION_1_2,
                true,
                false,
                "ok",
                VK_SUCCESS,
                "",
                List.of(device)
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
