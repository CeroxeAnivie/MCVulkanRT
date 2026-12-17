package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.MeshAsset;

class WaterMediumGeometryTest {
    @Test void vanillaSlopeIsTheClosedMediumTop() {
        WaterMediumGeometry.beginSection();
        WaterMediumGeometry.waterCell(4,2,5,1);
        WaterMediumGeometry.cornerHeights(4,2,5,.5f,.5f,.875f,.875f);
        WaterMediumGeometry.rasterFace(4,5,4,6,5,6);
        var mesh = WaterMediumGeometry.finishSection();
        assertClosed(mesh);
        assertEquals(6, mesh.rasterIndexCount());
        assertTrue(mesh.contains(4.25f, 2.50f, 5.5f));
        assertFalse(mesh.contains(4.25f, 2.65f, 5.5f));
        assertTrue(mesh.contains(4.75f, 2.65f, 5.5f));
    }

    @Test void occludedTopClosesTheMediumWithoutDrawingOverVanilla() {
        var source = new WaterMediumGeometry();
        source.occupy(4, 2, 5);
        source.slopedTop(4, 2, 5, .5f, .5f, .875f, .875f);
        var mesh = source.mesh();
        assertClosed(mesh);
        assertEquals(0, mesh.rasterIndexCount());
        assertTrue(mesh.contains(4.75f, 2.65f, 5.5f));
    }

    @Test void fluidStateHeightRemainsTheFallbackWhenVanillaEmitsNoCornerCapture() {
        var source = new WaterMediumGeometry();
        source.occupy(4, 2, 5, .5f);
        var mesh = source.mesh();
        assertClosed(mesh);
        float[] positions = mesh.positions();
        for (int vertex = 0; vertex < 4; vertex++) assertEquals(2.5f, positions[vertex * 3 + 1]);
        assertFalse(mesh.contains(4.5f, 2.75f, 5.5f));
        assertTrue(mesh.contains(4.5f, 2.25f, 5.5f));
    }

    @Test void connectedFlowingCellsFillToTheNextCellBottom() {
        var source = new WaterMediumGeometry();
        source.occupy(4, 2, 5, .888916f);
        source.occupy(4, 3, 5, .888916f);
        var mesh = source.mesh();
        assertClosed(mesh);
        assertTrue(mesh.contains(4.5f, 2.95f, 5.5f));
        assertTrue(mesh.contains(4.5f, 3.5f, 5.5f));
        assertFalse(mesh.contains(4.5f, 3.90f, 5.5f));
    }

    @Test void adjacentCellsWeldCornersAndDoNotEmitInternalFaces() {
        var source = new WaterMediumGeometry();
        source.occupy(3, 2, 5);
        source.occupy(4, 2, 5);
        source.slopedTop(3, 2, 5, .5f, .5f, .75f, .75f);
        source.slopedTop(4, 2, 5, Math.nextUp(.75f), .75f, .875f, .875f);
        var mesh = source.mesh();
        assertClosed(mesh);
        assertEquals(20, mesh.triangleCount());
        assertTrue(capTriangles(mesh, 4).isEmpty());
    }

    @Test void sectionCapsMatchTriangleForTriangleAtSlopedEdge() {
        var west = new WaterMediumGeometry();
        var east = new WaterMediumGeometry();
        west.occupy(15, 2, 5);
        east.occupy(0, 2, 5);
        west.slopedTop(15, 2, 5, .5f, .5f, .875f, .75f);
        east.slopedTop(0, 2, 5, .75f, .875f, 1, 1);
        var left = west.mesh();
        var right = east.mesh();
        assertClosed(left);
        assertClosed(right);
        var leftCap = capTriangles(left, 16);
        assertEquals(2, leftCap.size());
        assertEquals(leftCap, capTriangles(right, 0));
        assertTrue(left.contains(Math.nextDown(16f), 2.7f, 5.5f));
        assertFalse(left.contains(16, 2.7f, 5.5f));
        assertTrue(right.contains(0, 2.7f, 5.5f));
    }

    @Test void isolatedAndInteriorTessellationsDoNotEscapeACompile() {
        WaterMediumGeometry.beginSection();
        WaterMediumGeometry.waterCell(2, 2, 2, 1f);
        WaterMediumGeometry.waterCell(2, 3, 2, 1f);
        var mesh = WaterMediumGeometry.finishSection();
        assertClosed(mesh);
        assertEquals(20, mesh.triangleCount());
        WaterMediumGeometry.waterCell(3, 3, 3, 1f); // Fallback raster replay is outside a capture.
        WaterMediumGeometry.cornerHeights(3, 3, 3, .5f, .5f, .5f, .5f);
        WaterMediumGeometry.rasterFace(3,3,3,4,4,4);
        WaterMediumGeometry.beginSection();
        assertNull(WaterMediumGeometry.finishSection());
    }

