package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.renderer.SectionRevisionSnapshot;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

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
                "transition owner must observe the caller-owned predecessor publication identity");
        requiresWeakPredecessorOwnership();
        require(second.transitionStorage().enteredSections().length == 1,
                "transition owner must expose exactly one entered packed section");
        require(second.sectionsByChunk().get(new ChunkKey(1, 0)).contains(secondKey),
                "view owner must expose the changed column without rebuilding the facade set");
        require(second.canonicalIndex(secondKey) == 1,
                "facade canonical index must remain unchanged after owner extraction");
        preservesExactMembershipAcrossSameSizeReplacementChurn();
        System.out.println("PackedSectionMembershipArchitectureSelfTest passed");
    }

    /** Prevents a transition fast path from retaining every historical membership publication. */
    private static void requiresWeakPredecessorOwnership() {
        try {
            Field predecessor = PackedSectionTransition.class.getDeclaredField("predecessor");
            require(predecessor.getType() == WeakReference.class,
                    "transition predecessor must be weakly owned to prevent an unbounded publication chain");
        } catch (NoSuchFieldException exception) {
            throw new AssertionError("transition predecessor ownership field is missing", exception);
        }
    }

    /** Reproduces the active-view builder's persistent same-size replacement pattern. */
    private static void preservesExactMembershipAcrossSameSizeReplacementChurn() {
        int sectionCount = 259;
        Set<SectionKey> expected = new LinkedHashSet<>();
        for (int index = 0; index < sectionCount; index++) {
            expected.add(new SectionKey(index - 129, -3 + index % 7, index * 17 - 2_000));
        }
        PackedSectionMembership.Builder builder = PackedSectionMembership.builder(sectionCount);
        PackedSectionMembership publication = build(builder, expected, null);
        Random random = new Random(0x5EC710L);
        long nextIdentity = 10_000L;
        for (int generation = 0; generation < 20_000; generation++) {
            int retiredIndex = random.nextInt(expected.size());
            SectionKey retired = expected.stream().skip(retiredIndex).findFirst().orElseThrow();
            expected.remove(retired);
            SectionKey entered = generation == 7_093
                    ? new SectionKey(7, -3, 64)
                    : new SectionKey(
                            (int) (nextIdentity % 8_000L) - 4_000,
                            (int) (nextIdentity % 31L) - 15,
                            (int) (nextIdentity * 13L % 8_000L) - 4_000
                    );
            nextIdentity++;
            while (!expected.add(entered)) {
                entered = new SectionKey(entered.x() + 1, entered.y(), entered.z() - 1);
            }
            publication = build(builder, expected, publication);
            require(publication.size() == expected.size()
                            && publication.containsAll(expected)
                            && expected.containsAll(publication),
                    "persistent packed membership retained a ghost key at generation " + generation);
            Map<SectionKey, Long> revisions = new HashMap<>();
            for (SectionKey key : expected) {
                revisions.put(key, (long) generation);
            }
            SectionRevisionSnapshot.select(publication, revisions, SectionRevisionSnapshot.empty());
        }
    }

    private static PackedSectionMembership build(
            PackedSectionMembership.Builder builder,
            Set<SectionKey> keys,
            PackedSectionMembership previous
    ) {
        builder.reset(keys.size());
        for (SectionKey key : keys) {
            builder.add(key);
        }
        return builder.buildCanonical(previous);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
