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

        Set<ChunkKey> localWindow = Set.of(north.chunkKey(), east.chunkKey(), south.chunkKey());
        RtStableSceneCoverage.Decision initial = coverage.observe(true, camera, List.of(north), Set.of(north), localWindow, 0L, 1L);
        require(initial.publish() && !initial.resetGeneration(), "first resident discovery must establish persistent ownership");
        require(initial.coverage().equals(List.of(north)), "initial coverage must retain raster source");

        RtStableSceneCoverage.Decision turn = coverage.observe(true, camera, List.of(east), Set.of(north, east), localWindow, 0L, 2L);
        require(turn.publish(), "a turn may discover another resident section");
        require(turn.coverage().equals(List.of(north, east)), "turn discovery must retain the north persistent slot");

        RtStableSceneCoverage.Decision southTurn = coverage.observe(true, camera, List.of(south), Set.of(north, east, south), localWindow, 0L, 3L);
        require(southTurn.publish(), "another resident frustum may discover its section");
        require(southTurn.coverage().equals(List.of(north, south, east)), "frustum changes must only grow owner coverage");

        RtStableSceneCoverage.Decision stableTurn = coverage.observe(true, camera, List.of(east), Set.of(north, east, south), localWindow, 0L, 4L);
        require(!stableTurn.publish(), "a yaw-only frustum change must not retire RT slots");

        RtStableSceneCoverage.Decision move = coverage.observe(
                true,
                frame(16.0D, 80.0D, 0.0D),
                List.of(east),
                Set.of(east),
                Set.of(east.chunkKey()),
                1L,
                5L
        );
        require(move.publish() && !move.resetGeneration(), "owner-window exit must update slots incrementally");
        require(move.coverage().equals(List.of(east)), "only a real resident-window exit may retire north and south");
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
