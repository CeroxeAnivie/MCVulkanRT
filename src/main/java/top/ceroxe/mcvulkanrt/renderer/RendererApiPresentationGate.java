package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.FramePresentationEvidence;

/** Keeps visible-frame readiness distinct from GPU completion and command admission. */
public final class RendererApiPresentationGate {
    private RendererApiPresentationGate() {
    }

    public static void requireVisible(FramePresentationEvidence evidence) {
        Objects.requireNonNull(evidence, "evidence");
        if (evidence.outcome() != FramePresentationEvidence.Outcome.VISIBLE
                || evidence.consumerSequence().isEmpty()) {
            throw new IllegalStateException("frame lacks consumer-backed visible evidence: " + evidence);
        }
    }
}
