package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import net.minecraft.client.renderer.feature.submit.SubmitNode;

import java.util.Objects;

/** Finalizes vanilla CPU feature submissions at the RT replacement boundary. */
public final class VanillaFeatureSubmissionBoundary {
    private static final FeatureRenderPhase.Output DISCARD_OUTPUT = new FeatureRenderPhase.Output() {
        @Override
        public void accept(SubmitNode submit, boolean ordered) {
        }
    };

    private VanillaFeatureSubmissionBoundary() {
    }

    public static boolean complete(boolean replacementAccepted, SubmitNodeStorage storage) {
        SubmitNodeStorage submissions = Objects.requireNonNull(storage, "storage");
        if (!replacementAccepted) {
            return false;
        }

        /*
         * Vanilla prepareFrame() normally drains each phase before uploading its
         * shared vertex buffer. RT replacement intentionally skips that complete
         * GPU-facing path. Drain into a no-op output here so every phase releases
         * references to model states, then remove the now-empty order buckets.
         * This is the ownership transfer point: a declined replacement leaves the
         * storage untouched for vanilla, while an accepted replacement cannot
         * retain or replay CPU submissions in a later frame.
         */
        submissions.drainPhases(phase -> phase.sortInto(DISCARD_OUTPUT));
        submissions.getSubmitsPerOrder().clear();
        return true;
    }
}
