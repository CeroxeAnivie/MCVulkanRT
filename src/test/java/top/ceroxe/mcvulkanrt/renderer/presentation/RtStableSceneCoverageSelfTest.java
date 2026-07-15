package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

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

        Set<ChunkKey> localWindow = Set.of(north.chunkKey(), east.chunkKey(), south.chunkKey());
        RtStableSceneCoverage.Decision initial = coverage.observe(true, camera, List.of(north), Set.of(north), localWindow, 0L, 1L);
        require(initial.publish() && !initial.resetGeneration(), "first resident discovery must establish persistent ownership");
        require(initial.coverage().equals(List.of(north)), "initial coverage must retain raster source");

        RtStableSceneCoverage.Decision turn = coverage.observe(
                true, camera, List.of(north, east), Set.of(north, east), localWindow, 1L, 2L
        );
        require(turn.publish(), "resident geometry authority may discover another section");
        require(turn.coverage().equals(List.of(north, east)), "resident geometry authority must retain both slots");

        RtStableSceneCoverage.Decision southTurn = coverage.observe(
                true, camera, List.of(north, south, east), Set.of(north, east, south), localWindow, 2L, 3L
        );
        require(southTurn.publish(), "resident geometry authority may discover another column");
        require(southTurn.coverage().equals(List.of(north, south, east)), "all resident geometry must own stable slots");

        RtStableSceneCoverage.Decision airRemoval = coverage.observe(
                true, camera, List.of(north, south), Set.of(north, east, south), localWindow, 3L, 4L
        );
        require(airRemoval.publish(), "live geometry removal must retire a stable slot inside the resident window");
        require(airRemoval.coverage().equals(List.of(north, south)),
                "a stale source must not re-admit a section that live chunk state now classifies as air");

        Set<ChunkKey> movedWindow = Set.of(south.chunkKey(), east.chunkKey(), entering.chunkKey());
        RtStableSceneCoverage.Decision move = coverage.observe(
                true,
                frame(16.0D, 80.0D, 0.0D),
                List.of(south, east, entering),
                Set.of(south, east),
                movedWindow,
                4L,
                5L
        );
        require(move.publish() && !move.resetGeneration(), "owner-window movement must update slots incrementally");
        require(move.coverage().equals(List.of(south, east, entering)),
                "movement must retire departed geometry and admit entering geometry before its source is ready");

        RtStableSceneCoverage.Decision stable = coverage.observe(
                true, frame(16.0D, 80.0D, 0.0D), List.of(south, east, entering),
                Set.of(south, east, entering), movedWindow, 4L, 6L
        );
        require(!stable.publish(), "an unchanged resident geometry authority must not republish its generation");
        System.out.println("RtStableSceneCoverageSelfTest passed");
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
}
