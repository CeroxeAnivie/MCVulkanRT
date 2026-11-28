package top.ceroxe.mcvulkanrt.bridge;

import java.util.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.renderer.AtlasShadowGpuFixture;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class AtlasAssetsGpuTest {
    @Test void lazySidedMaterialPublicationKeepsEveryActualShadowPixel()throws Exception{
        try(var fixture=new AtlasShadowGpuFixture();var atlas=new AtlasReader()){
            var tile=AtlasTestAccess.tile(20,4,AtlasTestAccess.pattern(4,0));
            AtlasTestAccess.select(atlas,tile,false,true);var tx=fixture.transaction();assertTrue(atlas.publish(tx));
            var first=tx.build();assertEquals(1,first.upserts().textures().size());assertEquals(1,first.upserts().materials().size());
            assertFalse(first.upserts().materials().getFirst().doubleSided());assertEquals(MaterialAsset.BlendMode.MASKED,first.upserts().materials().getFirst().blendMode());
            byte[] one=fixture.render(tx.upsert(AtlasShadowGpuFixture.blocker(2,tile.materialId(false),new int[0])),AtlasShadowGpuFixture.caster(2));
            atlas.accepted();assertFalse(atlas.publish(fixture.transaction()),"Accepted unchanged tile must not republish assets");
            AtlasTestAccess.select(atlas,tile,true,false);tx=fixture.transaction();assertTrue(atlas.publish(tx));var second=tx.build();
            assertTrue(second.upserts().textures().isEmpty());assertEquals(1,second.upserts().materials().size());assertTrue(second.upserts().materials().getFirst().doubleSided());
            byte[] two=fixture.render(tx.upsert(AtlasShadowGpuFixture.blocker(2,tile.materialId(true),new int[0])),AtlasShadowGpuFixture.caster(2));atlas.accepted();
            assertArrayEquals(one,two,"Adding exactly the used sidedness variant changed shadow pixels");
            assertTrue(AtlasShadowGpuFixture.differentPixels(fixture.clear(),one)>20,"Lazy-material fixture must contain a real alpha shadow");
            System.out.println("ATLAS_LAZY_MATERIAL_GPU_PIXELS_OK initialMaterials=1 addedMaterials=1 repeatedTextureUploads=0 shadowPixels="+AtlasShadowGpuFixture.SIZE*AtlasShadowGpuFixture.SIZE);
        }
    }
    @Test void atlasExportWithoutLightmapMatchesIndependentLocalUvMeshesForEveryPixel()throws Exception{
        try(var fixture=new AtlasShadowGpuFixture();var atlas=new AtlasReader()){
            byte[] left=AtlasTestAccess.pattern(4,0),right=AtlasTestAccess.pattern(4,1);var staged=AtlasTestAccess.stage(atlas,20,4,left,right);
            AtlasTestAccess.select(atlas,staged.left(),true,true);AtlasTestAccess.select(atlas,staged.right(),true,true);
            var source=AtlasTestAccess.source();var rigid=new FeatureVertices(source.positions(),source.uv(),new float[0],
                    source.normals(),source.colors(),source.indices());
            var material=new FeatureGeometry.Material(BlockAtlas.TEXTURE_LOCATION,true,false);
            var actualMesh=atlas.feature(rigid,material).asset(2);assertFalse(actualMesh.lightmapCoordinates().hasRemaining());
            var tx=fixture.transaction();assertTrue(atlas.publish(tx));
            byte[] actual=fixture.render(tx.upsert(actualMesh),AtlasShadowGpuFixture.caster(2));atlas.accepted();
            var reference=AtlasTestAccess.independentReference(2,staged.left().materialId(true),staged.right().materialId(true));
            byte[] expected=fixture.render(fixture.transaction().upsert(reference),AtlasShadowGpuFixture.caster(2));
            assertArrayEquals(expected,actual,"Native atlas per-triangle materials/local UVs differ from independent authored reference");
            assertSame(atlas.feature(rigid,material),atlas.feature(rigid,material),"Exact immutable source export should be cached");
            assertTrue(AtlasShadowGpuFixture.differentPixels(fixture.clear(),actual)>20,"Mapping fixture must contain an actual shadow");
            // A deliberately wrong material assignment must be observably different, so the oracle cannot pass vacuously.
            var swapped=AtlasTestAccess.independentReference(2,staged.right().materialId(true),staged.left().materialId(true));
            byte[] wrong=fixture.render(fixture.transaction().upsert(swapped),AtlasShadowGpuFixture.caster(2));
            assertTrue(AtlasShadowGpuFixture.differentPixels(actual,wrong)>10,"Two sprite patterns must be distinguishable on the GPU");
            System.out.println("ATLAS_TRIANGLE_LOCAL_UV_GPU_PIXELS_OK triangles=4 sprites=2 shadowPixels="+AtlasShadowGpuFixture.SIZE*AtlasShadowGpuFixture.SIZE);
        }
    }
}
