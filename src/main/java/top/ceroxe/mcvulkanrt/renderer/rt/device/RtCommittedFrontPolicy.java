package top.ceroxe.mcvulkanrt.renderer.rt.device;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameCommitPlan;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;

import java.util.Objects;

/**
 * Decides whether an immutable, already-published world generation remains safe to render.
 *
 * <p>Minecraft extracts camera and entity render state every frame. UE similarly keeps rendering
 * the committed GPUScene generation while dirty resources for its successor are uploaded. A
 * successor request therefore does not invalidate the committed front by itself; only updates
 * that change the visible meaning or membership of that front must suspend continuity.</p>
 */
final class RtCommittedFrontPolicy {
    private RtCommittedFrontPolicy() {
    }

    static Decision classify(
            boolean committedFrontValid,
            boolean hasCommittedWorld,
            boolean interactiveUrgency,
            boolean successorConvergencePending
    ) {
        if (!committedFrontValid) {
            return Decision.TERRAIN_INVALIDATED;
        }
        if (!hasCommittedWorld) {
            return Decision.NO_COMMITTED_WORLD;
        }
        if (interactiveUrgency) {
            return Decision.INTERACTIVE_URGENCY;
        }
        return successorConvergencePending ? Decision.ELIGIBLE : Decision.CONVERGED;
    }

    static boolean invalidatesCommittedFront(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (!commitPlan.hasTerrainWork()) {
            return false;
        }
        SceneUpdateBatch batch = update.batch();
        return invalidatesCommittedFront(
                commitPlan.fullResyncRequested(),
                !commitPlan.removedSections().isEmpty(),
                !commitPlan.unloadedChunks().isEmpty(),
                batch.hasBatchSectionRemovalSource(),
                batch.hasBatchBlockMutationSource()
        );
    }

    static boolean invalidatesCommittedFront(
            boolean fullResync,
            boolean removesSections,
            boolean unloadsChunks,
            boolean removalSource,
            boolean blockMutationSource
    ) {
        return fullResync || removesSections || unloadsChunks || removalSource || blockMutationSource;
    }

    static boolean generationIsCurrent(long invalidatedSectionRevision, long boundSectionRevision) {
        if (invalidatedSectionRevision < 0L || boundSectionRevision < 0L) {
            throw new IllegalArgumentException("committed-front section revisions must not be negative");
        }
        return boundSectionRevision >= invalidatedSectionRevision;
    }

    enum Decision {
        ELIGIBLE,
        CONVERGED,
        TERRAIN_INVALIDATED,
        NO_COMMITTED_WORLD,
        INTERACTIVE_URGENCY,
        CADENCE_DEFERRED,
        DISPATCH_REJECTED
    }
}
