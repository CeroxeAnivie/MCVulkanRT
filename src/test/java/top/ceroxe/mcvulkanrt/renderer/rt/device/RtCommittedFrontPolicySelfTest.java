package top.ceroxe.mcvulkanrt.renderer.rt.device;

import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;

/** Focused dependency-free checks for immutable-front rendering continuity. */
public final class RtCommittedFrontPolicySelfTest {
    private RtCommittedFrontPolicySelfTest() {
    }

    public static void main(String[] args) {
        preservesCommittedFrontDuringConvergence();
        rejectsInvalidatedCommittedFront();
        retainsInvalidationUntilSuccessorPublication();
        invalidatesOnlySemanticTerrainChanges();
        boundsVisualWorkDuringResourceConvergence();
        removesInteractiveEmptySectionsWithoutFrontDeadlock();
        System.out.println("RtCommittedFrontPolicySelfTest passed");
    }

    private static void preservesCommittedFrontDuringConvergence() {
        require(
                RtCommittedFrontPolicy.classify(true, true, false, true)
                        == RtCommittedFrontPolicy.Decision.ELIGIBLE,
                "a valid immutable front must remain renderable while its successor converges"
        );
        require(
                RtCommittedFrontPolicy.classify(true, true, false, false)
                        == RtCommittedFrontPolicy.Decision.CONVERGED,
                "normal frame production must own the converged path"
        );
    }

    private static void rejectsInvalidatedCommittedFront() {
        require(
                RtCommittedFrontPolicy.classify(false, true, false, true)
                        == RtCommittedFrontPolicy.Decision.TERRAIN_INVALIDATED,
                "removal, unload, full resync, and block mutation must not render stale terrain"
        );
        require(
                RtCommittedFrontPolicy.classify(false, true, false, false)
                        == RtCommittedFrontPolicy.Decision.TERRAIN_INVALIDATED,
                "an unpublished invalidation must outrank a transient converged readiness observation"
        );
        require(
                RtCommittedFrontPolicy.classify(true, true, true, true)
                        == RtCommittedFrontPolicy.Decision.INTERACTIVE_URGENCY,
                "an accepted interactive mutation must wait for its committed replacement front"
        );
        require(
                RtCommittedFrontPolicy.classify(true, false, false, true)
                        == RtCommittedFrontPolicy.Decision.NO_COMMITTED_WORLD,
                "continuity requires a previously committed world front"
        );
    }

    private static void retainsInvalidationUntilSuccessorPublication() {
        require(!RtCommittedFrontPolicy.generationIsCurrent(8L, 7L),
                "a later empty frame must not resurrect terrain invalidated by an earlier accepted update");
        require(RtCommittedFrontPolicy.generationIsCurrent(8L, 8L),
                "binding the successor generation must atomically restore committed-front continuity");
        require(RtCommittedFrontPolicy.generationIsCurrent(8L, 9L),
                "a newer committed generation must satisfy every earlier invalidation");
    }

    private static void invalidatesOnlySemanticTerrainChanges() {
        require(!RtCommittedFrontPolicy.invalidatesCommittedFront(false, false, false, false, false),
                "material-only and additive streaming updates must not invalidate the front");
        require(RtCommittedFrontPolicy.invalidatesCommittedFront(true, false, false, false, false),
                "full resync must invalidate the previous front");
        require(RtCommittedFrontPolicy.invalidatesCommittedFront(false, true, false, false, false),
                "section removal must invalidate the previous front");
        require(RtCommittedFrontPolicy.invalidatesCommittedFront(false, false, true, false, false),
                "chunk unload must invalidate the previous front");
        require(RtCommittedFrontPolicy.invalidatesCommittedFront(false, false, false, false, true),
                "block mutation must invalidate the previous front until its successor publishes");
    }

    private static void boundsVisualWorkDuringResourceConvergence() {
        require(RtResourceConvergenceCadence.shouldDispatchCommittedFront(8L, 7L, 100L, 1_000L),
                "a newly published terrain generation must bypass the visual cadence");
        require(!RtResourceConvergenceCadence.shouldDispatchCommittedFront(8L, 8L, 999L, 1_000L),
                "an unchanged committed front must leave queue ownership to resource convergence");
        require(RtResourceConvergenceCadence.shouldDispatchCommittedFront(8L, 8L, 1_000L, 1_000L),
                "the visual deadline must bound camera and dynamic-state staleness");

        long wrappedDeadline = RtResourceConvergenceCadence.nextVisualDeadline(Long.MAX_VALUE - 4L, 10L);
        require(!RtResourceConvergenceCadence.deadlineReached(Long.MAX_VALUE - 1L, wrappedDeadline),
                "a wrapped future deadline must not be mistaken for an expired deadline");
        require(RtResourceConvergenceCadence.deadlineReached(wrappedDeadline, wrappedDeadline),
                "a wrapped deadline must expire exactly at its target nanoTime");
        require(expectFailure(() -> RtResourceConvergenceCadence.nextVisualDeadline(0L, 0L))
                        instanceof IllegalArgumentException,
                "zero convergence cadence must be rejected");
        require(expectFailure(() -> RtResourceConvergenceCadence.shouldDispatchCommittedFront(-1L, -1L, 0L, 0L))
                        instanceof IllegalArgumentException,
                "dispatch cadence must reject an unpublished terrain revision");
    }

    private static void removesInteractiveEmptySectionsWithoutFrontDeadlock() {
        require(RtSectionBlasCache.deferEmptySectionRemoval(true, true),
                "non-semantic empty successors may retain a committed presentation generation");
        require(!RtSectionBlasCache.deferEmptySectionRemoval(
                        true,
                        true,
                        SceneUpdateBatch.sourceFlagsForBlockMutation()
                ),
                "digging the last block must not wait for the front that still contains that block");
        require(RtSectionBlasCache.deferEmptySectionRemoval(
                        true,
                        true,
                        SceneUpdateBatch.SOURCE_SECTION_REMOVAL
                ),
                "streaming unload must not promote a bulk removal into the interactive lane");
    }

    private static Throwable expectFailure(Runnable action) {
        try {
            action.run();
            return null;
        } catch (Throwable failure) {
            return failure;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
