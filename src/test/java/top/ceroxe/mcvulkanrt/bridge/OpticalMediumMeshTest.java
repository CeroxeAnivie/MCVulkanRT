package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.MeshAsset;

class OpticalMediumMeshTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void adjacentGlassFormsOneClosedTwoBlockVolume() {
        var glass = Blocks.GLASS.defaultBlockState();
        var mesh = only(capture(Map.of(p(5, 5, 5), glass, p(6, 5, 5), glass), 0));

        assertClosedVolume(mesh, 2);
        assertEquals(0, planeTriangles(mesh, 0, 6));
    }

    @Test void paneAndCubeShareOnlyTheOccupiedPatch() {
        var glass = Blocks.GLASS.defaultBlockState();
        var pane = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.WEST, true)
                .setValue(IronBarsBlock.EAST, true);
        var mesh = only(capture(Map.of(p(4, 4, 4), glass, p(5, 4, 4), pane), 0));

        assertClosedVolume(mesh, 1 + 2 / 16.0);
        assertEquals(4, planeTriangles(mesh, 0, 5));
        var separate = only(capture(Map.of(p(5, 4, 4), pane), 0));
        assertClosedVolume(separate, 2 / 16.0);
        assertEquals(2 / 16.0, axisExtent(separate, 2));
    }

    @Test void connectedPanesHaveNoInternalFaces() {
        var pane = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.WEST, true)
                .setValue(IronBarsBlock.EAST, true);
        var mesh = only(capture(Map.of(p(5, 5, 5), pane, p(6, 5, 5), pane), 0));

        assertClosedVolume(mesh, 2 * 2 / 16.0);
        assertEquals(0, planeTriangles(mesh, 0, 6));
    }

    @Test void sectionCapsCloseBothSidesOfAContinuousSolid() {
        var glass = Blocks.GLASS.defaultBlockState();
        var blocks = Map.of(p(-1, 2, 3), glass, p(0, 2, 3), glass);
        var left = only(capture(blocks, -1));
        var right = only(capture(blocks, 0));

        assertClosedVolume(left, 1);
        assertClosedVolume(right, 1);
        assertEquals(planeTriangles(left, 0, 16), planeTriangles(right, 0, 0));
        assertTrue(planeTriangles(left, 0, 16) > 0);
        assertTrue(left.contains(Math.nextDown(16f), 2.5f, 3.5f));
        assertFalse(left.contains(16, 2.5f, 3.5f));
        assertTrue(right.contains(0, 2.5f, 3.5f));
    }

    @Test void differentMediaRetainTheirOwnOutwardInterface() {
        var mesh = capture(Map.of(p(5, 5, 5), Blocks.GLASS.defaultBlockState(),
                p(6, 5, 5), Blocks.ICE.defaultBlockState()), 0);

        assertEquals(2, mesh.size());
        for (var medium : mesh) {
            assertClosedVolume(medium, 1);
            assertTrue(planeTriangles(medium, 0, 6) > 0);
        }
        assertNotEquals(mesh.get(0).medium().indexOfRefraction(), mesh.get(1).medium().indexOfRefraction());
    }

    @Test void paneSubdivisionDoesNotTessellateUnrelatedMedia() {
        var pane = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.WEST, true)
                .setValue(IronBarsBlock.EAST, true);
        var meshes = capture(Map.of(p(4, 4, 4), Blocks.ICE.defaultBlockState(), p(8, 8, 8), pane), 0);

        assertEquals(12, medium(meshes, "ice").triangleCount());
    }

    @Test void edgeAndCornerContactsStaySeparateClosedVolumes() {
        var glass = Blocks.GLASS.defaultBlockState();
        var edge = capture(Map.of(p(5, 5, 5), glass, p(6, 6, 5), glass), 0);
        var corner = capture(Map.of(p(5, 5, 5), glass, p(6, 6, 6), glass), 0);
        var joinedCellEdge = capture(Map.of(p(5, 5, 5), glass, p(6, 5, 5), glass, p(5, 6, 6), glass), 0);

        for (var mesh : List.of(only(edge), only(corner))) {
            assertTrue(asAsset(mesh).isClosedManifold());
            assertEquals(2, signedVolume(mesh), 1e-4);
            var raster=java.nio.FloatBuffer.allocate(mesh.rasterVertexCount()*3);
            mesh.writeRasterPositions(raster);
            for (float coordinate : raster.array()) assertEquals(Math.rint(coordinate), coordinate,
                    "A manifold repair must not move the coplanar raster face behind vanilla depth");
            var order=IntBuffer.allocate(mesh.rasterIndexCount());
            mesh.writeRasterIndices(order);
            assertEquals(order.capacity(),order.position());
            for(int index : order.array()) assertTrue(index>=0 && index<mesh.rasterVertexCount());
        }
        var joined = only(joinedCellEdge);
        assertTrue(asAsset(joined).isClosedManifold());
        assertEquals(3, signedVolume(joined), 1e-4);
    }

    @Test void disconnectedGlassUsesOnePublicationKeyWithoutLosingEitherVolume() {
        var glass = Blocks.GLASS.defaultBlockState();
        var mesh = only(capture(Map.of(p(1, 1, 1), glass, p(4, 4, 4), glass), 0));

        assertEquals("glass", mesh.profileId());
        assertEquals(24, mesh.triangleCount());
        assertClosedVolume(mesh, 2);
    }

    @Test void sameProfilePinchOnSectionBoundaryStaysClosed() {
        var glass = Blocks.GLASS.defaultBlockState();
        var mesh = only(capture(Map.of(p(15, 5, 5), glass, p(15, 6, 6), glass), 0));

        assertTrue(asAsset(mesh).isClosedManifold());
        assertEquals(4, planeTriangles(mesh, 0, 16));
        assertEquals(2, signedVolume(mesh), 1e-4);
    }

    @Test void allLocalGlassCornerOccupanciesStayClosed() {
        var glass = Blocks.GLASS.defaultBlockState();
        for (int mask = 1; mask < 256; mask++) {
            Map<BlockPos, BlockState> blocks = new HashMap<>();
            for (int i = 0; i < 8; i++) {
                if ((mask & (1 << i)) != 0) blocks.put(p(5 + (i & 1), 5 + (i >> 1 & 1), 5 + (i >> 2)), glass);
            }
            var mesh = only(capture(blocks, 0));
            assertTrue(asAsset(mesh).isClosedManifold(), "occupancy " + Integer.toBinaryString(mask));
            assertEquals(Integer.bitCount(mask), signedVolume(mesh), 2e-4);
        }
    }

    @Test void pinchedEdgeWithBothEndsReconnectedStaysClosed() {
        var glass = Blocks.GLASS.defaultBlockState();
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        for (int x = 5; x <= 6; x++) {
            for (int z = 5; z <= 6; z++) {
                blocks.put(p(x, 5, z), glass);
                blocks.put(p(x, 7, z), glass);
                if (x == z) blocks.put(p(x, 6, z), glass);
            }
        }
        var mesh = only(capture(blocks, 0));
        assertTrue(asAsset(mesh).isClosedManifold());
        assertEquals(10, signedVolume(mesh), 2e-4);
    }

    @Test void stainedBlockAndPaneShareAnAbsorbingProfile() {
        var redGlass = Blocks.STAINED_GLASS.red().defaultBlockState();
        var redPane = Blocks.STAINED_GLASS_PANE.red().defaultBlockState()
                .setValue(IronBarsBlock.WEST, true).setValue(IronBarsBlock.EAST, true);
        var mesh = only(capture(Map.of(p(4, 4, 4), redGlass, p(5, 4, 4), redPane), 0));
        var extinction = mesh.medium().absorption();

        assertEquals("stained_glass:red", mesh.profileId());
        assertTrue(extinction.red() < extinction.green());
        assertTrue(extinction.red() < extinction.blue());
        assertClosedVolume(mesh, 1 + 2 / 16.0);
    }

    @Test void waterUsesNativeGeometryAndWaterloggedPaneKeepsItsSolidOptics() {
        var dry = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.EAST, true);
        var wet = dry.setValue(IronBarsBlock.WATERLOGGED, true);
        var dryMesh = only(capture(Map.of(p(5, 5, 5), dry), 0));
        var wetMesh = only(capture(Map.of(p(5, 5, 5), wet, p(6, 5, 5), Blocks.WATER.defaultBlockState()), 0));
        assertArrayEquals(dryMesh.positions(), wetMesh.positions());
        assertArrayEquals(dryMesh.indices(), wetMesh.indices());
    }

    @Test void captureExcludesOpaqueAndUnmodelledMaterials() {
        assertTrue(capture(Map.of(p(1, 1, 1), Blocks.TINTED_GLASS.defaultBlockState(),
                p(2, 1, 1), Blocks.PACKED_ICE.defaultBlockState(), p(3, 1, 1), Blocks.BLUE_ICE.defaultBlockState(),
                p(4, 1, 1), Blocks.OAK_LEAVES.defaultBlockState(), p(5, 1, 1), Blocks.LAVA.defaultBlockState()), 0).isEmpty());
    }

    private static BlockPos p(int x, int y, int z) { return new BlockPos(x, y, z); }

    private static List<OpticalMediumMesh> capture(Map<BlockPos, BlockState> blocks, int sectionX) {
        return capture(blocks, sectionX, 0, 0);
    }

    private static List<OpticalMediumMesh> capture(Map<BlockPos, BlockState> blocks, int sectionX, int sectionY, int sectionZ) {
        var capture = new OpticalMediumGeometry.Capture(SectionPos.of(sectionX, sectionY, sectionZ));
        blocks.forEach((pos, state) -> { if (capture.captures(state)) capture.add(pos); });
        var air = Blocks.AIR.defaultBlockState();
        return capture.finish((x, y, z) -> blocks.getOrDefault(
                p(x + sectionX * 16, y + sectionY * 16, z + sectionZ * 16), air));
    }

    private static OpticalMediumMesh only(List<OpticalMediumMesh> meshes) {
        assertEquals(1, meshes.size());
        return meshes.getFirst();
    }

    private static OpticalMediumMesh medium(List<OpticalMediumMesh> meshes, String id) {
        return only(meshes.stream().filter(mesh -> mesh.profileId().equals(id)).toList());
    }

    private static double planeAreaX(OpticalMediumMesh mesh, float x) {
        var p = mesh.positionView();
        var indices = mesh.indexView();
        double area = 0;
        while (indices.hasRemaining()) {
            int a = indices.get() * 3, b = indices.get() * 3, c = indices.get() * 3;
            if (p.get(a) == x && p.get(b) == x && p.get(c) == x) {
                area += (p.get(b + 1) - p.get(a + 1)) * (p.get(c + 2) - p.get(a + 2))
                        - (p.get(b + 2) - p.get(a + 2)) * (p.get(c + 1) - p.get(a + 1));
            }
        }
        return area / 2;
    }

    private static void assertClosedVolume(OpticalMediumMesh mesh, double volume) {
        assertTrue(asAsset(mesh).isClosedManifold());
        assertEquals(volume, signedVolume(mesh), 1e-8);
    }

    private static double signedVolume(OpticalMediumMesh mesh) {
        var p = mesh.positionView();
        var indices = mesh.indexView();
        double volume = 0;
        while (indices.hasRemaining()) {
            int a = indices.get() * 3, b = indices.get() * 3, c = indices.get() * 3;
            volume += (double) p.get(a) * (p.get(b + 1) * p.get(c + 2) - p.get(b + 2) * p.get(c + 1))
                    + (double) p.get(a + 1) * (p.get(b + 2) * p.get(c) - p.get(b) * p.get(c + 2))
                    + (double) p.get(a + 2) * (p.get(b) * p.get(c + 1) - p.get(b + 1) * p.get(c));
        }
        return volume / 6;
    }

    private static String boundaryEdges(OpticalMediumMesh mesh) {
        var points = mesh.positionView();
        var indices = mesh.indexView();
        Map<String, Integer> edges = new HashMap<>();
        while (indices.hasRemaining()) {
            int a = indices.get(), b = indices.get(), c = indices.get();
            addEdge(edges, points, a, b);
            addEdge(edges, points, b, c);
            addEdge(edges, points, c, a);
        }
        return edges.entrySet().stream().filter(entry -> entry.getValue() != 2).limit(12).toList().toString();
    }

    private static void addEdge(Map<String, Integer> edges, java.nio.FloatBuffer points, int a, int b) {
        String first = points.get(a * 3) + "," + points.get(a * 3 + 1) + "," + points.get(a * 3 + 2);
        String second = points.get(b * 3) + "," + points.get(b * 3 + 1) + "," + points.get(b * 3 + 2);
        String key = first.compareTo(second) < 0 ? first + "|" + second : second + "|" + first;
        edges.merge(key, 1, Integer::sum);
    }

    private static int planeTriangles(OpticalMediumMesh mesh, int axis, float coordinate) {
        return planeTriangles(mesh, mesh.indexView(), axis, coordinate);
    }

    private static int planeTriangles(OpticalMediumMesh mesh, IntBuffer indices, int axis, float coordinate) {
        var p = mesh.positionView();
        int triangles = 0;
        while (indices.hasRemaining()) {
            float a = p.get(indices.get() * 3 + axis), b = p.get(indices.get() * 3 + axis), c = p.get(indices.get() * 3 + axis);
            if (a == coordinate && b == coordinate && c == coordinate) triangles++;
        }
        return triangles;
    }

    private static float axisExtent(OpticalMediumMesh mesh, int axis) {
        var p = mesh.positionView();
        float min = Float.POSITIVE_INFINITY, max = Float.NEGATIVE_INFINITY;
        for (int i = axis; i < p.limit(); i += 3) {
            min = Math.min(min, p.get(i)); max = Math.max(max, p.get(i));
        }
        return max - min;
    }

    private static MeshAsset asAsset(OpticalMediumMesh mesh) {
        return MeshAsset.triangles(1, mesh.positions(), mesh.indices(), 1);
    }
}
