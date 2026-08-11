package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.List;
import java.util.Objects;

/** Immutable bounded publication of every supported final world-feature triangle draw. */
public record RtPreparedGeometryFrame(
        long frameSequence,
        long resourceGeneration,
        double cameraX,
        double cameraY,
        double cameraZ,
        List<RtPreparedGeometryDraw> draws,
        int skippedNonTriangleDraws,
        long retainedBytes
) {
    public RtPreparedGeometryFrame {
        if (frameSequence <= 0L || resourceGeneration <= 0L
                || !Double.isFinite(cameraX) || !Double.isFinite(cameraY)
                || !Double.isFinite(cameraZ) || skippedNonTriangleDraws < 0
                || retainedBytes < 0L) {
            throw new IllegalArgumentException("prepared geometry frame identity is invalid");
        }
        draws = List.copyOf(Objects.requireNonNull(draws, "draws"));
        long exact = 0L;
        for (RtPreparedGeometryDraw draw : draws) {
            exact = Math.addExact(exact, Objects.requireNonNull(draw, "draw").retainedBytes());
            if (draw.material().resourceGeneration() != resourceGeneration) {
                throw new IllegalArgumentException("prepared draw resource generation diverged");
            }
        }
        if (exact != retainedBytes) {
            throw new IllegalArgumentException("prepared frame retained-byte ledger diverged");
        }
    }
}
