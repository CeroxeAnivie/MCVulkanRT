package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import static org.junit.jupiter.api.Assertions.*;

class TerrainAlbedoTest {
    @Test void ownedRtCopyKeepsAuthoredTintWithoutChangingRasterOrOtherAttributes() {
        try (var source = new ByteBufferBuilder(224)) {
            long memory = source.reserve(224);
            MemoryUtil.memSet(memory, 0, 224);
            for (int vertex = 0; vertex < 8; vertex++) {
                MemoryUtil.memPutFloat(memory + vertex * 28L, vertex);
                MemoryUtil.memPutInt(memory + vertex * 28L + 12, 0xff183020);
                MemoryUtil.memPutFloat(memory + vertex * 28L + 16, .25f);
                MemoryUtil.memPutInt(memory + vertex * 28L + 24, 0x00f00080);
            }
            try (var data = new MeshData(source.build(), new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK, 8, 12, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                var rt = TerrainMesh.copy(data, ChunkSectionLayer.SOLID,
                        new int[]{0, 0xff40a020, 0xff40a020, 0xff40a020, 0xff40a020});
                ByteBuffer raster = data.vertexBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
                for (int vertex = 0; vertex < 8; vertex++) {
                    assertEquals(0xff183020, raster.getInt(vertex * 28 + 12));
                    assertEquals(vertex < 4 ? 0xff20a040 : 0xff183020, rt.vertices().getInt(vertex * 28 + 12));
                    assertEquals(vertex, rt.vertices().getFloat(vertex * 28));
                    assertEquals(.25f, rt.vertices().getFloat(vertex * 28 + 16));
                    assertEquals(0x00f00080, rt.vertices().getInt(vertex * 28 + 24));
                }
            }
        }
    }

    @Test void preservesDistinctAuthoredVertexColorsAndRejectsInvalidSidecars() {
        var vertices = ByteBuffer.allocate(112).order(ByteOrder.LITTLE_ENDIAN);
        TerrainAlbedo.apply(vertices, 4, new int[]{0, 0xff123456, 0x80224466, 0xffabcdef, 0xff000000});
        assertEquals(0xff563412, vertices.getInt(12));
        assertEquals(0x80664422, vertices.getInt(40));
        assertEquals(0xffefcdab, vertices.getInt(68));
        assertEquals(0xff000000, vertices.getInt(96));
        assertThrows(IllegalArgumentException.class, () -> TerrainAlbedo.apply(vertices, 4, new int[]{0, -1}));
        assertThrows(IllegalArgumentException.class, () -> TerrainAlbedo.apply(vertices, 4, new int[]{1, -1, -1, -1, -1}));
    }

    @Test void captureScopeRestoresAfterNestedCallsAndFailure() {
        assertNull(TerrainAlbedo.current());
        Integer outer = TerrainAlbedo.enter(0xff12ab34);
        try {
            assertThrows(IllegalStateException.class, () -> {
                Integer inner = TerrainAlbedo.enter(-1);
                try { throw new IllegalStateException(); }
                finally { TerrainAlbedo.exit(inner); }
            });
            assertEquals(0xff12ab34, TerrainAlbedo.current());
        } finally { TerrainAlbedo.exit(outer); }
        assertNull(TerrainAlbedo.current());
    }
}
