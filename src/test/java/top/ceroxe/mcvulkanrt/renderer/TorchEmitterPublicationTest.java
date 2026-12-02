package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.OpticalTriangleEmitter;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.Rgb;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import static org.junit.jupiter.api.Assertions.*;

class TorchEmitterPublicationTest {
    private static final Identifier TORCH = Identifier.withDefaultNamespace("block/torch");
    private static final Rgb WHITE = new Rgb(.75f, .75f, .75f);
    private static final double FLAME_AREA = 5.0 / 64;
    // FaceInfo's outward order, down/up/north/south/west/east.
    private static final int[][] FACES = {{4, 0, 1, 5}, {2, 6, 7, 3}, {3, 1, 0, 2}, {6, 4, 5, 7}, {2, 0, 4, 6}, {7, 5, 1, 3}};

    @Test void standingAndFourWallOrientationsPreserveAreaWorldPositionAndOutwardWinding() throws Exception {
        try (var atlas = new AtlasReader()) {
            stage(atlas, 16, sprite(16, -1));
            for (int facing = -1; facing < 4; facing++) {
                var mesh = model(facing, facing == -1, false);
                var location = mesh.section(-29_999_984, -32, 29_999_984, 1).location();
                var triangles = TorchEmitterGeometry.emit(TorchEmitterGeometry.capture(mesh, atlas), atlas.torchPatches(), location);
                assertFalse(triangles.isEmpty());
                assertEquals(FLAME_AREA, area(triangles), 2e-7);
                var center = point(facing, 8, 9, 8);
                for (var e : triangles) {
                    for (var p : List.of(local(e, location, 0, 0), local(e, location, 1, 0), local(e, location, 0, 1))) {
                        var authored = point(facing, p);
                        assertTrue(authored[0] >= 7 - 2e-6 && authored[0] <= 9 + 2e-6);
                        assertTrue(authored[1] >= 8 - 2e-6 && authored[1] <= 10 + 2e-6, "handle or bottom emitted");
                        assertTrue(authored[2] >= 7 - 2e-6 && authored[2] <= 9 + 2e-6);
                    }
                    var normal = cross(e);
                    var p = local(e, location, 1.0 / 3, 1.0 / 3);
                    assertTrue(normal[0] * (p[0] - center[0]) + normal[1] * (p[1] - center[1]) + normal[2] * (p[2] - center[2]) > 0);
                    assertEquals(WHITE, e.radiance());
                    assertEquals(16f, e.reach());
                    assertTrue(e.mediumInstanceIds().isEmpty());
                }
            }
        }
    }

    @Test void resourcePackPatchesUseLinearColorAndMatchRayAlphaWithoutUpscaleCost() throws Exception {
        try (var atlas = new AtlasReader()) {
            byte[] sprite = sprite(32, 0);
            texel(sprite, 32, 7, 6, 0x00ffffff); // Hidden RGB.
            texel(sprite, 32, 8, 6, 0x1900ff00); // 25/255 is below the ray-material cutoff.
            texel(sprite, 32, 7, 7, 0x8080ff00);
            texel(sprite, 32, 8, 7, 0xffff0000);
            var tile = stage(atlas, 32, sprite);
            assertEquals(3, atlas.torchPatches().size());
            var mesh = model(-1, false, true);
            var section = mesh.section(16, -16, -32, 1);
            var scene = new RetainedTerrainScene();
            var frame = new TerrainFrame(1, true, List.of(section));
            AtlasTestAccess.selectTerrain(atlas, frame);
            var transaction = SceneTransaction.builder(1);
            assertTrue(atlas.publish(transaction));
            scene.synchronize(frame, atlas, transaction);
            var updates = transaction.build().upserts();
            var material = updates.materials().getFirst();
            assertEquals(MaterialAsset.BlendMode.MASKED, material.blendMode());
            assertEquals(tile.id, material.id());
            assertEquals(tile.id, updates.meshes().getFirst().triangleMaterialIds().get(0));
            var triangles = scene.opticalTriangleEmitters(atlas);
            assertEquals(FLAME_AREA / 2, area(triangles), 1e-8);
            // Both covered texels contain blue. Separate them by the green channel.
            var pureBlue = triangles.stream().filter(e -> e.radiance().green() == 0).toList();
            var greenBlue = triangles.stream().filter(e -> e.radiance().green() > 0).toList();
            assertEquals(FLAME_AREA / 4, area(pureBlue), 1e-8);
            assertEquals(FLAME_AREA / 4, area(greenBlue), 1e-8);
            for (var e : pureBlue) assertEquals(new Rgb(0, 0, .75f), e.radiance());
            for (var e : greenBlue) {
                assertEquals(0f, e.radiance().red());
                assertEquals(.75f, e.radiance().green());
                assertEquals(.1618954f, e.radiance().blue(), 1e-7f);
            }
        }
    }

