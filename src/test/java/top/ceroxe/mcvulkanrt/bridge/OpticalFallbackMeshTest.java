package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import java.nio.ByteBuffer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OpticalFallbackMeshTest {
    @ParameterizedTest
    @EnumSource(IndexType.class)
    void overlappingModelsReorderWithoutRecompilingTheirSection(IndexType type) {
        var centers = new CompactVectorArray(2);
        centers.set(0, 2, 3, 4);
        centers.set(1, 2, 3, 12);
        var sortState = new MeshData.SortState(centers, type);
        var draw = new OpticalFallbackMesh.Draw(new byte[0], null, 12, type, sortState, null);

        assertArrayEquals(new int[]{4, 5, 6, 6, 7, 4, 0, 1, 2, 2, 3, 0}, indicesAt(draw, 0));
        assertArrayEquals(new int[]{0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4}, indicesAt(draw, 16));
    }

    private static int[] indicesAt(OpticalFallbackMesh.Draw draw, float cameraZ) {
        var output = ByteBuffer.allocate(draw.indexBytes());
        draw.writeIndices(output, 2, 3, cameraZ);
        assertEquals(output.capacity(), output.position());
        output.flip();
        var indices = new int[draw.count()];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = draw.type() == IndexType.SHORT ? Short.toUnsignedInt(output.getShort()) : output.getInt();
        }
        return indices;
    }
}
