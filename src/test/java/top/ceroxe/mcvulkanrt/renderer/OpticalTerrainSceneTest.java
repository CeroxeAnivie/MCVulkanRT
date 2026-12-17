package top.ceroxe.mcvulkanrt.renderer;

import java.nio.LongBuffer;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;
import top.ceroxe.rt.renderer.api.SceneTransaction;

import static org.junit.jupiter.api.Assertions.*;
import static top.ceroxe.rt.renderer.api.NativeLightingPublication.Instance.DIELECTRIC_BOUNDARY;

class OpticalTerrainSceneTest {
    private static final Medium GLASS = new Medium(new Rgb(.01f, .01f, .01f), 1.52f);
    private static final Medium ICE = new Medium(new Rgb(.02f, .015f, .01f), 1.31f);
    private static final Medium WATER = new Medium(new Rgb(.02f, .01f, .005f), 1.333f);
    private static final int SHADOW_ROLE = 2;

    @Test void exactBoundaryAndTintedShadowSurfaceUseDisjointRayRoles() throws Exception {
        var optics = new OpticalTerrainScene();
        var retained = new RetainedTerrainScene();
        var stained = new Medium(new Rgb(.1f, 1.2f, 1.6f), 1.52f);
        var optical = snapshot(new Object(), 1, List.of(section(0, mesh("stained_glass:red", stained))));
        var raster = TerrainAttributePublicationTest.mesh(0, ChunkSectionLayer.TRANSLUCENT);
        var frame = new TerrainFrame(1, true, List.of(raster.section(0, 0, 0, 1)), null, optical);
        byte[] tint = {(byte) 255, 17, 3, 102};

        try (var atlas = new AtlasReader()) {
            var tile = AtlasTestAccess.stage(atlas, 40, 1, tint, tint,
                    Identifier.fromNamespaceAndPath("minecraft", "block/red_stained_glass"), null).left();
            AtlasTestAccess.selectTerrain(atlas, frame);
            var transaction = SceneTransaction.builder(1);
            assertTrue(atlas.publish(transaction));
            assertTrue(retained.synchronize(frame, atlas, transaction));
            assertTrue(optics.synchronize(frame.optics(), transaction, false));
            var upserts = transaction.build().upserts();
            assertEquals(2, upserts.instances().size());

            var exact = upserts.instances().stream().filter(i -> i.mediumBoundary().isPresent()).findFirst().orElseThrow();
            var shadow = upserts.instances().stream().filter(i -> i.mediumBoundary().isEmpty()).findFirst().orElseThrow();
            var exactRole = optics.attributes().getFirst();
            var shadowRole = retained.attributes().getFirst();
            assertEquals(exact.id(), exactRole.id());
            assertEquals(DIELECTRIC_BOUNDARY, exactRole.roles());
            assertEquals(DIELECTRIC_BOUNDARY, exact.visibilityMask());
            assertFalse(exact.castsShadow());
            assertEquals(stained, exact.mediumBoundary().orElseThrow().medium());
            assertTrue(upserts.meshes().stream().filter(m -> m.id() == exact.meshAssetId())
                    .findFirst().orElseThrow().isClosedManifold());

            assertEquals(shadow.id(), shadowRole.id());
            assertEquals(SHADOW_ROLE, shadow.visibilityMask());
            assertEquals(SHADOW_ROLE, shadowRole.roles() & (SHADOW_ROLE | DIELECTRIC_BOUNDARY));
            assertTrue(shadow.castsShadow());
            var shadowMesh = upserts.meshes().stream().filter(m -> m.id() == shadow.meshAssetId()).findFirst().orElseThrow();
            long materialId = shadowMesh.triangleMaterialIds().get(0);
            assertEquals(tile.transmissiveMaterialId(), materialId);
            var material = upserts.materials().stream().filter(m -> m.id() == materialId).findFirst().orElseThrow();
            assertEquals(1f, material.transmission());
            var texture = upserts.textures().stream().filter(t -> t.id() == material.baseColorTextureId())
                    .findFirst().orElseThrow();
            var rgba = new byte[tint.length];
            texture.rgba8().get(rgba);
            // Each face carries half of the block's calibrated optical density, encoded as sRGB.
            assertArrayEquals(new byte[]{(byte) 252, (byte) 174, (byte) 172, (byte) 255}, rgba);
        }
    }

