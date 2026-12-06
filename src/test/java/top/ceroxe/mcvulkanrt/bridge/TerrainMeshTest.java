package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import org.junit.jupiter.api.Test;
import java.lang.foreign.MemorySegment;
import org.lwjgl.system.MemoryUtil;
import static org.junit.jupiter.api.Assertions.*;

class TerrainMeshTest {
    @Test void partialOrSkewedFacesRetainTheirActualGaps() {
        for (float[] face : new float[][]{
                {0,0,0, 0,.5f,0, 1,.5f,0, 1,0,0},
                {0,0,0, 0,1,0, 1,1,0, 1,0,.0625f},
                {0,0,0, 1,1,0, 1,1,0, 1,0,0}}) {
            float[] before = face.clone();
            TerrainRayEdges.overlapUnitFace(face, 0);
            assertArrayEquals(before, face);
        }
    }

    @Test void rasterOnlyWaterQuadsAreOmittedWithoutChangingOtherSurfaces() {
        int stride = 28;
        var source = java.nio.ByteBuffer.allocate(16 * stride).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int vertex = 0; vertex < 16; vertex++) source.putFloat(vertex * stride, vertex);
        var rasterOnly = new java.util.BitSet();
        rasterOnly.set(0);
        rasterOnly.set(2);
        var emissive = new java.util.BitSet();
        emissive.set(12, 16);
        var layer = net.minecraft.client.renderer.chunk.ChunkSectionLayer.TRANSLUCENT;
        var rayMesh = TerrainMesh.copyRayQuads(source, 16, layer, rasterOnly, emissive);
        assertEquals(8, rayMesh.vertexCount);
        assertEquals(12, rayMesh.indexCount());
        var vertices = rayMesh.vertices();
        for (int vertex = 0; vertex < 8; vertex++) {
            assertEquals(vertex < 4 ? vertex + 4 : vertex + 8, vertices.getFloat(vertex * stride));
            assertEquals(vertex >= 4, rayMesh.emissiveVertex(vertex));
        }
        assertEquals(0, source.position());
        assertEquals(8, source.getFloat(8 * stride));
        rasterOnly.set(0, 4);
        assertNull(TerrainMesh.copyRayQuads(source, 16, layer, rasterOnly, null));
    }

    @Test void translucentLayerRetainsTintAndAtlasCoordinatesForOpticalMaterials() {
        try (var buffer = new ByteBufferBuilder(112)) {
            long vertices = buffer.reserve(112);
            MemoryUtil.memSet(vertices, 0, 112);
            int tint = 0x8060a0ff;
            for (int i = 0; i < 4; i++) {
                MemoryUtil.memPutFloat(vertices + i * 28L, i & 1);
                MemoryUtil.memPutFloat(vertices + i * 28L + 4, i >> 1);
                MemoryUtil.memPutInt(vertices + i * 28L + 12, tint);
                MemoryUtil.memPutFloat(vertices + i * 28L + 16, .25f + (i & 1) * .5f);
                MemoryUtil.memPutFloat(vertices + i * 28L + 20, .25f + (i >> 1) * .5f);
            }
            try (var data = new MeshData(buffer.build(), new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK, 4, 6, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                var snapshot = TerrainMesh.copy(data, net.minecraft.client.renderer.chunk.ChunkSectionLayer.TRANSLUCENT);
                var packed = snapshot.vertices();
                assertEquals(28, snapshot.vertexStride());
                assertTrue(snapshot.textured());
                for (int i = 0; i < 4; i++) {
                    assertEquals(tint, packed.getInt(i * 28 + 12));
                    assertEquals(.25f + (i & 1) * .5f, packed.getFloat(i * 28 + 16));
                    assertEquals(.25f + (i >> 1) * .5f, packed.getFloat(i * 28 + 20));
                }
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
        assertTrue(snapshot.hasOpaqueAppearance());
        assertTrue(snapshot.hasOpaqueColors());
        assertEquals(192, snapshot.ownedArrayBytes());
        assertTrue(snapshot.sharesOpaquePositions());
        assertTrue(snapshot.hasAtlasCenters());
        assertEquals(0x12121212, Float.floatToRawIntBits(snapshot.atlasCenterU(0)));
        assertEquals(0x12121212, Float.floatToRawIntBits(snapshot.atlasCenterV(0)));
        assertEquals(0x12121212, Float.floatToRawIntBits(snapshot.atlasCenterU(1)));
        assertEquals(0x12121212, Float.floatToRawIntBits(snapshot.atlasCenterV(1)));
        assertEquals(0x12121212, Float.floatToRawIntBits(snapshot.opaqueAtlasUv(7,1)));
        assertEquals(0xff121212, snapshot.opaqueColor(7));
        var asset=snapshot.shadowAsset(75,expected,new long[]{1,1,1,1});
        assertEquals(MemorySegment.ofBuffer(snapshot.shadowPositions()),MemorySegment.ofBuffer(asset.positions()),
                "API must share the same immutable compiled position region");
        for(int vertex=0;vertex<snapshot.vertexCount;vertex++)for(int axis=0;axis<3;axis++)
            assertEquals(snapshot.vertices().getInt(vertex*16+axis*4),Float.floatToRawIntBits(asset.positions().get(vertex*3+axis)));
        assertTrue(snapshot.sameOpaqueVertices(snapshot));
        var changedUv = snapshotBytes();
        java.nio.ByteBuffer.wrap(changedUv).order(java.nio.ByteOrder.nativeOrder()).putFloat(16, 1f);
        var changedSnapshot = opaqueSnapshot(changedUv);
        assertFalse(snapshot.sameOpaqueVertices(changedSnapshot), "atlas-center changes invalidate opaque reuse");

        assertEquals(16, snapshot.vertexStride());
        assertEquals(0x12121212, snapshot.vertices().getInt(snapshot.lightOffset()));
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

    private static byte[] snapshotBytes() {
        var bytes = new byte[224];
        java.util.Arrays.fill(bytes, (byte) 0x12);
        return bytes;
    }

    private static TerrainMesh opaqueSnapshot(byte[] bytes) {
        try (var buffer = new ByteBufferBuilder(bytes.length)) {
            long address = buffer.reserve(bytes.length);
            MemoryUtil.memCopy(bytes, address, 0, bytes.length);
            try (var data = new MeshData(buffer.build(), new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK, 8, 12, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                return TerrainMesh.copy(data, false);
            }
        }
    }
}
