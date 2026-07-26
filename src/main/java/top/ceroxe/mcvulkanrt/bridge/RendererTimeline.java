package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.SubmissionRejectedException;

import java.util.Objects;

/**
 * Single-writer temporal contract shared by scene publication and frame admission.
 *
 * <p>A deferred frame owns no sequence. Keeping both counters here prevents unrelated bridge
 * paths from advancing one side of the contract without the other and makes provider contract
 * violations fail at the boundary where they originate.</p>
 */
final class RendererTimeline {
    private long acceptedSceneRevision;
    private long acceptedFrameSequence = -1L;
    private long latestSubmittedSceneRevision = -1L;

    long nextSceneRevision() {
        return Math.addExact(acceptedSceneRevision, 1L);
    }

    boolean tryApply(RayTracingRenderer renderer, SceneTransaction transaction) {
        Objects.requireNonNull(renderer, "renderer");
        Objects.requireNonNull(transaction, "transaction");
        long expectedRevision = nextSceneRevision();
        if (transaction.revision() != expectedRevision) {
            throw new IllegalArgumentException(
                    "scene revision must be " + expectedRevision + ", got " + transaction.revision()
            );
        }

        RayTracingRenderer.SceneUpdateResult result;
        try {
            result = renderer.apply(transaction);
        } catch (SubmissionRejectedException capacityRefusal) {
            // The API contract guarantees that a capacity refusal publishes no partial
            // state. The caller may therefore retry this exact revision after retaining
            // its complete logical transaction.
            return false;
        }
        if (result.acceptedSceneRevision() != expectedRevision) {
            throw new IllegalStateException(
                    "RTAPI accepted scene revision " + result.acceptedSceneRevision()
                            + " for submitted revision " + expectedRevision
            );
        }
        acceptedSceneRevision = expectedRevision;
        return true;
    }

    boolean trySubmit(
            RayTracingRenderer renderer,
            int width,
            int height,
            CameraState cameraState
    ) {
        Objects.requireNonNull(renderer, "renderer");
        Objects.requireNonNull(cameraState, "cameraState");
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("frame dimensions must be positive");
        }

        long candidateSequence = Math.addExact(acceptedFrameSequence, 1L);
        RenderFrameRequest request = RenderFrameRequest
                .builder(candidateSequence, width, height, cameraState)
                .minimumSceneRevision(acceptedSceneRevision)
                .build();
        RayTracingRenderer.FrameSubmissionAttempt attempt = renderer.trySubmit(request);
        if (attempt instanceof RayTracingRenderer.FrameSubmissionDeferred) {
            return false;
        }

        RayTracingRenderer.FrameSubmissionResult submission =
                ((RayTracingRenderer.FrameSubmitted) attempt).submission();
        if (submission.frameSequence() != candidateSequence) {
            throw new IllegalStateException(
                    "RTAPI accepted frame sequence " + submission.frameSequence()
                            + " for submitted sequence " + candidateSequence
            );
        }
        if (submission.scheduledSceneRevision() < acceptedSceneRevision) {
            throw new IllegalStateException(
                    "RTAPI scheduled scene revision " + submission.scheduledSceneRevision()
                            + " below required revision " + acceptedSceneRevision
            );
        }
        acceptedFrameSequence = candidateSequence;
        latestSubmittedSceneRevision = submission.scheduledSceneRevision();
        return true;
    }

    /**
     * Returns whether the currently accepted scene has crossed frame admission.
     *
     * <p>Scene generations converge asynchronously. Publishing another generation
     * before the current one has admitted a frame can indefinitely keep the frame
     * timeline behind the scene timeline during initial world ingestion.</p>
     */
    boolean acceptedSceneHasSubmittedFrame() {
        return latestSubmittedSceneRevision >= acceptedSceneRevision;
    }

    long acceptedSceneRevision() {
        return acceptedSceneRevision;
    }

    long acceptedFrameSequence() {
        return acceptedFrameSequence;
    }
}