    @Test void unchangedWaterRecompilesAndFullSnapshotsReusePublishedMesh() {
        var scene = new OpticalTerrainScene();
        var owner = new Object();
        var initial = SceneTransaction.builder(1);
        assertTrue(scene.synchronize(snapshot(owner, 1, List.of(section(0, waterBox(0)))), initial, false));
        var published = initial.build().upserts().meshes().iterator().next();
        long generation = scene.generation();

        var rebuilt = section(0, waterBox(0));
        var delta = new TerrainFrame.OpticalSections(owner, 2, 1, List.of(rebuilt), List.of(rebuilt), List.of());
        var deltaTransaction = SceneTransaction.builder(2);
        assertFalse(scene.synchronize(delta, deltaTransaction, false));
        assertTrue(deltaTransaction.build().upserts().meshes().isEmpty());
        assertTrue(scene.attributes().isEmpty());

        var fullTransaction = SceneTransaction.builder(3);
        assertFalse(scene.synchronize(snapshot(new Object(), 1, List.of(section(0, waterBox(0)))), fullTransaction, false));
        assertTrue(fullTransaction.build().upserts().instances().isEmpty());
        assertEquals(generation, scene.generation());

        var changed = SceneTransaction.builder(4);
        assertTrue(scene.synchronize(snapshot(new Object(), 1, List.of(section(0, waterBox(2)))), changed, false));
        var replacement = changed.build().upserts().meshes().iterator().next();
        assertEquals(published.id(), replacement.id());
        assertNotEquals(published.positions(), replacement.positions());
    }

    @Test void fullSnapshotFallbackRemovesStaleNodesOnceAndKeepsSharedMaterials() {
        var scene = new OpticalTerrainScene();
        var glassAtOrigin = section(0, mesh("glass", GLASS));
        var glassAtSixteen = section(16, mesh("glass", GLASS));
        var first = snapshot(new Object(), 1, List.of(glassAtOrigin, glassAtSixteen));
        assertTrue(scene.synchronize(first, SceneTransaction.builder(1), false));

        var onlySecondSection = snapshot(new Object(), 1, List.of(glassAtSixteen));
        var update = SceneTransaction.builder(2);
        assertTrue(scene.synchronize(onlySecondSection, update, false));
        var removals = update.build().removals();
        assertEquals(1, count(removals.instanceIds()));
        assertEquals(1, count(removals.meshIds()));
        assertEquals(0, count(removals.materialIds()), "material is still referenced by the resident section");

        var empty = snapshot(new Object(), 1, List.of());
        var unload = SceneTransaction.builder(3);
        assertTrue(scene.synchronize(empty, unload, false));
        var lastRemovals = unload.build().removals();
        assertEquals(1, count(lastRemovals.instanceIds()));
        assertEquals(1, count(lastRemovals.meshIds()));
        assertEquals(1, count(lastRemovals.materialIds()));
    }

    @Test void incrementalSectionUpsertRemovesProfilesNoLongerPresent() {
        var scene = new OpticalTerrainScene();
        var owner = new Object();
        var both = section(0, mesh("glass", GLASS), mesh("ice", ICE));
        var first = new TerrainFrame.OpticalSections(owner, 1, 0, List.of(both), List.of(), List.of());
        assertTrue(scene.synchronize(first, SceneTransaction.builder(1), false));

        var glassOnly = section(0, mesh("glass", GLASS));
        var update = new TerrainFrame.OpticalSections(owner, 2, 1, List.of(glassOnly), List.of(glassOnly), List.of());
        var transaction = SceneTransaction.builder(2);
        assertTrue(scene.synchronize(update, transaction, false));
        var removals = transaction.build().removals();
        assertEquals(1, count(removals.instanceIds()));
        assertEquals(1, count(removals.meshIds()));
        assertEquals(1, count(removals.materialIds()));

        var emptySection = section(0);
        var unload = new TerrainFrame.OpticalSections(owner, 3, 2, List.of(), List.of(emptySection), List.of());
        var finalTransaction = SceneTransaction.builder(3);
        assertTrue(scene.synchronize(unload, finalTransaction, false));
        var finalRemovals = finalTransaction.build().removals();
        assertEquals(1, count(finalRemovals.instanceIds()));
        assertEquals(1, count(finalRemovals.meshIds()));
        assertEquals(1, count(finalRemovals.materialIds()));
    }

