package top.ceroxe.mcvulkanrt.renderer.orchestration.transaction;

import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.RendererChainIdentity;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameSubmission;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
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
        retainsExplicitSubmissionCausality();
        marksCompatibilitySubmissionUntraced();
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

    private static void retainsExplicitSubmissionCausality() {
        RendererChainIdentity identity = new RendererChainIdentity(
                71L,
                RendererFrameSubmission.Source.FRAME_END,
                73L,
                11L,
                12L,
                13L,
                14L,
                15L,
                16L,
                17L
        );
        RendererFrameSubmission submission = new RendererFrameSubmission(
                identity,
                RendererFrameUpdate.empty(emptyBatch(), validFrameState(73L))
        );
        RendererFrameCausality causality = submission.causality();
        require(causality.traceId() == 71L, "causality must retain the admitted transaction trace");
        require(causality.frameSequence() == 73L, "causality must retain the submitted frame sequence");
        require(causality.source() == RendererFrameSubmission.Source.FRAME_END,
                "causality must retain the submission source");
        require(causality.traced(), "production submission causality must be traceable");
        require(causality.chainIdentity() == identity,
                "asynchronous causality must retain the exact admitted chain identity");
        require(causality.chainIdentity().nativeOwnershipGeneration() == 12L
                        && causality.chainIdentity().successorGeneration() == 13L,
                "causality must retain cross-owner generation anchors");
    }

    private static void marksCompatibilitySubmissionUntraced() {
        RendererFrameSubmission submission = RendererFrameSubmission.untraced(
                RendererFrameUpdate.empty(emptyBatch(), validFrameState(74L))
        );
        require(submission.causality().traceId() == RendererFrameCausality.UNTRACED_TRACE_ID,
                "compatibility submission must not impersonate a production transaction");
        require(!submission.causality().traced(), "compatibility submission must remain explicitly untraced");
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