    @Test void maskedFacesClipInterpolatedVertexAlphaBeforePublishing() throws Exception {
        try (var atlas = new AtlasReader()) {
            stage(atlas, 16, sprite(16, 0x80ffffff));
            var mesh = maskedQuadWithAlphaRamp();
            var faces = TorchEmitterGeometry.capture(mesh, atlas);
            var triangles = TorchEmitterGeometry.emit(faces, atlas.torchPatches(), mesh.section(0, 0, 0, 1).location());
            double firstCoveredX = .1f / (128f / 255f);
            assertEquals(1 - firstCoveredX, area(triangles), 1e-7);
            assertEquals(firstCoveredX, triangles.stream().mapToDouble(OpticalTriangleEmitter::x).min().orElseThrow(), 1e-7);
        }
    }

    @Test void editsAndAtlasReloadReplaceBatchesWhileUnchangedFramesReuseTheSnapshot() throws Exception {
        try (var atlas = new AtlasReader()) {
            byte[] sprite = sprite(16, -1);
            var tile = stage(atlas, 16, sprite);
            var scene = new RetainedTerrainScene();
            var owner = new Object();
            var torch = model(-1, true, false);
            var a = torch.section(-16, 0, 0, 1);
            var b = torch.section(16, 0, 0, 1);
            var one = delta(1, owner, List.of(a), List.of(a), List.of());
            scene.synchronize(one, atlas, SceneTransaction.builder(1));
            var first = scene.opticalTriangleEmitters(atlas);
            assertEquals(FLAME_AREA, area(first), 1e-8);
            scene.synchronize(one, atlas, SceneTransaction.builder(2));
            assertSame(first, scene.opticalTriangleEmitters(atlas));
            var faded = torch.section(-16, 0, 0, .25f);
            scene.synchronize(delta(2, owner, List.of(faded), List.of(faded), List.of()), atlas, SceneTransaction.builder(2));
            assertSame(first, scene.opticalTriangleEmitters(atlas));

            // The solid slot is eligible for native instance reuse, but the emitter must move in world space.
            scene.synchronize(delta(3, owner, List.of(b), List.of(b), List.of(a.location())), atlas, SceneTransaction.builder(3));
            var moved = scene.opticalTriangleEmitters(atlas);
            assertEquals(first.size(), moved.size());
            assertEquals(32, moved.getFirst().x() - first.getFirst().x(), 0);
            texel(sprite, 16, 7, 8, 0xffffffff);
            AtlasTestAccess.stagePixels(tile, sprite);
            assertSame(moved, scene.opticalTriangleEmitters(atlas), "handle-only edits must not change the snapshot");
            texel(sprite, 16, 7, 6, 0x00ffffff);
            AtlasTestAccess.stagePixels(tile, sprite);
            assertEquals(FLAME_AREA * .75, area(scene.opticalTriangleEmitters(atlas)), 1e-8);

            atlas.close();
            scene.reset();
            assertTrue(scene.opticalTriangleEmitters(atlas).isEmpty());
            stage(atlas, 16, sprite(16, 0xffff0000));
            scene.synchronize(delta(4, owner, List.of(b), List.of(), List.of()), atlas, SceneTransaction.builder(4).resetScene());
            var reloaded = scene.opticalTriangleEmitters(atlas);
            assertEquals(FLAME_AREA, area(reloaded), 1e-8);
            assertEquals(new Rgb(0, 0, .75f), reloaded.getFirst().radiance());
            var request = request(reloaded);
            assertSame(reloaded, request.toBuilder().minimumSceneRevision(4).build().opticalTriangleEmitters());

            var stone = TerrainAttributePublicationTest.quad(ChunkSectionLayer.SOLID,
                    new float[]{0,0,0, 1,0,0, 1,1,0, 0,1,0}, .75f, .5f).section(16, 0, 0, 1);
            scene.synchronize(delta(5, owner, List.of(stone), List.of(stone), List.of()), atlas, SceneTransaction.builder(5));
            assertTrue(scene.opticalTriangleEmitters(atlas).isEmpty(), "a recompiled layer without torch faces drops its old batch");
            scene.synchronize(delta(6, owner, List.of(b), List.of(b), List.of()), atlas, SceneTransaction.builder(6));
            scene.synchronize(delta(7, owner, List.of(), List.of(), List.of(b.location())), atlas, SceneTransaction.builder(7));
            assertTrue(request(scene.opticalTriangleEmitters(atlas)).opticalTriangleEmitters().isEmpty());
            assertEquals(reloaded, request.opticalTriangleEmitters(), "a new publication does not mutate the in-flight frame");
        }
    }