    @Test void containingInstancesUsesWorldSectionCoordinatesAndOwnsTheSharedCapOnce() {
        var scene = new OpticalTerrainScene();
        var west = new TerrainFrame.OpticalSection(-16, -16, 16, List.of(waterBox(15)));
        var east = new TerrainFrame.OpticalSection(0, -16, 16, List.of(waterBox(0)));
        var transaction = SceneTransaction.builder(1);
        assertTrue(scene.synchronize(snapshot(new Object(), 1, List.of(west, east)), transaction, false));
        var instances = transaction.build().upserts().instances();
        long westId = instances.get(0).id(), eastId = instances.get(1).id();
        assertNotEquals(westId, eastId);

        assertEquals(List.of(westId), scene.containingInstances(-.25, -15.5, 16.5));
        assertEquals(List.of(westId), scene.containingInstances(-1e-7, -15.5, 16.5));
        assertEquals(List.of(eastId), scene.containingInstances(0, -15.5, 16.5));
        assertEquals(List.of(eastId), scene.containingInstances(.25, -15.5, 16.5));
        assertTrue(scene.containingInstances(-.25, -14.75, 16.5).isEmpty(), "dry in a resident section");
        assertTrue(scene.containingInstances(-.25, -15.5, -.5).isEmpty(), "no resident section");
    }

    @Test void containingInstancesUsesReplacementGeometryAndDropsRemovedSections() {
        var scene = new OpticalTerrainScene();
        var owner = new Object();
        var initial = section(0, waterBox(0));
        var transaction = SceneTransaction.builder(1);
        assertTrue(scene.synchronize(snapshot(owner, 1, List.of(initial)), transaction, false));
        long waterId = transaction.build().upserts().instances().getFirst().id();
        assertEquals(List.of(waterId), scene.containingInstances(.5, .5, .5));
        assertTrue(scene.containingInstances(2.5, .5, .5).isEmpty());

        var replacement = section(0, waterBox(2));
        var update = new TerrainFrame.OpticalSections(owner, 2, 1, List.of(replacement), List.of(replacement), List.of());
        assertTrue(scene.synchronize(update, SceneTransaction.builder(2), false));
        assertTrue(scene.containingInstances(.5, .5, .5).isEmpty());
        assertEquals(List.of(waterId), scene.containingInstances(2.5, .5, .5));

        var unload = new TerrainFrame.OpticalSections(owner, 3, 2, List.of(), List.of(), List.of(replacement.key()));
        assertTrue(scene.synchronize(unload, SceneTransaction.builder(3), false));
        assertTrue(scene.containingInstances(2.5, .5, .5).isEmpty());
    }

    private static TerrainFrame.OpticalSections snapshot(Object owner, long revision,
            List<TerrainFrame.OpticalSection> resident) {
        return new TerrainFrame.OpticalSections(owner, revision, revision - 1, resident, List.of(), List.of());
    }

    private static TerrainFrame.OpticalSection section(int x, OpticalMediumMesh... media) {
        return new TerrainFrame.OpticalSection(x, 0, 0, List.of(media));
    }

    private static OpticalMediumMesh mesh(String profile, Medium medium) {
        return new OpticalMediumMesh(profile, medium,
                new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1},
                new int[]{0, 2, 1, 0, 1, 3, 0, 3, 2, 1, 2, 3});
    }

    static OpticalMediumMesh waterBox(int x) {
        return new OpticalMediumMesh("water", WATER,
                new float[]{x,0,0, x+1,0,0, x,0,1, x+1,0,1, x,1,0, x+1,1,0, x,1,1, x+1,1,1},
                new int[]{0,4,5, 0,5,1, 2,3,7, 2,7,6, 0,2,6, 0,6,4,
                        1,5,7, 1,7,3, 4,6,7, 4,7,5, 0,1,3, 0,3,2});
    }

    private static int count(LongBuffer ids) { return ids.remaining(); }
}
