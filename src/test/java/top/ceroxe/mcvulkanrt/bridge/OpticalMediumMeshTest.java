package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.IntBuffer;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LiquidBlock;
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

    @Test void glassAndWaterKeepOppositelyWoundBoundaries() {
        var glass = Blocks.GLASS.defaultBlockState();
        var water = Blocks.WATER.defaultBlockState();
        for (int x : new int[]{5, 15}) {
            var blocks = Map.of(p(x, 5, 5), glass, p(x + 1, 5, 5), water);
            var left = medium(capture(blocks, 0), "glass");
            var right = medium(capture(blocks, x == 15 ? 1 : 0), "water");

            assertClosedVolume(left, 1);
            assertTrue(asAsset(right).isClosedManifold());
            assertTrue(signedVolume(right) > 0);
            assertEquals(1, planeAreaX(left, x + 1), 1e-7);
            assertTrue(planeAreaX(right, x == 15 ? 0 : x + 1) < 0);
        }
    }

    @Test void waterloggedPaneClipsWaterAndRetainsTheGlassThickness() {
        var pane = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.WEST, true)
                .setValue(IronBarsBlock.EAST, true).setValue(IronBarsBlock.WATERLOGGED, true);
        var water = Blocks.WATER.defaultBlockState();
        var blocks = Map.of(p(5, 15, 5), pane, p(5, 16, 5), water, p(6, 15, 5), water, p(6, 16, 5), water);
        var meshes = capture(blocks, 0);

        assertEquals(2, meshes.size());
        assertClosedVolume(medium(meshes, "glass"), 2 / 16.0);
        var wet = medium(meshes, "water");
        assertClosedVolume(wet, 2 - 2 / 16.0);
        // Only the pane's footprint separates water at the shared face.
        assertEquals(-2 / 16.0, planeAreaX(wet, 6), 1e-7);
        assertTrue(planeTriangles(wet, 1, 16) > 0);
    }

    @Test void waterloggedPaneAndFlowingWaterJoinAcrossASectionBoundary() {
        var pane = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.WEST, true)
                .setValue(IronBarsBlock.EAST, true).setValue(IronBarsBlock.WATERLOGGED, true);
        var flowing = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 4);
        var blocks = Map.of(p(15, 2, 3), pane, p(16, 2, 3), flowing);
        var left = medium(capture(blocks, 0), "water");
        var right = medium(capture(blocks, 1), "water");

        assertTrue(asAsset(left).isClosedManifold());
        assertTrue(asAsset(right).isClosedManifold());
        assertEquals(4, planeTriangles(left, 0, 16));
        assertEquals(2, planeTriangles(right, 0, 0));
        assertEquals(maxAtX(left, 16), maxAtX(right, 0));
        assertEquals(planeAreaX(right, 0) * (-7 / 8.0), planeAreaX(left, 16), 1e-6);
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

    @Test void waterSlopesWithIdenticalCrossSectionCaps() {
        var water = Blocks.WATER.defaultBlockState();
        var flowing = water.setValue(LiquidBlock.LEVEL, 4);
        var blocks = Map.of(p(15, 2, 3), water, p(16, 2, 3), flowing, p(17, 2, 3), flowing);
        var left = only(capture(blocks, 0));
        var right = only(capture(blocks, 1));

        assertEquals("water", left.profileId());
        assertTrue(asAsset(left).isClosedManifold());
        assertTrue(asAsset(right).isClosedManifold());
        assertEquals(2, planeTriangles(left, 0, 16));
        assertEquals(2, planeTriangles(right, 0, 0));
        assertEquals(0, planeTriangles(left, left.interfaceIndexView(), 0, 16));
        assertEquals(0, planeTriangles(right, right.interfaceIndexView(), 0, 0));
        assertEquals(0, planeTriangles(right, 0, 1));
        assertEquals(maxAtX(left, 16), maxAtX(right, 0));
        assertTrue(maxAtX(right, 2) < maxAtX(right, 0));
    }

    @Test void opaqueSeabedContactsDoNotCompositeButExposedWaterDoes() {
        var water = Blocks.WATER.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var mesh = only(capture(Map.of(p(5, 2, 5), water, p(4, 2, 5), stone, p(5, 1, 5), stone), 0));

        assertTrue(asAsset(mesh).isClosedManifold());
        assertEquals(2, planeTriangles(mesh, 0, 5));
        assertEquals(2, planeTriangles(mesh, 1, 2));
        assertEquals(0, planeTriangles(mesh, mesh.interfaceIndexView(), 0, 5));
        assertEquals(0, planeTriangles(mesh, mesh.interfaceIndexView(), 1, 2));
        assertEquals(2, planeTriangles(mesh, mesh.interfaceIndexView(), 0, 6));
        assertEquals(8, mesh.interfaceTriangleCount());
    }

    @Test void slabHidesOnlyACompletelyCoveredWaterFace() {
        var water = Blocks.WATER.defaultBlockState();
        var shallow = water.setValue(LiquidBlock.LEVEL, 7);
        var slab = Blocks.STONE_SLAB.defaultBlockState();
        var source = only(capture(Map.of(p(5, 2, 5), water, p(4, 2, 5), slab), 0));
        var flow = only(capture(Map.of(p(5, 2, 5), shallow, p(4, 2, 5), slab), 0));

        assertEquals(2, planeTriangles(source, source.interfaceIndexView(), 0, 5));
        assertTrue(asAsset(flow).isClosedManifold());
        assertEquals(2, planeTriangles(flow, 0, 5));
        assertEquals(0, planeTriangles(flow, flow.interfaceIndexView(), 0, 5));
    }

    @Test void splittingAPinchedWaterEdgeDoesNotExposeItsSeabedContacts() {
        var water = Blocks.WATER.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        for (int x = 5; x <= 6; x++) {
            for (int z = 5; z <= 6; z++) {
                blocks.put(p(x, 5, z), water);
                blocks.put(p(x, 6, z), x == z ? water : stone);
                blocks.put(p(x, 7, z), water);
            }
        }
        var mesh = only(capture(blocks, 0));
        assertTrue(asAsset(mesh).isClosedManifold());
        assertTrue(referencesPinchMidpoint(mesh, mesh.indexView()));
        assertFalse(referencesPinchMidpoint(mesh, mesh.interfaceIndexView()));
    }

    private static boolean referencesPinchMidpoint(OpticalMediumMesh mesh, IntBuffer indices) {
        var p = mesh.positionView();
        while (indices.hasRemaining()) {
            int i = indices.get() * 3;
            if (Math.abs(p.get(i) - 6) < 1e-4 && p.get(i + 1) == 6.5f && Math.abs(p.get(i + 2) - 6) < 1e-4)
                return true;
        }
        return false;
    }

    @Test void varyingWaterHeightsRemainOneClosedMesh() {
        var source = Blocks.WATER.defaultBlockState();
        var flowing = source.setValue(LiquidBlock.LEVEL, 4);
        var blocks = Map.of(p(5, 2, 5), source, p(6, 2, 5), flowing, p(5, 2, 6), flowing);
        var mesh = only(capture(blocks, 0));
        assertTrue(asAsset(mesh).isClosedManifold());
        assertTrue(mesh.contains(5.25f, 2.01f, 5.25f));
        assertFalse(mesh.contains(5.25f, 2.99f, 5.25f));
    }

    @Test void captureExcludesOpaqueAndUnmodelledMaterials() {
        assertTrue(capture(Map.of(p(1, 1, 1), Blocks.TINTED_GLASS.defaultBlockState(),
                p(2, 1, 1), Blocks.PACKED_ICE.defaultBlockState(), p(3, 1, 1), Blocks.BLUE_ICE.defaultBlockState(),
                p(4, 1, 1), Blocks.OAK_LEAVES.defaultBlockState(), p(5, 1, 1), Blocks.LAVA.defaultBlockState()), 0).isEmpty());
    }

    private static BlockPos p(int x, int y, int z) { return new BlockPos(x, y, z); }

    private static List<OpticalMediumMesh> capture(Map<BlockPos, BlockState> blocks, int sectionX) {
        var capture = new OpticalMediumGeometry.Capture(SectionPos.of(sectionX, 0, 0));
        blocks.forEach((pos, state) -> { if (capture.captures(state)) capture.add(pos); });
        var air = Blocks.AIR.defaultBlockState();
        return capture.finish((x, y, z) -> blocks.getOrDefault(p(x + sectionX * 16, y, z), air));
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

    private static float maxAtX(OpticalMediumMesh mesh, float x) {
        var p = mesh.positionView();
        float max = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < p.limit(); i += 3) if (p.get(i) == x) max = Math.max(max, p.get(i + 1));
        return max;
    }

    private static MeshAsset asAsset(OpticalMediumMesh mesh) {
        return MeshAsset.triangles(1, mesh.positions(), mesh.indices(), 1);
    }
}
