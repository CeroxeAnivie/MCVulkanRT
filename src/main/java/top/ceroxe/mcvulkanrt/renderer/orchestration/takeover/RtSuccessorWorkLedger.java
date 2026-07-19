package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;

import java.util.Objects;

/**
 * Immutable evidence for one bounded successor transaction.
 *
 * <p>The ledger is deliberately a value object: authority selection remains
 * owned by the foreground epoch, while consumers can inspect the exact
 * successor state without reading a collection of mutable fields at different
 * instants. A successor generation is build priority only; presentation is
 * advanced separately after complete topology resolution.</p>
 */
public record RtSuccessorWorkLedger(
        long successorGeneration,
        PackedSectionMembership generationSectionKeys,
        PackedSectionMembership presentationSectionKeys,
        PackedSectionMembership resolvedEmptySectionKeys,
        boolean topologyResolved,
        boolean topologyDirty,
        boolean topologyDeltaObserved,
        long topologySnapshotRevision,
        long topologyBuildCount,
        long generationViewRevision,
        long settledAuthorityViewRevision,
        PackedSectionMembership settledCommittedFrontSectionKeys
) {
    private static final RtSuccessorWorkLedger EMPTY = new RtSuccessorWorkLedger(
            -1L,
            PackedSectionMembership.empty(),
            PackedSectionMembership.empty(),
            PackedSectionMembership.empty(),
            false,
            false,
            false,
            -1L,
            0L,
            -1L,
            -1L,
            PackedSectionMembership.empty()
    );

    public RtSuccessorWorkLedger {
        if (successorGeneration < -1L) {
            throw new IllegalArgumentException("successorGeneration must be -1 or greater");
        }
        generationSectionKeys = Objects.requireNonNull(generationSectionKeys, "generationSectionKeys");
        presentationSectionKeys = Objects.requireNonNull(presentationSectionKeys, "presentationSectionKeys");
        resolvedEmptySectionKeys = Objects.requireNonNull(resolvedEmptySectionKeys, "resolvedEmptySectionKeys");
        settledCommittedFrontSectionKeys = Objects.requireNonNull(
                settledCommittedFrontSectionKeys, "settledCommittedFrontSectionKeys"
        );
        if (topologySnapshotRevision < -1L || topologyBuildCount < 0L || generationViewRevision < -1L
                || settledAuthorityViewRevision < -1L) {
            throw new IllegalArgumentException("successor ledger revisions are invalid");
        }
        if (presentationSectionKeys.size() > generationSectionKeys.size()
                || !generationSectionKeys.containsAll(presentationSectionKeys)) {
            throw new IllegalArgumentException("successor presentation must be a subset of its generation");
        }
        /*
         * Resolved-empty progress intentionally survives a committed successor
         * so the same authority does not enqueue zero-triangle sections again.
         * It therefore may outlive the active generation membership.
         */
    }

    public static RtSuccessorWorkLedger empty() {
        return EMPTY;
    }

    public boolean inFlight() {
        return !generationSectionKeys.isEmpty();
    }

    public boolean settledFor(long authorityViewRevision, PackedSectionMembership committedFront) {
        Objects.requireNonNull(committedFront, "committedFront");
        return !inFlight()
                && settledAuthorityViewRevision == authorityViewRevision
                && settledCommittedFrontSectionKeys == committedFront;
    }
}
