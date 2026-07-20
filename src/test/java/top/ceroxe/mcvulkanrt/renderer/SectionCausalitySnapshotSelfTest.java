package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.Map;

/** Contract checks for section revision/causality alignment. */
public final class SectionCausalitySnapshotSelfTest {
    private SectionCausalitySnapshotSelfTest() {
    }

    public static void main(String[] args) {
        SectionKey first = new SectionKey(0, 0, 0);
        SectionKey second = new SectionKey(1, 0, 0);
        SectionRevisionSnapshot revisions = SectionRevisionSnapshot.copyOf(Map.of(first, 4L, second, 9L));
        RendererFrameCausality firstCause = new RendererFrameCausality(
                11L,
                RendererFrameSubmission.Source.FRAME_END,
                41L
        );
        RendererFrameCausality secondCause = new RendererFrameCausality(
                12L,
                RendererFrameSubmission.Source.TERRAIN_PREPARATION,
                42L
        );
        SectionCausalitySnapshot snapshot = SectionCausalitySnapshot.select(
                revisions,
                Map.of(first, firstCause, second, secondCause)
        );
        require(snapshot.membership() == revisions.membership(), "snapshot must retain revision membership identity");
        require(snapshot.causality(first) == firstCause, "first section causality must remain exact");
        require(snapshot.causality(second) == secondCause, "second section causality must remain exact");

        SectionRevisionSnapshot rebasedRevisions = SectionRevisionSnapshot.select(
                PackedSectionMembership.canonicalDistinct(revisions.sectionKeys()),
                revisions
        );
        SectionCausalitySnapshot rebased = snapshot.rebase(rebasedRevisions);
        require(rebased.causality(first) == firstCause, "rebase must preserve first section causality");
        require(rebased.causality(second) == secondCause, "rebase must preserve second section causality");

        SectionCausalitySnapshot unchanged = SectionCausalitySnapshot.select(
                revisions,
                Map.of(first, firstCause, second, secondCause),
                snapshot
        );
        require(unchanged == snapshot,
                "unchanged causality generation must preserve the complete publication identity");

        LinkedHashMap<SectionKey, Long> largeRevisions = new LinkedHashMap<>();
        LinkedHashMap<SectionKey, RendererFrameCausality> largeCausalities = new LinkedHashMap<>();
        for (int index = 0; index < 600; index++) {
            SectionKey key = new SectionKey(index, 0, 0);
            largeRevisions.put(key, (long) index);
            largeCausalities.put(key, firstCause);
        }
        SectionRevisionSnapshot largeRevisionSnapshot = SectionRevisionSnapshot.copyOf(largeRevisions);
        SectionCausalitySnapshot large = SectionCausalitySnapshot.select(
                largeRevisionSnapshot,
                largeCausalities
        );
        SectionKey changedKey = new SectionKey(300, 0, 0);
        largeCausalities.put(changedKey, secondCause);
        SectionCausalitySnapshot sparseSuccessor = SectionCausalitySnapshot.select(
                largeRevisionSnapshot,
                largeCausalities,
                large
        );
        require(sparseSuccessor != large && sparseSuccessor.causality(changedKey) == secondCause,
                "sparse causality update must publish the changed slot");
        require(sparseSuccessor.causality(new SectionKey(299, 0, 0)) == firstCause
                        && sparseSuccessor.causality(new SectionKey(301, 0, 0)) == firstCause,
                "sparse causality update must preserve neighboring page values");

        expectFailure(() -> SectionCausalitySnapshot.select(revisions, Map.of(first, firstCause)));
        System.out.println("SectionCausalitySnapshotSelfTest passed");
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException expected) {
            return;
        }
        throw new AssertionError("expected causality contract failure");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
