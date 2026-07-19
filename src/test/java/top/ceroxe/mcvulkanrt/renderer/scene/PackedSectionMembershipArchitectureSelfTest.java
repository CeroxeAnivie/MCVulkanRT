package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.List;

/** Verifies the facade delegates storage, transition facts, and views to distinct internal owners. */
public final class PackedSectionMembershipArchitectureSelfTest {
    private PackedSectionMembershipArchitectureSelfTest() {
    }

    public static void main(String[] args) {
        SectionKey firstKey = new SectionKey(0, 4, 0);
        SectionKey secondKey = new SectionKey(1, 4, 0);
        PackedSectionMembership first = PackedSectionMembership.canonicalDistinct(List.of(firstKey));
        PackedSectionMembership second = first.withAdded(secondKey);

        require(first.canonicalKeysStorage() instanceof PackedSectionCanonicalOrder,
                "canonical storage must be owned by PackedSectionCanonicalOrder");
        require(first.membershipIndexStorage() instanceof PackedSectionIndex,
                "packed lookup must be owned by PackedSectionIndex");
        require(first.columnIndexStorage() instanceof PackedSectionColumnIndex,
                "chunk columns must be owned by PackedSectionColumnIndex");
        require(second.transitionStorage().predecessor() == first,
                "transition owner must retain the predecessor publication identity");
        require(second.transitionStorage().enteredSections().length == 1,
                "transition owner must expose exactly one entered packed section");
        require(second.sectionsByChunk().get(new ChunkKey(1, 0)).contains(secondKey),
                "view owner must expose the changed column without rebuilding the facade set");
        require(second.canonicalIndex(secondKey) == 1,
                "facade canonical index must remain unchanged after owner extraction");
        System.out.println("PackedSectionMembershipArchitectureSelfTest passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
