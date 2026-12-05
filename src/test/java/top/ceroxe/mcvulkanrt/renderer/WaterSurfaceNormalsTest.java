package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WaterSurfaceNormalsTest {
    @Test void waterfallHasAHorizontalTangentAndContinuousVerticalTextureAcrossSections() {
        var positions=java.nio.FloatBuffer.wrap(new float[]{0,0,1, 0,1,1, 1,1,1, 1,0,1});
        var indices=java.nio.IntBuffer.wrap(new int[]{0,1,2,0,2,3});
        var lowerPositions=java.nio.FloatBuffer.wrap(new float[]{0,15,1, 0,16,1, 1,16,1, 1,15,1});
        var a=WaterSurfaceNormals.channels(lowerPositions,indices,6,-16,-16,32);
        var b=WaterSurfaceNormals.channels(positions,indices,6,-16,0,32);
        org.junit.jupiter.api.Assertions.assertEquals(-1f,a.normals()[2]);
        org.junit.jupiter.api.Assertions.assertEquals(1f,a.tangents()[0]);
        org.junit.jupiter.api.Assertions.assertEquals(-1f/WaterSurfaceNormals.PERIOD_BLOCKS,a.uv()[3]-a.uv()[1]);
        float phase=b.uv()[1]-a.uv()[3]; // Same world position, opposite sides of Y=0.
        org.junit.jupiter.api.Assertions.assertEquals(Math.round(phase),phase,1e-6f);
    }
    @Test void wavesVaryBetweenChunksAndStaySmoothAtTheTextureWrap() {
        var tile = WaterSurfaceNormals.texture();
        ByteBuffer normals = tile.rgba8();
        int size = tile.width();
        int chunk = size * 16 / WaterSurfaceNormals.PERIOD_BLOCKS;
        double chunkDifference = 0, adjacentDifference = 0, wrapDifference = 0;
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                int center = 4 * (z * size + x);
                chunkDifference += difference(normals, center, 4 * (z * size + (x + chunk) % size));
                chunkDifference += difference(normals, center, 4 * (((z + chunk) % size) * size + x));
                adjacentDifference += difference(normals, center, 4 * (z * size + (x + 1) % size));
                adjacentDifference += difference(normals, center, 4 * (((z + 1) % size) * size + x));
            }
            wrapDifference += difference(normals, 4 * z * size, 4 * (z * size + size - 1));
            wrapDifference += difference(normals, 4 * z, 4 * ((size - 1) * size + z));
        }
        assertTrue(chunkDifference > 10 * adjacentDifference, "The former chunk repeat must not survive");
        assertTrue(wrapDifference / size < 1.5 * adjacentDifference / (size * size),
                "A tile wrap should look like an ordinary texel step");
    }

    private static int difference(ByteBuffer normals, int a, int b) {
        int x = Byte.toUnsignedInt(normals.get(a)) - Byte.toUnsignedInt(normals.get(b));
        int z = Byte.toUnsignedInt(normals.get(a + 1)) - Byte.toUnsignedInt(normals.get(b + 1));
        return x * x + z * z;
    }
}
