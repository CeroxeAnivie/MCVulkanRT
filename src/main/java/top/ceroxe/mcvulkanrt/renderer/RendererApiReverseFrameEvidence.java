package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.FramePresentationEvidence;

/**
 * Validates a frame only from the evidence emitted after composition and host presentation.
 *
 * <p>This deliberately does not inspect a provider, command list, lease, or GL object.  The
 * observable result is the source of truth here: a frame is accepted only when the final records
 * still identify the requested frame and explicitly carry consumer-backed visibility.</p>
 */
public final class RendererApiReverseFrameEvidence {
    private RendererApiReverseFrameEvidence() {
    }

    public static void requireVisible(FrameCompositionRequest request,
            FrameCompositionEvidence composition, FramePresentationEvidence presentation) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(composition, "composition");
        Objects.requireNonNull(presentation, "presentation");
        if (composition.outcome() == FrameCompositionEvidence.Outcome.REJECTED) {
            throw new IllegalStateException("visible evidence follows a rejected composition: " + composition);
        }
        if (composition.frameSequence() != request.frameSequence()
                || composition.sceneRevision() != request.sceneRevision()
                || composition.width() != request.width()
                || composition.height() != request.height()
                || composition.format() != request.format()) {
            throw new IllegalStateException("final composition evidence does not identify the requested frame: "
                    + composition);
        }
        if (presentation.outcome() != FramePresentationEvidence.Outcome.VISIBLE
                || presentation.consumerSequence().isEmpty()) {
            throw new IllegalStateException("final presentation evidence is not consumer-visible: " + presentation);
        }
        if (presentation.commandSequence() < 0L) {
            throw new IllegalStateException("visible presentation has no command sequence");
        }
    }
}
