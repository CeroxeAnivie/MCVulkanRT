package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.Medium;

class OpticalMediumContainmentTest {
    private static final int[] BOX_FACES = {
        0, 4, 5, 0, 5, 1, 2, 3, 7, 2, 7, 6, 0, 2, 6, 0, 6, 4,
        1, 5, 7, 1, 7, 3, 4, 6, 7, 4, 7, 5, 0, 1, 3, 0, 3, 2
    };
    private static final int[] TETRAHEDRON_FACES = {0, 2, 1, 0, 1, 3, 0, 3, 2, 1, 2, 3};

    @Test void surfaceOwnershipIsHalfOpenIncludingVerticesAndSharedDiagonals() {
        var positions = box(0, 0, 0);
        var indices = BOX_FACES.clone();
        var mesh = new OpticalMediumMesh("box", Medium.vacuum(), positions, indices);
        Arrays.fill(positions, 10);
        Arrays.fill(indices, 0);

        assertTrue(mesh.contains(0, 0, 0));
        assertTrue(mesh.contains(.5f, 0, .5f));
        assertTrue(mesh.contains(.5f, .5f, .5f));
        assertTrue(mesh.contains(.5f, Math.nextDown(1f), .5f));
        assertFalse(mesh.contains(.5f, 1, .5f));
        assertFalse(mesh.contains(1, .5f, .5f));
        assertFalse(mesh.contains(.5f, .5f, 1));
        assertFalse(mesh.contains(-Float.MIN_VALUE, .5f, .5f));
        assertFalse(mesh.contains(.5f, Float.NaN, .5f));
        assertFalse(mesh.contains(.5f, .5f, Float.POSITIVE_INFINITY));
    }

    @Test void obliqueFacesClassifyBothSidesOfExactAndNearExactHits() {
        var roof = new OpticalMediumMesh("roof", Medium.vacuum(),
                new float[]{0,0,0, 1,0,0, 0,1,0, 0,0,1}, TETRAHEDRON_FACES);
        assertTrue(roof.contains(.25f, Math.nextDown(.5f), .25f));
        assertFalse(roof.contains(.25f, .5f, .25f));
        assertFalse(roof.contains(.25f, Math.nextUp(.5f), .25f));

        // On the second tetrahedron x + y - z = 1. A subnormal displacement still changes the side.
        var risingRoof = new OpticalMediumMesh("rising", Medium.vacuum(),
                new float[]{0,0,0, 1,0,0, 0,1,0, 1,1,1}, TETRAHEDRON_FACES);
        assertFalse(risingRoof.contains(.5f, .5f, 0));
        assertTrue(risingRoof.contains(.5f, .5f, Float.MIN_VALUE));
        assertFalse(risingRoof.contains(Float.MIN_VALUE, .5f, 2 * Float.MIN_VALUE));
        assertTrue(risingRoof.contains(2 * Float.MIN_VALUE, .5f, Float.MIN_VALUE));
    }

    @Test void indexedColumnsKeepGapsAndCancelCompletePairsAboveTheQuery() {
        int boxes = 16;
        float[] positions = new float[boxes * 24];
        int[] indices = new int[boxes * BOX_FACES.length];
        int n = 0;
        int[] columns = {1, 5, 9, 15};
        for (int y = 0; y <= 2; y += 2) {
            for (int z = 1; z <= 15; z += 14) {
                for (int x : columns) {
                    System.arraycopy(box(x, y, z), 0, positions, n * 24, 24);
                    for (int i = 0; i < BOX_FACES.length; i++) indices[n * BOX_FACES.length + i] = n * 8 + BOX_FACES[i];
                    n++;
                }
            }
        }
        var mesh = new OpticalMediumMesh("columns", Medium.vacuum(), positions, indices);
        assertTrue(mesh.contains(1.5f, .5f, 1.5f));
        assertTrue(mesh.contains(15, 2, 15));
        assertTrue(mesh.contains(Math.nextDown(16f), 2.5f, Math.nextDown(16f)));
        assertFalse(mesh.contains(16, 2.5f, 15.5f));
        assertFalse(mesh.contains(1.5f, 1.5f, 1.5f));
        assertFalse(mesh.contains(2, .5f, 1.5f));
        assertFalse(mesh.contains(8, .5f, 8));
    }

    @Test void emptyGeometryNeverContainsUnreferencedVertices() {
        var mesh = new OpticalMediumMesh("empty", Medium.vacuum(), box(0, 0, 0), new int[0]);
        assertFalse(mesh.contains(.5f, .5f, .5f));
    }

    private static float[] box(int x, int y, int z) {
        return new float[]{x,y,z, x+1,y,z, x,y,z+1, x+1,y,z+1,
                x,y+1,z, x+1,y+1,z, x,y+1,z+1, x+1,y+1,z+1};
    }
}
