package top.ceroxe.mcvulkanrt.bridge;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AtlasFeatureTest {
    @Test void sameAtlasGenerationStillInvalidatesAfterPublishingAnAnimatedMask() throws Exception {
        try(var atlas=new AtlasReader()){
            var tile=AtlasTestAccess.tile(20,4,AtlasTestAccess.pattern(4,0));
            long generation=atlas.generation();
            AtlasTestAccess.select(atlas,tile,false,true);
            assertTrue(atlas.publish(top.ceroxe.rt.renderer.api.SceneTransaction.builder(1)));
            atlas.accepted();long original=atlas.contentRevision();
            assertFalse(atlas.publish(top.ceroxe.rt.renderer.api.SceneTransaction.builder(2)));
            atlas.accepted();assertEquals(original,atlas.contentRevision());
            AtlasTestAccess.stagePixels(tile,AtlasTestAccess.pattern(4,1));
            AtlasTestAccess.select(atlas,tile,false,true);
            assertTrue(atlas.publish(top.ceroxe.rt.renderer.api.SceneTransaction.builder(2)));
            assertEquals(original,atlas.contentRevision(),"polling must not acknowledge a pending change");
            atlas.accepted();assertEquals(original+1,atlas.contentRevision());
            assertEquals(generation,atlas.generation());
        }
    }
    @Test void zeroThicknessSidesAreCulledBeforeSamplingButBothWindingsOfThinFacesSurvive() throws Exception {
        try(var atlas=new AtlasReader()){
            AtlasTestAccess.stage(atlas,20,4,null,null);
            float[] positions={0,0,0, 1,0,0, 1,0,0, 0,0,0, 1,0,0, 0,1e-20f,0};
            float[] uv={.0078125f,.21875f, -.1015625f,.21875f, -.1015625f,.21875f, .1f,.2f, .3f,.2f, .1f,.3f};
            var material=new FeatureGeometry.Material(BlockAtlas.TEXTURE_LOCATION,true,false);
            var source=new FeatureVertices(positions,uv,new float[0],new float[0],new int[6],new int[]{0,1,2,3,4,5,5,4,3});
            var feature=atlas.feature(source,material);
            assertEquals(IntBuffer.wrap(new int[]{0,1,2,2,1,0}),feature.asset(9).triangleIndices());
            var collapsed=new FeatureVertices(positions,uv,new float[0],new float[0],new int[6],new int[]{0,1,2});
            assertTrue(atlas.feature(collapsed,material).empty());
        }
    }
    @Test void atlasExportKeepsAbsentLightmapCoordinates() throws Exception {
        assertExport(new float[0], new float[0]);
    }

    @Test void atlasExportCopiesLightmapCoordinatesForSplitVertices() throws Exception {
        assertExport(new float[]{.25f,.75f, 0,1, .5f,1, 1,.5f, 1,0},
                new float[]{.25f,.75f, 0,1, .5f,1, .25f,.75f, 1,.5f, 1,0});
    }

    private static void assertExport(float[] light, float[] expectedLight) throws Exception {
        try (var atlas = new AtlasReader()) {
            var staged = AtlasTestAccess.stage(atlas,20,4,null,null);
            var source = new FeatureVertices(new float[]{0,0,0, -1,0,0, -1,1,0, 1,0,0, 1,1,0},
                    new float[]{.5f,0, 0,0, 0,1, 1,0, 1,1}, light, new float[0],
                    new int[]{-1,-1,-1,-1,-1}, new int[]{0,1,2, 0,3,4});
            var material = new FeatureGeometry.Material(BlockAtlas.TEXTURE_LOCATION,true,false);
            var feature = atlas.feature(source,material);
            var mesh = feature.asset(2);

            assertEquals(FloatBuffer.wrap(expectedLight),mesh.lightmapCoordinates());
            assertEquals(FloatBuffer.wrap(new float[]{1,0, 0,0, 0,1, 0,0, 1,0, 1,1}),mesh.textureCoordinates());
            assertEquals(IntBuffer.wrap(new int[]{0,1,2, 3,4,5}),mesh.triangleIndices());
            assertEquals(LongBuffer.wrap(new long[]{staged.left().materialId(true),staged.right().materialId(true)}),
                    mesh.triangleMaterialIds());
            assertSame(feature,atlas.feature(source,material));
        }
    }
}
