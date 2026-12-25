package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class RetainedTerrainSceneTest {
    @Test void windPublishesIsolatedDeformedMeshThenRestoresStaticLease()throws Exception{
        var factory=TerrainWind.Weights.class.getDeclaredMethod("fromAtlas",int.class,int.class,byte[].class);
        factory.setAccessible(true);
        var weights=(TerrainWind.Weights)factory.invoke(null,1,1,new byte[]{0,0,(byte)255,(byte)255});
        try(var atlas=new AtlasReader()){
            byte[] rgba={-1,-1,-1,-1};
            AtlasTestAccess.stage(atlas,40,1,rgba,rgba,sprite("short_grass"),null);
            var mesh=TerrainAttributePublicationTest.mesh(0,ChunkSectionLayer.CUTOUT);
            var terrain=new TerrainFrame(1,true,List.of(mesh.section(0,0,0,1),mesh.section(64,0,0,1)));
            AtlasTestAccess.selectTerrain(atlas,terrain);
            var scene=new RetainedTerrainScene();
            var initial=SceneTransaction.builder(1);
            var a=new TerrainWind.Frame(weights,0,0,0,1,.5f);
            scene.synchronize(terrain,atlas,initial,a);
            var started=initial.build().upserts();
            var near=started.instances().stream().filter(row->row.transform().element(3)==0).findFirst().orElseThrow();
            var far=started.instances().stream().filter(row->row.transform().element(3)==64).findFirst().orElseThrow();
            assertNotEquals(near.meshAssetId(),far.meshAssetId());
            var original=started.meshes().stream().filter(row->row.id()==near.meshAssetId()).findFirst().orElseThrow();
            assertNotEquals(0f,original.positions().get(0));

            var phase=SceneTransaction.builder(2);
            scene.synchronize(terrain,atlas,phase,new TerrainWind.Frame(weights,0,0,0,2,.5f));
            var edit=phase.build().upserts();
            assertTrue(edit.instances().isEmpty());assertEquals(1,edit.meshes().size());
            assertEquals(original.id(),edit.meshes().getFirst().id());
            assertNotEquals(original.positions().get(0),edit.meshes().getFirst().positions().get(0));

            var calm=SceneTransaction.builder(3);
            scene.synchronize(terrain,atlas,calm,TerrainWind.Frame.STILL);
            var restored=calm.build();
            assertEquals(far.meshAssetId(),restored.upserts().instances().getFirst().meshAssetId());
            assertEquals(original.id(),restored.removals().meshIds().get());
        }
    }

    @Test void translucentTerrainIsPublishedOnlyToShadowRays()throws Exception{
        var scene=new RetainedTerrainScene();var source=TerrainAttributePublicationTest.mesh(0,
                ChunkSectionLayer.TRANSLUCENT);
        try(var atlas=new AtlasReader()){
            byte[] rgba={(byte)255,17,3,102};
            var tile=AtlasTestAccess.stage(atlas,40,1,rgba,rgba,sprite("red_stained_glass"),null).left();
            var terrain=new TerrainFrame(1,true,List.of(source.section(0,0,0,1)));
            AtlasTestAccess.selectTerrain(atlas,terrain);
            var transaction=SceneTransaction.builder(1);
            assertTrue(atlas.publish(transaction));
            assertTrue(scene.synchronize(terrain,atlas,transaction));
            var update=transaction.build().upserts();
            var material=update.materials().getFirst();var texture=update.textures().getFirst();
            assertEquals(2,update.instances().getFirst().visibilityMask());
            assertEquals(18,scene.attributes().getFirst().roles());
            assertEquals(tile.transmissiveMaterialId(),material.id());
            assertEquals(material.id(),update.meshes().getFirst().triangleMaterialIds().get(0));
            assertEquals(MaterialAsset.BlendMode.MASKED,material.blendMode());
            assertEquals(MaterialAsset.AlphaTestSource.COLOR_TEXTURE,material.alphaTestSource());
            assertEquals(1.5f,material.indexOfRefraction());
            assertEquals(1f,material.transmission());
            assertEquals(texture.id(),material.baseColorTextureId());
            assertEquals(TextureAsset.ColorSpace.SRGB,texture.colorSpace());
            byte[] published=new byte[rgba.length];texture.rgba8().get(published);
            assertArrayEquals(new byte[]{(byte)252,(byte)174,(byte)172,(byte)255},published);
            atlas.accepted();assertFalse(atlas.publish(SceneTransaction.builder(2)));
        }finally{scene.reset();}
    }

    @Test void cutoutGlassSpriteUsesDrawCoverageRatherThanAddingADuplicateDielectric()throws Exception{
        try(var atlas=new AtlasReader()){
            byte[] rgba={(byte)255,0,0,(byte)255};
            var tile=AtlasTestAccess.stage(atlas,40,1,rgba,rgba,sprite("glass"),null).left();
            var mesh=TerrainAttributePublicationTest.mesh(0,ChunkSectionLayer.CUTOUT);
            AtlasTestAccess.selectTerrain(atlas,new TerrainFrame(1,true,List.of(mesh.section(0,0,0,1))));
            var transaction=SceneTransaction.builder(1);assertTrue(atlas.publish(transaction));
            var retained=new RetainedTerrainScene();
            retained.synchronize(new TerrainFrame(1,true,List.of(mesh.section(0,0,0,1))),atlas,transaction);
            assertEquals(31,retained.attributes().getFirst().roles(),
                    "The cutout terrain pipeline culls camera backfaces without culling shadows");
            var update=transaction.build().upserts();var material=update.materials().getFirst();
            assertEquals(7,update.instances().getFirst().visibilityMask(),"The adapter must not mask out published BOUNCE=4");
            var texture=update.textures().getFirst();
            assertNotEquals(tile.transmissiveMaterialId(),material.id());
            assertEquals(material.id(),MeshConverter.convert(mesh,atlas).triangleMaterialIds().get(0));
            assertEquals(texture.id(),material.baseColorTextureId());
            assertEquals(TextureAsset.ColorSpace.SRGB,texture.colorSpace());
            byte[] actual=new byte[rgba.length];texture.rgba8().get(actual);assertArrayEquals(rgba,actual);
            assertEquals(MaterialAsset.BlendMode.MASKED,material.blendMode());
            assertEquals(PipelineSurface.of(ChunkSectionLayer.CUTOUT.pipeline()).cutoff(),material.alphaCutoff());
            assertEquals(0f,material.transmission());
        }
    }

    private static Identifier sprite(String name){return Identifier.fromNamespaceAndPath("minecraft","block/"+name);}

    @Test void clearGlassRetiringBeforeItsFirstSampleCanReenterAndPublish()throws Exception{
        try(var atlas=new AtlasReader()){
            byte[] rgba={-1,-1,-1,-1};
            var tile=AtlasTestAccess.stage(atlas,40,1,null,rgba,sprite("glass"),null).left();
            var mesh=TerrainAttributePublicationTest.mesh(0,ChunkSectionLayer.CUTOUT);
            var section=mesh.section(0,0,0,1);
            AtlasTestAccess.selectTerrain(atlas,new TerrainFrame(1,true,List.of(section)));
            AtlasTestAccess.selectTerrain(atlas,new TerrainFrame(2,true,List.of()));
            assertFalse(atlas.publish(SceneTransaction.builder(1)));
            atlas.accepted();

            AtlasTestAccess.selectTerrain(atlas,new TerrainFrame(3,true,List.of(section)));
            AtlasTestAccess.stagePixels(tile,rgba);
            var transaction=SceneTransaction.builder(2);
            assertTrue(atlas.publish(transaction));
            var updates=transaction.build().upserts();
            assertEquals(updates.textures().getFirst().id(),updates.materials().getFirst().baseColorTextureId());
        }
    }

    @Test void stainedGlassShadowsPreserveAllFourDyesAtEveryRasterAlpha()throws Exception{
        for(var sample:List.of(new OpticalSample("red_stained_glass",153,51,51),
                new OpticalSample("lime_stained_glass",127,204,25),
                new OpticalSample("blue_stained_glass",51,76,178),
                new OpticalSample("yellow_stained_glass",229,229,51),
                new OpticalSample("red_stained_glass_pane_top",146,48,48))){
            try(var atlas=new AtlasReader()){
                byte[] source=new byte[16];
                int[] alphas={0,102,155,163};
                for(int i=0;i<alphas.length;i++){
                    source[i*4]=(byte)sample.red();
                    source[i*4+1]=(byte)sample.green();
                    source[i*4+2]=(byte)sample.blue();
                    source[i*4+3]=(byte)alphas[i];
                }
                var tile=AtlasTestAccess.stage(atlas,80,2,source,source,sprite(sample.name()),null).left();
                var glass=TerrainAttributePublicationTest.mesh(0,ChunkSectionLayer.TRANSLUCENT);
                var cutout=TerrainAttributePublicationTest.mesh(0,ChunkSectionLayer.CUTOUT);
                AtlasTestAccess.selectTerrain(atlas,new TerrainFrame(1,true,List.of(glass.section(0,0,0,1),cutout.section(0,0,0,1))));
                var transaction=SceneTransaction.builder(1);assertTrue(atlas.publish(transaction));
                var updates=transaction.build().upserts();
                var filter=updates.materials().stream().filter(m->m.id()==tile.transmissiveMaterialId()).findFirst().orElseThrow();
                assertEquals(1f,filter.transmission());
                assertEquals(MaterialAsset.BlendMode.MASKED,filter.blendMode());
                assertEquals(MaterialAsset.AlphaTestSource.COLOR_TEXTURE,filter.alphaTestSource());
                var mask=updates.materials().stream().filter(m->m.id()==tile.terrainMaterial(true,false)).findFirst().orElseThrow();
                assertEquals(MaterialAsset.BlendMode.MASKED,mask.blendMode());
                byte[] published=new byte[source.length];
                updates.textures().stream().filter(texture->texture.id()==filter.baseColorTextureId()).findFirst().orElseThrow().rgba8().get(published);
                for (int i=0;i<published.length;i+=4) {
                    assertEquals(255,published[i+3]&255);
                    for(int channel=0;channel<3;channel++) {
                        double face=linear(published[i+channel]);
                        // Three blocks at the new density transmit as much as two at the old density.
                        double reference=.07+.86*linear(source[i+channel]);
                        assertEquals(Math.cbrt(reference*reference),face*face,.009,sample.name());
                    }
                }
                updates.textures().stream().filter(texture->texture.id()==mask.baseColorTextureId()).findFirst().orElseThrow().rgba8().get(published);
                assertArrayEquals(source,published,sample.name());
            }
        }
    }

    private record OpticalSample(String name,int red,int green,int blue){}
    private static double linear(byte encoded) {
        double s=(encoded&255)/255.;
        return s<=.04045?s/12.92:Math.pow((s+.055)/1.055,2.4);
    }

    @Test void equivalentRecompilesAndCameraOrderKeepGeometryAndInstanceIdentities()throws Exception{
        var scene=new RetainedTerrainScene();var a=TerrainAttributePublicationTest.mesh(0);
        var first=SceneTransaction.builder(1);
        scene.synchronize(new TerrainFrame(1,true,List.of(a.section(0,0,0,1),a.section(16,0,0,1))),null,first);
        var initial=first.build();assertEquals(1,initial.upserts().meshes().size());assertEquals(2,initial.upserts().instances().size());
        var one=initial.upserts().instances().get(0);var two=initial.upserts().instances().get(1);
        assertEquals(one.meshAssetId(),two.meshAssetId());assertNotEquals(one.id(),two.id());
        var b=TerrainAttributePublicationTest.mesh(0);var reordered=SceneTransaction.builder(2);
        assertFalse(scene.synchronize(new TerrainFrame(2,true,List.of(b.section(16,0,0,1),b.section(0,0,0,1))),null,reordered));
        assertFalse(reordered.build().hasChanges());assertTrue(scene.attributes().isEmpty());
        var split=SceneTransaction.builder(3);var moved=TerrainAttributePublicationTest.mesh(.125f);
        scene.synchronize(new TerrainFrame(3,true,List.of(b.section(16,0,0,1),moved.section(0,0,0,1))),null,split);
        var edit=split.build();assertEquals(1,edit.upserts().meshes().size());assertEquals(1,edit.upserts().instances().size());
        assertEquals(one.id(),edit.upserts().instances().getFirst().id());
        assertNotEquals(two.meshAssetId(),edit.upserts().instances().getFirst().meshAssetId());
        assertFalse(edit.removals().hasChanges(),"One owner's edit must preserve the other owner's shared BLAS");
        var retired=SceneTransaction.builder(4);scene.synchronize(new TerrainFrame(4,true,List.of()),null,retired);
        var removal=retired.build();assertEquals(2,removal.removals().instanceIds().remaining());
        assertEquals(0,removal.removals().meshIds().remaining());assertEquals(0,scene.size());assertNull(scene.lightRange());
        var reentry=SceneTransaction.builder(5);
        assertTrue(scene.synchronize(new TerrainFrame(5,true,List.of(b.section(16,0,0,1))),null,reentry));
        var resumed=reentry.build();assertTrue(resumed.upserts().meshes().isEmpty());
        assertEquals(two.meshAssetId(),resumed.upserts().instances().getFirst().meshAssetId());
    }
    @Test void atlasResetRebuildsGeometryAndAttributesWithoutStaleRemovals()throws Exception{
        var scene=new RetainedTerrainScene();var mesh=TerrainAttributePublicationTest.mesh(0);
        var frame=new TerrainFrame(1,true,List.of(mesh.section(-16,32,48,1)));
        scene.synchronize(frame,null,SceneTransaction.builder(1));
        assertEquals(-3,scene.lightRange().minX());assertEquals(0,scene.lightRange().minY());
        scene.reset();var reset=SceneTransaction.builder(2).resetScene();scene.synchronize(frame,null,reset);
        var update=reset.build();assertEquals(1,update.upserts().meshes().size());assertEquals(1,scene.attributes().size());
        assertFalse(update.removals().hasChanges());
    }
    @Test void missedPublicationFallsBackToSnapshotAndLaterDeltasStayExact()throws Exception{
        var scene=new RetainedTerrainScene();var mesh=TerrainAttributePublicationTest.mesh(0);var owner=new Object();
        var a=mesh.section(0,0,0,1);var b=mesh.section(16,0,0,1);
        var first=new TerrainFrame(1,true,List.of(a),new TerrainFrame.SceneDelta(owner,1,0,List.of(a),List.of()));
        scene.synchronize(first,null,SceneTransaction.builder(1));
        var faded=mesh.section(0,0,0,.4f);var edit=SceneTransaction.builder(2);
        assertFalse(scene.synchronize(new TerrainFrame(2,true,List.of(faded),new TerrainFrame.SceneDelta(owner,2,1,List.of(faded),List.of())),null,edit));
        assertFalse(edit.build().hasChanges());assertEquals(.4f,scene.attributes().getFirst().visibility());
        // Publication 3 was never consumed. Its addition must come from the full snapshot of 4.
        var skipped=SceneTransaction.builder(3);
        scene.synchronize(new TerrainFrame(4,true,List.of(a,b),new TerrainFrame.SceneDelta(owner,4,3,List.of(a),List.of())),null,skipped);
        assertEquals(2,scene.size());assertEquals(1,skipped.build().upserts().instances().size());
        var remove=SceneTransaction.builder(4);
        scene.synchronize(new TerrainFrame(5,true,List.of(b),new TerrainFrame.SceneDelta(owner,5,4,List.of(),List.of(a.location()))),null,remove);
        var removed=remove.build();assertEquals(1,removed.removals().instanceIds().remaining());
        assertFalse(removed.removals().meshIds().hasRemaining(),"Remaining shared owner keeps its mesh");
        assertEquals(1,scene.size());assertEquals(2,scene.lightRange().maxX());
    }
}
