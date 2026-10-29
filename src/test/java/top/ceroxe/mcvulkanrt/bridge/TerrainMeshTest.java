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
    @Test void recompilationDeduplicationIncludesEveryAttributeAndLayer() {
        var original=quadSnapshot(0,-1,false);
        var duplicate=quadSnapshot(0,-1,false);
        assertNotEquals(original.id,duplicate.id);
        assertTrue(original.sameContent(duplicate));
        assertTrue(duplicate.sameContent(original));
        assertFalse(original.sameContent(null));
        for(int byteOffset:new int[]{0,12,16,24,26,27,111})
            assertFalse(original.sameContent(quadSnapshot(0,byteOffset,false)),"Changed vertex byte "+byteOffset+" must be submitted");
        assertFalse(original.sameContent(quadSnapshot(0,-1,true)),"Cutout and solid material roles differ");
    }
    private static TerrainMesh quadSnapshot(int fill,int changedByte,boolean cutout) {
        try(var buffer=new ByteBufferBuilder(112)) {
            long memory=buffer.reserve(112);MemoryUtil.memSet(memory,fill,112);
            if(changedByte>=0) MemoryUtil.memPutByte(memory+changedByte,(byte)(fill+1));
            try(var data=new MeshData(buffer.build(),new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK,4,6,PrimitiveTopology.QUADS,IndexType.SHORT))) {
                return TerrainMesh.copy(data,cutout);
            }
        }
    }
    @Test void receiverBoundsIncludeCustomVerticesOutsideTheirSection() {
        try (var buffer = new ByteBufferBuilder(112)) {
            long vertices = buffer.reserve(112);
            MemoryUtil.memSet(vertices, 0, 112);
            float[] positions = {-40, -9, -1, 48, -9, -1, 48, 35, 33, -40, 35, 33};
            for (int i = 0; i < 4; i++) for (int axis = 0; axis < 3; axis++) {
                MemoryUtil.memPutFloat(vertices + i * 28L + axis * 4L, positions[i * 3 + axis]);
            }
            try (var data = new MeshData(buffer.build(), new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK, 4, 6, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                var snapshot = TerrainMesh.copy(data, false);
                assertEquals(-40, snapshot.minX); assertEquals(48, snapshot.maxX);
                assertEquals(-9, snapshot.minY); assertEquals(35, snapshot.maxY);
                assertEquals(-1, snapshot.minZ); assertEquals(33, snapshot.maxZ);
            }
        }
    }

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
        var opaque = snapshot.section(16, -64, -16, 1);
        assertSame(opaque, snapshot.section(16, -64, -16, 1));
        var fade = snapshot.section(16, -64, -16, .5f);
        assertSame(fade, snapshot.section(16, -64, -16, .5f));
        assertSame(opaque, snapshot.section(16, -64, -16, 1));
        assertEquals(.5f, fade.visibility());
    }
}
