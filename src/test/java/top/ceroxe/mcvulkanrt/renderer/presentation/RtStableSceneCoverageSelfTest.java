package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Set;

/** Locks the raster-frustum versus persistent-RT-scene ownership boundary. */
public final class RtStableSceneCoverageSelfTest {
    private RtStableSceneCoverageSelfTest() {
    }

    public static void main(String[] args) {
        RtStableSceneCoverage coverage = new RtStableSceneCoverage();
        RendererFrameState camera = frame(0.0D, 80.0D, 0.0D);
        SectionKey north = new SectionKey(0, 5, -1);
        SectionKey east = new SectionKey(1, 5, 0);
        SectionKey south = new SectionKey(0, 5, 1);
        SectionKey entering = new SectionKey(2, 5, 0);

        PackedSectionMembership bootstrapMembership = PackedSectionMembership.canonicalDistinct(
                List.of(north, east)
        );
        RtStableSceneCoverage.Decision bootstrap = coverage.observe(
                false,
                camera,
                bootstrapMembership,
                TerrainResidencySnapshot.empty(),
                true,
                0L
        );
        require(bootstrap.membership() == bootstrapMembership,
                "bootstrap coverage must preserve the bridge's packed publication identity");
        require(expectFailure(() -> coverage.observe(
                false,
                camera,
                List.of(north, north),
                TerrainResidencySnapshot.empty(),
                true,
                0L
        )) instanceof IllegalArgumentException,
                "external bootstrap lists must still reject duplicate section coordinates");

        Set<ChunkKey> localWindow = Set.of(north.chunkKey(), east.chunkKey(), south.chunkKey());
        PackedSectionMembership initialGeometry = PackedSectionMembership.canonicalDistinct(List.of(north));
        TerrainResidencySnapshot initialResidency = residency(
                0L, localWindow, initialGeometry, localWindow, Set.of(), Set.of(north), Set.of()
        );
        RtStableSceneCoverage.Decision initial = coverage.observe(
                true, camera, List.of(), initialResidency, true, 1L
        );
        require(initial.publish() && !initial.resetGeneration(), "first resident discovery must establish persistent ownership");
        require(initial.membership() == initialGeometry,
                "stable coverage must forward the terrain residency packed identity");
        require(initial.coverage().equals(List.of(north)), "initial coverage must retain raster source");
        require(initial.membership().contains(north), "ordered coverage membership must support indexed containment");
        require(expectFailure(() -> initial.membership().remove(north)) instanceof UnsupportedOperationException,
                "published coverage membership must remain immutable");

        PackedSectionMembership turnGeometry = PackedSectionMembership.canonicalDistinct(List.of(north, east));
        RtStableSceneCoverage.Decision turn = coverage.observe(true, camera, List.of(), residency(
                1L, localWindow, turnGeometry, Set.of(), Set.of(), Set.of(east), Set.of()
        ), true, 2L);
        require(turn.publish(), "resident geometry authority may discover another section");
        require(turn.membership() == turnGeometry,
                "changed residency generation must forward its new packed identity without refreezing");
        require(turn.coverage().equals(List.of(north, east)), "resident geometry authority must retain both slots");

        RtStableSceneCoverage.Decision southTurn = coverage.observe(true, camera, List.of(), residency(
                2L, localWindow, Set.of(north, south, east), Set.of(), Set.of(), Set.of(south), Set.of()
        ), true, 3L);
        require(southTurn.publish(), "resident geometry authority may discover another column");
        require(southTurn.coverage().equals(List.of(north, south, east)), "all resident geometry must own stable slots");

        RtStableSceneCoverage.Decision airRemoval = coverage.observe(true, camera, List.of(), residency(
                3L, localWindow, Set.of(north, south), Set.of(), Set.of(), Set.of(), Set.of(east)
        ), true, 4L);
        require(airRemoval.publish(), "live geometry removal must retire a stable slot inside the resident window");
        require(airRemoval.coverage().equals(List.of(north, south)),
                "a stale source must not re-admit a section that live chunk state now classifies as air");

        Set<ChunkKey> movedWindow = Set.of(south.chunkKey(), east.chunkKey(), entering.chunkKey());
        RtStableSceneCoverage.Decision move = coverage.observe(true, frame(16.0D, 80.0D, 0.0D), List.of(), residency(
                4L,
                movedWindow,
                Set.of(south, east, entering),
                Set.of(entering.chunkKey()),
                Set.of(north.chunkKey()),
                Set.of(east, entering),
                Set.of(north)
        ), false, 5L);
        require(move.publish() && !move.resetGeneration(), "owner-window movement must update slots incrementally");
        require(move.coverage().equals(List.of(south, east, entering)),
                "movement must retire departed geometry and admit entering geometry before its source is ready");

        RtStableSceneCoverage.Decision stable = coverage.observe(
                true, frame(16.0D, 80.0D, 0.0D), List.of(), residency(
                        4L, movedWindow, Set.of(south, east, entering),
                        Set.of(entering.chunkKey()), Set.of(north.chunkKey()), Set.of(east, entering), Set.of(north)
                ), true, 6L
        );
        require(!stable.publish(), "an unchanged resident geometry authority must not republish its generation");

        SectionKey recovered = new SectionKey(3, 5, 0);
        Set<SectionKey> reconciledGeometry = Set.of(south, east, entering, recovered);
        Set<ChunkKey> reconciledWindow = Set.of(
                south.chunkKey(), east.chunkKey(), entering.chunkKey(), recovered.chunkKey()
        );
        RtStableSceneCoverage.Decision skippedRevision = coverage.observe(
                true, frame(16.0D, 80.0D, 0.0D), List.of(), residency(
                        6L, reconciledWindow, reconciledGeometry,
                        Set.of(recovered.chunkKey()), Set.of(), Set.of(recovered), Set.of()
                ), true, 7L
        );
        require(skippedRevision.publish(), "a skipped residency revision must reconcile from the full authority");
        require(skippedRevision.coverage().equals(List.of(south, east, entering, recovered)),
                "full reconciliation must recover membership not safely replayable as one delta");
        System.out.println("RtStableSceneCoverageSelfTest passed");
    }

    private static TerrainResidencySnapshot residency(
            long revision,
            Set<ChunkKey> residentChunks,
            Set<SectionKey> geometrySections,
            Set<ChunkKey> enteredChunks,
            Set<ChunkKey> retiredChunks,
            Set<SectionKey> enteredSections,
            Set<SectionKey> retiredSections
    ) {
        return new TerrainResidencySnapshot(
                revision,
                residentChunks,
                geometrySections,
                enteredChunks,
                retiredChunks,
                enteredSections,
                retiredSections
        );
    }

    private static RendererFrameState frame(double x, double y, double z) {
        return new RendererFrameState(1L, true, 2560, 1440, x, y, z, 15.0F, 180.0F,
                0.0F, 0.0F, -1.0F, 1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F,
                1.0F, 1.0F, 1.0F, 0.0F, -1.0F, 0.0F, false, true);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }
}