    private static RenderFrameRequest request(List<OpticalTriangleEmitter> emitters) {
        return RenderFrameRequest.builder(1, 16, 16, CameraState.lookAt(0, 0, 0, 0, 0, -1).build()).opticalTriangleEmitters(emitters).build();
    }

    @Test void confirmedRotationRetiresTheEmittingMaterialAndItsExplicitFaces()throws Exception{
        try(var atlas=new AtlasReader()){
            stage(atlas,16,sprite(16,-1));var section=model(-1,true,false).section(0,0,0,1);
            var owner=new Object();var scene=new RetainedTerrainScene();var initial=delta(1,owner,List.of(section),List.of(section),List.of());
            AtlasTestAccess.selectTerrain(atlas,initial);scene.synchronize(initial,atlas,SceneTransaction.builder(1));
            assertFalse(scene.opticalTriangleEmitters(atlas).isEmpty());
            var rotation=new top.ceroxe.mcvulkanrt.bridge.ViewAreaRotationFixture().leave(0);
            var leave=new TerrainFrame(2,true,List.of(),new TerrainFrame.SceneDelta(owner,2,1,List.of(),List.of(section.location()),rotation));
            var mutation=SceneTransaction.builder(2);scene.synchronize(leave,atlas,mutation);
            assertEquals(1,mutation.build().removals().instanceIds().remaining());assertTrue(scene.opticalTriangleEmitters(atlas).isEmpty());
            assertEquals(0,scene.parkedCount());assertNull(scene.lightRange());
        }
    }

    private static TerrainFrame delta(long revision, Object owner, List<TerrainFrame.Section> all,
            List<TerrainFrame.Section> upserts, List<TerrainFrame.Location> removals) {
        return new TerrainFrame(revision, true, all, new TerrainFrame.SceneDelta(owner, revision, revision - 1, upserts, removals));
    }

    private static AtlasReader.Tile stage(AtlasReader atlas, int size, byte[] sprite) throws Exception {
        return AtlasTestAccess.stage(atlas, 40, size, sprite, sprite, TORCH, null).left();
    }

    private static byte[] sprite(int size, int color) {
        byte[] rgba = new byte[size * size * 4];
        for (int y = 6; y < 8; y++) for (int x = 7; x < 9; x++) texel(rgba, size, x, y, color);
        return rgba;
    }

    private static void texel(byte[] rgba, int size, int x, int y, int packed) {
        int scale = size / 16;
        var pixels = ByteBuffer.wrap(rgba).order(ByteOrder.LITTLE_ENDIAN);
        for (int v = y * scale; v < (y + 1) * scale; v++) for (int u = x * scale; u < (x + 1) * scale; u++)
            pixels.putInt((v * size + u) * 4, packed);
    }

    private static TerrainMesh model(int facing, boolean packed, boolean translucent) throws Exception {
        int count = FACES.length * 4;
        float[] xyz = new float[count * 3], uv = new float[count * 2], centers = new float[FACES.length * 2];
        for (int face = 0; face < FACES.length; face++) for (int corner = 0; corner < 4; corner++) {
            int i = face * 4 + corner, bits = FACES[face][corner];
            var p = point(facing, (bits & 1) == 0 ? 7 : 9, (bits & 2) == 0 ? 0 : 10, (bits & 4) == 0 ? 7 : 9);
            for (int axis = 0; axis < 3; axis++) xyz[i * 3 + axis] = (float)p[axis];
            uv[i * 2] = (corner < 2 ? 7 : 9) / 32f; // Sprite occupies the left half of the test atlas.
            boolean minV = corner == 0 || corner == 3;
            uv[i * 2 + 1] = (face == 0 ? minV ? 13 : 15 : minV ? 6 : face == 1 ? 8 : 16) / 16f;
            centers[face * 2] += uv[i * 2] / 4;
            centers[face * 2 + 1] += uv[i * 2 + 1] / 4;
        }
        if (!packed) {
            int[] alpha = new int[count]; Arrays.fill(alpha, 255);
            return mesh(xyz, uv, alpha, translucent ? ChunkSectionLayer.TRANSLUCENT : ChunkSectionLayer.CUTOUT);
        }
        var constructor = TerrainMesh.class.getDeclaredConstructor(float[].class, int.class, int[].class, int[].class, int.class, TerrainVertexFrames.Capture.class);
        constructor.setAccessible(true);
        var mesh = constructor.newInstance(xyz, 0, null, null, count, null);
        for (var name : List.of("atlasCenters", "opaqueAtlasUv")) {
            var field = TerrainMesh.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(mesh, name.equals("atlasCenters") ? centers : uv);
        }
        return mesh;
    }

