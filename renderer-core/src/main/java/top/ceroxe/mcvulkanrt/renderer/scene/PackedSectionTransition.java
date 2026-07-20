package top.ceroxe.mcvulkanrt.renderer.scene;

/**
 * Immutable entered/exited facts for one publication edge. Keeping this contract separate from
 * membership storage makes transition proofs auditable without exposing or duplicating the full
 * section set.
 */
final class PackedSectionTransition {
    private static final long[] EMPTY = new long[0];
    private final PackedSectionMembership predecessor;
    private final long[] enteredSections;
    private final long[] exitedSections;

    private PackedSectionTransition(
            PackedSectionMembership predecessor,
            long[] enteredSections,
            long[] exitedSections
    ) {
        this.predecessor = predecessor;
        this.enteredSections = enteredSections == null ? EMPTY : enteredSections;
        this.exitedSections = exitedSections == null ? EMPTY : exitedSections;
    }

    static PackedSectionTransition of(
            PackedSectionMembership predecessor,
            long[] enteredSections,
            long[] exitedSections
    ) {
        return new PackedSectionTransition(
                enteredSections == null || exitedSections == null ? null : predecessor,
                enteredSections,
                exitedSections
        );
    }

    PackedSectionMembership predecessor() {
        return predecessor;
    }

    long[] enteredSections() {
        return enteredSections;
    }

    long[] exitedSections() {
        return exitedSections;
    }
}
