package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import static org.junit.jupiter.api.Assertions.*;

class TerrainMeshTest {
    @Test void implicitNativeQuadsKeepTopologyWithoutOwnedIndexArray() {
        TerrainMesh snapshot;
        try (var buffer = new ByteBufferBuilder(224)) {
            MemoryUtil.memSet(buffer.reserve(224), 0x12, 224);
            try (var data = new MeshData(buffer.build(), new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK, 8, 12, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                snapshot = TerrainMesh.copy(data, false);
            }
        }
        int[] expected = {0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4};
        assertEquals(expected.length, snapshot.indexCount());
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], snapshot.index(i));
        assertEquals(224, snapshot.ownedArrayBytes());
        assertEquals(0x12, snapshot.vertices().get(0));
        assertThrows(IndexOutOfBoundsException.class, () -> snapshot.index(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> snapshot.index(12));
    }
}
