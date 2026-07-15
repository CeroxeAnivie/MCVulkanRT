package top.ceroxe.mcvulkanrt.renderer.orchestration.transaction;

import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.rt.RtFrameTraceContext;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;

import java.util.Map;
import java.util.Set;

/** Dependency-free contract checks for renderer frame-transaction admission. */
public final class RendererFrameTransactionExecutorSelfTest {
    private RendererFrameTransactionExecutorSelfTest() {
    }

    public static void main(String[] args) {
        rejectsEmptyCameraLessUpdate();
        acceptsValidFrameState();
        exposesExplicitSnapshotAvailability();
        restoresNestedNativeTraceContext();
        System.out.println("RendererFrameTransactionExecutorSelfTest passed");
    }

    private static void rejectsEmptyCameraLessUpdate() {
        RendererFrameUpdate update = RendererFrameUpdate.empty(emptyBatch(), RendererFrameState.unavailable());
        require(!RendererFrameTransactionExecutor.accepts(update), "empty update without a frame state must not enter RT ownership");
    }

    private static void acceptsValidFrameState() {
        RendererFrameUpdate update = RendererFrameUpdate.empty(emptyBatch(), validFrameState(73L));
        require(RendererFrameTransactionExecutor.accepts(update), "valid frame state must advance the native frame lifecycle");
    }

    private static void exposesExplicitSnapshotAvailability() {
        RendererFrameTransactionExecutor.Snapshot unavailable = RendererFrameTransactionExecutor.Snapshot.unavailable();
        require(!unavailable.available(), "unavailable snapshot must not impersonate a transaction");
        RendererFrameTransactionExecutor.Snapshot accepted = new RendererFrameTransactionExecutor.Snapshot(
                9L,
                RendererFrameTransactionExecutor.Source.FRAME_END,
                73L,
                RtCore.State.READY_FOR_SCENE_UPDATES,
                RtCore.State.READY_FOR_SCENE_UPDATES,
                true,
                18L,
                24L,
                31L
        );
        require(accepted.available() && accepted.accepted() && accepted.publicationGeneration() == 18L,
                "accepted snapshot must retain its trace and resource-epoch evidence");
    }

    private static void restoresNestedNativeTraceContext() {
        long outerPrevious = RtFrameTraceContext.enter(71L);
        try {
            require(RtFrameTraceContext.activeTraceId() == 71L, "outer native trace must be visible");
            long nestedPrevious = RtFrameTraceContext.enter(72L);
            try {
                require(RtFrameTraceContext.activeTraceId() == 72L, "nested native trace must override outer trace");
            } finally {
                RtFrameTraceContext.restore(nestedPrevious);
            }
            require(RtFrameTraceContext.activeTraceId() == 71L, "nested native trace must restore outer trace");
        } finally {
            RtFrameTraceContext.restore(outerPrevious);
        }
        require(RtFrameTraceContext.activeTraceId() == -1L, "native trace must not leak after transaction completion");
    }

    private static SceneUpdateBatch emptyBatch() {
        return new SceneUpdateBatch(
                Set.of(), Set.of(), Set.of(), Set.of(), Map.of(), false,
                0L, 0L, 0L, 0L, 0L, 0L, 0L
        );
    }

    private static RendererFrameState validFrameState(long sequence) {
        return new RendererFrameState(
                sequence, true, 1280, 720,
                0.0D, 64.0D, 0.0D,
                0.0F, 0.0F,
                0.0F, 0.0F, -1.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                1.0F, 1.0F, 1.0F, 0.0F, -1.0F, 0.0F,
                CameraFluidMedium.air(), false, false
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