    private static TerrainMesh maskedQuadWithAlphaRamp() throws Exception {
        return mesh(new float[]{0,0,0, 1,0,0, 1,1,0, 0,1,0},
                new float[]{7/32f,6/16f, 9/32f,6/16f, 9/32f,8/16f, 7/32f,8/16f},
                new int[]{0,255,255,0}, ChunkSectionLayer.CUTOUT);
    }

    private static TerrainMesh mesh(float[] xyz, float[] uv, int[] alpha, ChunkSectionLayer layer) throws Exception {
        var vertices = ByteBuffer.allocate(alpha.length * 28).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < alpha.length; i++) {
            vertices.putFloat(xyz[i*3]).putFloat(xyz[i*3+1]).putFloat(xyz[i*3+2]);
            vertices.putInt(alpha[i] << 24 | 0xffffff).putFloat(uv[i*2]).putFloat(uv[i*2+1]).putInt(0);
        }
        var constructor = TerrainMesh.class.getDeclaredConstructor(byte[].class, int[].class, int.class,
                ChunkSectionLayer.class, TerrainVertexFrames.Capture.class, int.class);
        constructor.setAccessible(true);
        return constructor.newInstance(vertices.array(), null, alpha.length, layer, null, 28);
    }

    private static double[] point(int facing, double x, double y, double z) {
        if (facing < 0) return new double[]{x / 16, y / 16, z / 16};
        double tilt = -Math.PI / 8, turn = facing * Math.PI / 2;
        double dx = (x - 8) / 16, dy = y / 16, dz = (z - 8) / 16;
        double tx = Math.cos(tilt) * dx - Math.sin(tilt) * dy - .5;
        return new double[]{.5 + Math.cos(turn) * tx + Math.sin(turn) * dz, 3.5 / 16 + Math.sin(tilt) * dx + Math.cos(tilt) * dy,
                .5 - Math.sin(turn) * tx + Math.cos(turn) * dz};
    }

    private static double[] point(int facing, double[] world) {
        if (facing < 0) return new double[]{world[0] * 16, world[1] * 16, world[2] * 16};
        double tilt = -Math.PI / 8, turn = facing * Math.PI / 2;
        double x = world[0] - .5, y = world[1] - 3.5 / 16, z = world[2] - .5;
        double tx = Math.cos(turn) * x - Math.sin(turn) * z + .5;
        return new double[]{8 + 16 * (Math.cos(tilt) * tx + Math.sin(tilt) * y), 16 * (-Math.sin(tilt) * tx + Math.cos(tilt) * y),
                8 + 16 * (Math.sin(turn) * x + Math.cos(turn) * z)};
    }

    private static double[] local(OpticalTriangleEmitter e, TerrainFrame.Location location, double u, double v) {
        return new double[]{e.x() - location.x() + u * e.edgeUx() + v * e.edgeVx(),
                e.y() - location.y() + u * e.edgeUy() + v * e.edgeVy(), e.z() - location.z() + u * e.edgeUz() + v * e.edgeVz()};
    }

    private static double[] cross(OpticalTriangleEmitter e) {
        return new double[]{(double)e.edgeUy() * e.edgeVz() - (double)e.edgeUz() * e.edgeVy(),
                (double)e.edgeUz() * e.edgeVx() - (double)e.edgeUx() * e.edgeVz(),
                (double)e.edgeUx() * e.edgeVy() - (double)e.edgeUy() * e.edgeVx()};
    }

    private static double area(List<OpticalTriangleEmitter> triangles) {
        return triangles.stream().mapToDouble(e -> {var n = cross(e); return .5 * Math.sqrt(n[0]*n[0] + n[1]*n[1] + n[2]*n[2]);}).sum();
    }
}