    @Test void exposedWallsAndUndersideDrawOnceWithoutMovingTheClosedBoundary() {
        WaterMediumGeometry.beginSection();
        WaterMediumGeometry.waterCell(3,2,4,1);
        WaterMediumGeometry.rasterFace(3,4,4,4,4,5); // bottom
        WaterMediumGeometry.rasterFace(3,4.001f,4,4.001f,4,4.001f); // north
        WaterMediumGeometry.rasterFace(4,4.999f,3,4.999f,3,4.999f); // south
        WaterMediumGeometry.rasterFace(3.001f,5,3.001f,4,3.001f,4); // west
        WaterMediumGeometry.rasterFace(3.999f,4,3.999f,5,3.999f,5); // east
        var mesh=WaterMediumGeometry.finishSection();
        assertClosed(mesh);
        assertEquals(12,mesh.triangleCount());assertEquals(30,mesh.rasterIndexCount());assertEquals(0,mesh.waterTopVertices());
        var raster=java.nio.FloatBuffer.allocate(60);mesh.writeRasterPositions(raster);
        var physical=mesh.positionView();
        // Inset on the actual face's axis: down, north, south, west, east.
        int[] axes={1,2,2,0,0};float[] offsets={.001f,.001f,-.001f,.001f,-.001f};
        for(int q=0;q<5;q++)for(int v=0;v<4;v++){
            int i=q*12+3*v+axes[q];assertEquals(physical.get(i)+offsets[q],raster.get(i),1e-6f);
        }
        assertTrue(mesh.contains(3.0005f,2.5f,4.5f)); // RT side did not move
    }

    @Test void reusedWorkerScratchPublishesIndependentExactMeshes() {
        // Two different shapes on the same compile worker, with a dry section in between.
        var first = compilePatch(16, 16);
        assertClosed(first);
        assertEquals(1152, first.triangleCount());
        var positions = first.positions();
        var indices = first.indices();
        var raster = FloatBuffer.allocate(first.rasterVertexCount() * 5);
        first.writeInterfaceVertices(raster);

        WaterMediumGeometry.beginSection();
        assertNull(WaterMediumGeometry.finishSection());
        var small = compilePatch(1, 2);
        var replay = compilePatch(16, 16);
        assertClosed(small);
        assertTrue(first.sameBoundary(replay));
        assertArrayEquals(positions, first.positions());
        assertArrayEquals(indices, first.indices());
        var afterReuse = FloatBuffer.allocate(first.rasterVertexCount() * 5);
        first.writeInterfaceVertices(afterReuse);
        assertArrayEquals(raster.array(), afterReuse.array());
        assertFalse(small.contains(9.5f, 2.25f, 9.5f));
        assertTrue(first.contains(9.5f, 2.25f, 9.5f));
    }

    private static OpticalMediumMesh compilePatch(int width, int length) {
        WaterMediumGeometry.beginSection();
        for (int z = 0; z < length; z++) for (int x = 0; x < width; x++) {
            WaterMediumGeometry.waterCell(x, 2, z, .75f);
            WaterMediumGeometry.rasterFace(x, z, x, z + 1, x + 1, z + 1);
            if (z == 0) WaterMediumGeometry.rasterFace(x, z, x + 1, z, x + 1, z);
        }
        return WaterMediumGeometry.finishSection();
    }

    private static void assertClosed(OpticalMediumMesh mesh) {
        assertTrue(MeshAsset.builder(1, mesh.positions(), mesh.indices(), new long[mesh.triangleCount()])
                .build().isClosedManifold());
    }

    private static List<String> capTriangles(OpticalMediumMesh mesh, float plane) {
        var vertices = mesh.positions();
        var indices = mesh.indices();
        var triangles = new ArrayList<String>();
        for (int i = 0; i < indices.length; i += 3) {
            int a = 3 * indices[i], b = 3 * indices[i + 1], c = 3 * indices[i + 2];
            if (vertices[a] != plane || vertices[b] != plane || vertices[c] != plane) continue;
            var points = new ArrayList<String>(3);
            for (int p : new int[]{a, b, c}) points.add(vertices[p + 1] + "," + vertices[p + 2]);
            Collections.sort(points);
            triangles.add(String.join(";", points));
        }
        Collections.sort(triangles);
        return triangles;
    }
}
