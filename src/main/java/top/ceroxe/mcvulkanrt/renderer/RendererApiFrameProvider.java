package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionPlan;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceMutationKey;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;

/**
 * Provider-owned translation boundary for one complete captured world interval.
 *
 * <p>The host supplies only generic draw facts and the stable resource projection.  A provider
 * must return an exact RT command bundle plus a composition request; it may not manufacture a
 * fallback mesh, infer Minecraft content categories, or retain the captured frame after return.</p>
 */
@FunctionalInterface
public interface RendererApiFrameProvider {
    Optional<PreparedFrame> prepare(RtCaptureCoordinator.CapturedWorldFrame frame,
            RendererApiResourceTable resources, OwnedSemanticAssets assets);

    /** Bounded render-thread diagnostic for the most recent rejected preparation, if available. */
    default String lastFailure() {
        return null;
    }

    /** Gives a stateful provider one render-thread opportunity to refresh GPU completion evidence. */
    default void beforePrepare(Renderer renderer) {
    }

    /**
     * Commits provider-owned resource publication after the API has admitted the resource
     * transaction.  Admission publishes residency only; it still does not imply that the later
     * RT command was accepted or that the GPU has consumed the resources.
     */
    default void onResourcesAccepted(PreparedFrame frame, ResourceTransactionEvidence evidence) {
    }

    /** Commits provider reservations only after the API accepted the RT command transaction. */
    default void onTraceAccepted(PreparedFrame frame, CommandExecutionEvidence evidence) {
    }

    /**
     * Builds the exact composition request after the renderer has assigned the command
     * transaction identity.  A captured frame sequence is intentionally not a mutation identity:
     * the submission clock may rebase it, and the composition source must name that rebased
     * transaction or the backend must reject the request as an uncompleted source.
     */
    default FrameCompositionRequest compositionFor(PreparedFrame frame, CommandExecutionEvidence evidence) {
        Objects.requireNonNull(frame, "frame");
        return frame.compositionFor(evidence);
    }

    /** Releases or invalidates provider reservations when the frame cannot be submitted. */
    default void onFrameRejected(PreparedFrame frame, String reason) {
    }

    record PreparedFrame(RendererApiRtSubmission submission,
            FrameCompositionRequest composition,
            Optional<RenderResourceTransaction> resources) {
        public PreparedFrame {
            submission = Objects.requireNonNull(submission, "submission");
            composition = Objects.requireNonNull(composition, "composition");
            if (composition.frameSequence() != submission.sequence()) {
                throw new IllegalArgumentException("composition and RT submission sequences differ");
            }
            if (composition.width() != submission.width() || composition.height() != submission.height()) {
                throw new IllegalArgumentException("composition and RT submission extents differ");
            }
            resources = Objects.requireNonNull(resources, "resources");
        }

        public PreparedFrame(RendererApiRtSubmission submission,
                FrameCompositionRequest composition) {
            this(submission, composition, Optional.empty());
        }

        /**
         * Rebinds only the RT output source to the command transaction that actually produced it.
         * The request retained during preparation is a geometry/format template; using it as a
         * completed source would confuse the Minecraft capture clock with the API command clock.
         */
        public FrameCompositionRequest compositionFor(CommandExecutionEvidence evidence) {
            Objects.requireNonNull(evidence, "evidence");
            if (!evidence.outcome().accepted()) {
                throw new IllegalArgumentException("composition requires an accepted RT command");
            }
            ResourceGenerationKey outputGeneration = ResourceGenerationKey.of(submission.output().texture());
            FrameCompositionPlan.Layer first = composition.layers().get(0);
            if (!first.source().generation().equals(outputGeneration)) {
                throw new IllegalStateException("composition template does not source the RT output generation: "
                        + first.source().generation() + " != " + outputGeneration);
            }
            if (evidence.outcome().outputProduced()
                    && evidence.outputResource().isPresent()
                    && !evidence.outputResource().orElseThrow().equals(submission.output().texture().id())) {
                throw new IllegalStateException("RT evidence names a different output resource: "
                        + evidence.outputResource().orElseThrow() + " != " + submission.output().texture().id());
            }
            ArrayList<FrameCompositionPlan.Layer> rebound = new ArrayList<>(composition.layers().size());
            rebound.add(new FrameCompositionPlan.Layer(
                    new ResourceMutationKey(outputGeneration, evidence.transactionSequence()), first.operation()));
            for (int index = 1; index < composition.layers().size(); ++index) {
                rebound.add(composition.layers().get(index));
            }
            return new FrameCompositionRequest(rebound, composition.width(), composition.height(),
                    composition.format(), composition.frameSequence(), composition.sceneRevision(),
                    composition.alphaEncoding());
        }
    }
}
