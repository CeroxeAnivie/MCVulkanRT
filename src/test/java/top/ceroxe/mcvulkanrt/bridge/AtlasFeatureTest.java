package top.ceroxe.mcvulkanrt.bridge;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AtlasFeatureTest {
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
