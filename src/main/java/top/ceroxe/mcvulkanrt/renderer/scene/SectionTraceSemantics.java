package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Arrays;
import java.util.Objects;

/** Canonical, renderer-neutral derivations used by live and headless trace producers. */
public final class SectionTraceSemantics {
    private static final int VERTICES_PER_QUAD = 4;

    private SectionTraceSemantics() {
    }

    /**
     * Recovers the exact grayscale multiplier only when quantization leaves a
     * single possible answer. Ambiguous dark tints remain unavailable rather
     * than creating a plausible but false AO/shade fact.
     */
    public static int[] exactShadeFactors(int[] finalArgbColors, int tintArgb) {
        Objects.requireNonNull(finalArgbColors, "finalArgbColors");
        if (finalArgbColors.length != VERTICES_PER_QUAD) {
            throw new IllegalArgumentException("finalArgbColors must contain four vertices");
        }
        int[] factors = unknownValues(VERTICES_PER_QUAD);
        for (int vertex = 0; vertex < factors.length; vertex++) {
            if (finalArgbColors[vertex] == SectionRenderTrace.UNKNOWN) {
                continue;
            }
            int colorRgb = finalArgbColors[vertex] & 0x00ff_ffff;
            int uniqueFactor = SectionRenderTrace.UNKNOWN;
            for (int factor = 0; factor <= 255; factor++) {
                if ((scaleRgb(tintArgb, factor) & 0x00ff_ffff) != colorRgb) {
                    continue;
                }
                if (uniqueFactor != SectionRenderTrace.UNKNOWN) {
                    uniqueFactor = SectionRenderTrace.UNKNOWN;
                    break;
                }
                uniqueFactor = factor;
            }
            factors[vertex] = uniqueFactor;
        }
        return factors;
    }

    /** Extracts per-vertex height from the final emitted geometry. */
    public static int[] fluidHeights(int[] fixedPositions, int sourceBlockIndex) {
        Objects.requireNonNull(fixedPositions, "fixedPositions");
        if (fixedPositions.length != VERTICES_PER_QUAD * 3) {
            throw new IllegalArgumentException("fixedPositions must contain four xyz vertices");
        }
        if (sourceBlockIndex == SectionRenderTrace.UNKNOWN) {
            return unknownValues(VERTICES_PER_QUAD);
        }
        int blockY = sourceBlockIndex >>> 8;
        int[] heights = new int[VERTICES_PER_QUAD];
        for (int vertex = 0; vertex < heights.length; vertex++) {
            double localHeight = fixedPositions[vertex * 3 + 1]
                    / (double) SectionTriangleMesh.POSITION_SCALE - blockY;
            heights[vertex] = (int) Math.round(Math.max(0.0D, Math.min(1.0D, localHeight))
                    * SectionFace.FLUID_HEIGHT_SCALE);
        }
        return heights;
    }

    /** Returns the dominant geometric face without relying on renderer-specific metadata. */
    public static int faceDirection(int[] fixedPositions) {
        Objects.requireNonNull(fixedPositions, "fixedPositions");
        if (fixedPositions.length != VERTICES_PER_QUAD * 3) {
            throw new IllegalArgumentException("fixedPositions must contain four xyz vertices");
        }
        long ax = (long) fixedPositions[3] - fixedPositions[0];
        long ay = (long) fixedPositions[4] - fixedPositions[1];
        long az = (long) fixedPositions[5] - fixedPositions[2];
        long bx = (long) fixedPositions[6] - fixedPositions[0];
        long by = (long) fixedPositions[7] - fixedPositions[1];
        long bz = (long) fixedPositions[8] - fixedPositions[2];
        long nx = ay * bz - az * by;
        long ny = az * bx - ax * bz;
        long nz = ax * by - ay * bx;
        long absX = Math.abs(nx);
        long absY = Math.abs(ny);
        long absZ = Math.abs(nz);
        if ((absX | absY | absZ) == 0L) {
            return SectionRenderTrace.UNKNOWN;
        }
        int stepX = absX >= absY && absX >= absZ ? Long.signum(nx) : 0;
        int stepY = absY > absX && absY >= absZ ? Long.signum(ny) : 0;
        int stepZ = absZ > absX && absZ > absY ? Long.signum(nz) : 0;
        for (FaceDirection direction : FaceDirection.values()) {
            if (direction.stepX() == stepX && direction.stepY() == stepY && direction.stepZ() == stepZ) {
                return direction.ordinal();
            }
        }
        return SectionRenderTrace.UNKNOWN;
    }

    public static int[] unknownValues(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        int[] values = new int[count];
        Arrays.fill(values, SectionRenderTrace.UNKNOWN);
        return values;
    }

    private static int scaleRgb(int color, int factor) {
        int red = (color >>> 16 & 0xff) * factor / 255;
        int green = (color >>> 8 & 0xff) * factor / 255;
        int blue = (color & 0xff) * factor / 255;
        return color & 0xff00_0000 | red << 16 | green << 8 | blue;
    }
}
