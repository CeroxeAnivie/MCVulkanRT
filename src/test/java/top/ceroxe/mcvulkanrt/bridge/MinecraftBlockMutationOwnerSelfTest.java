package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.BlockPos;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Set;

/** Offline parity checks for block-mutation fact production. */
public final class MinecraftBlockMutationOwnerSelfTest {
    private MinecraftBlockMutationOwnerSelfTest() {
    }

    public static void main(String[] args) {
        rejectsUnappliedAndIncompleteFacts();
        mapsInteriorMutationToOneSection();
        mapsBoundaryMutationToExactlyAffectedSections();
        preservesNegativeCoordinateFloorSemantics();
        System.out.println("MinecraftBlockMutationOwnerSelfTest passed");
    }

    private static void rejectsUnappliedAndIncompleteFacts() {
        MinecraftBlockMutationOwner.MutationObservation unchanged =
                MinecraftBlockMutationOwner.plan(new BlockPos(8, 72, 8), false);
        MinecraftBlockMutationOwner.MutationObservation missingPosition =
                MinecraftBlockMutationOwner.plan(null, true);
        require(!unchanged.applied() && unchanged.affectedSections().isEmpty(),
                "CFR false mutation result must not produce a renderer invalidation fact");
        require(!missingPosition.applied() && missingPosition.affectedSections().isEmpty(),
                "an incomplete hook fact must not create an ambiguous mutation request");
    }

    private static void mapsInteriorMutationToOneSection() {
        MinecraftBlockMutationOwner.MutationObservation observation =
                MinecraftBlockMutationOwner.plan(new BlockPos(8, 72, 8), true);
        require(observation.applied(), "successful block transition must be observed");
        require(observation.affectedSections().equals(List.of(new SectionKey(0, 4, 0))),
                "interior block-space neighborhood must stay within its single section");
    }

    private static void mapsBoundaryMutationToExactlyAffectedSections() {
        List<SectionKey> sections = MinecraftBlockMutationOwner.affectedSections(new BlockPos(15, 63, 15));
        Set<SectionKey> expected = Set.of(
                new SectionKey(0, 3, 0), new SectionKey(0, 3, 1),
                new SectionKey(0, 4, 0), new SectionKey(0, 4, 1),
                new SectionKey(1, 3, 0), new SectionKey(1, 3, 1),
                new SectionKey(1, 4, 0), new SectionKey(1, 4, 1)
        );
        require(sections.size() == 8 && Set.copyOf(sections).equals(expected),
                "section boundary mutation must refresh exactly its eight physically adjacent sections");
    }

    private static void preservesNegativeCoordinateFloorSemantics() {
        List<SectionKey> sections = MinecraftBlockMutationOwner.affectedSections(new BlockPos(-1, 72, -1));
        require(sections.equals(List.of(new SectionKey(-1, 4, -1), new SectionKey(0, 4, -1),
                        new SectionKey(-1, 4, 0), new SectionKey(0, 4, 0))),
                "negative boundary conversion must use floor division, not truncation toward zero");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
