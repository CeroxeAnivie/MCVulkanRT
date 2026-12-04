package top.ceroxe.mcvulkanrt.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainFaceRangesTest {
    private static final float[] POSITIVE_Z = {0, 0, 3, 1, 0, 3, 1, 1, 3, 0, 1, 3};
    private static final float[] NEGATIVE_Z = {0, 0, 3, 0, 1, 3, 1, 1, 3, 1, 0, 3};
    private static final float[] WARPED = {0, 0, 3, 1, 0, 3, 1, 1, 3, 0, 1, 4};

    @Test void trimsBothEndsWithoutReorderingVisibleVertices() {
        var ranges = TerrainFaceRanges.capture(concat(new float[][] {POSITIVE_Z, WARPED, POSITIVE_Z}));
        var selection = new TerrainFaceRanges.Selection();
        assertTrue(ranges.select(0, 0, 2, selection));
        assertEquals(1, selection.first);
        assertEquals(1, selection.firstCount);
        assertEquals(0, selection.secondCount);
        assertFalse(ranges.select(0, 0, 3, selection));
        assertFalse(ranges.select(0, 0, 4, selection));
    }

    @Test void skipsAnInteriorRunWithOneAdditionalDraw() {
        var faces = new float[34][];
        java.util.Arrays.fill(faces, POSITIVE_Z);
        faces[0] = faces[33] = NEGATIVE_Z;
        var ranges = TerrainFaceRanges.capture(concat(faces));
        var selection = new TerrainFaceRanges.Selection();
        assertTrue(ranges.select(0, 0, 2, selection));
        assertEquals(0, selection.first);
        assertEquals(1, selection.firstCount);
        assertEquals(33, selection.second);
        assertEquals(1, selection.secondCount);
    }

    @Test void canSkipAnEntireLayer() {
        var ranges = TerrainFaceRanges.capture(POSITIVE_Z);
        var selection = new TerrainFaceRanges.Selection();
        assertTrue(ranges.select(0, 0, 0, selection));
        assertEquals(0, selection.firstCount);
        assertEquals(0, selection.secondCount);
        assertNull(TerrainFaceRanges.capture(WARPED));
    }

    private static float[] concat(float[][] quads) {
        var positions = new float[quads.length * 12];
        for (int i = 0; i < quads.length; i++) System.arraycopy(quads[i], 0, positions, i * 12, 12);
        return positions;
    }
}
