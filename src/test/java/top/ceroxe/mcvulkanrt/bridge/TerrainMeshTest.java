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
    static TerrainMesh quadSnapshot(int fill,int changedByte,boolean cutout) {
        return quadSnapshot(fill,changedByte,cutout?net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT
                :net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID);
    }
    static TerrainMesh quadSnapshot(int fill,int changedByte,net.minecraft.client.renderer.chunk.ChunkSectionLayer layer) {
        try(var buffer=new ByteBufferBuilder(112)) {
            long memory=buffer.reserve(112);MemoryUtil.memSet(memory,fill,112);
            if(changedByte>=0) MemoryUtil.memPutByte(memory+changedByte,(byte)(fill+1));
            try(var data=new MeshData(buffer.build(),new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK,4,6,PrimitiveTopology.QUADS,IndexType.SHORT))) {
                return TerrainMesh.copy(data,layer);
            }
        }
    }
    @Test void translucentCaptureAndConversionPreservePerVertexAlphaUvAndNativeLightmap() {
        var translucent=java.util.Arrays.stream(net.minecraft.client.renderer.chunk.ChunkSectionLayer.values())
                .filter(net.minecraft.client.renderer.chunk.ChunkSectionLayer::translucent).findFirst().orElseThrow();
        int[] colors={0x00112233,0x40556677,0x8099aabb,0xffddeeff};
        float[] xyz={0,0,0,1,0,0,1,1,0,0,1,0};
        try(var buffer=new ByteBufferBuilder(112)) {
            long address=buffer.reserve(112);MemoryUtil.memSet(address,0,112);
            for(int v=0;v<4;v++) {
                for(int axis=0;axis<3;axis++)MemoryUtil.memPutFloat(address+v*28+axis*4,xyz[v*3+axis]);
                MemoryUtil.memPutInt(address+v*28+12,colors[v]);
                MemoryUtil.memPutFloat(address+v*28+16,v*.125f);MemoryUtil.memPutFloat(address+v*28+20,v*.25f);
                MemoryUtil.memPutShort(address+v*28+24,(short)(v*16));MemoryUtil.memPutShort(address+v*28+26,(short)(240-v*16));
            }
            try(var data=new MeshData(buffer.build(),new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK,4,6,PrimitiveTopology.QUADS,IndexType.SHORT))) {
                var source=TerrainMesh.copy(data,translucent);
                var asset=top.ceroxe.mcvulkanrt.renderer.MeshConverter.convert(source);
                assertSame(translucent,source.layer);assertFalse(source.cutout);
                for(int v=0;v<4;v++) {
                    assertEquals(colors[v],source.vertices().getInt(v*28+12));
                    assertEquals(colors[v],asset.vertexColorsRgba8().get(v));
                    assertEquals(v*.125f,asset.textureCoordinates().get(v*2));
                    assertEquals(v*.25f,asset.textureCoordinates().get(v*2+1));
                    assertEquals(v*16/240f,asset.lightmapCoordinates().get(v*2));
                    assertEquals((240-v*16)/240f,asset.lightmapCoordinates().get(v*2+1));
                    assertEquals(colors[v],MemoryUtil.memGetInt(address+v*28+12),"RT capture must not alter MC raster colors");
                }
            }
        }
    }
    @Test void nativeFluidBackFaceDoesNotApplyTransmissionTwice() {
        for (var layer : net.minecraft.client.renderer.chunk.ChunkSectionLayer.values()) try(var buffer=new ByteBufferBuilder(224)) {
            long address=buffer.reserve(224);MemoryUtil.memSet(address,0,224);
            float[] xyz={0,0,0,1,0,0,1,1,0,0,1,0};
            for(int vertex=0;vertex<4;vertex++) {
                for(int axis=0;axis<3;axis++)MemoryUtil.memPutFloat(address+vertex*28+axis*4,xyz[vertex*3+axis]);
                MemoryUtil.memPutInt(address+vertex*28+12,0x804080ff);
                MemoryUtil.memPutFloat(address+vertex*28+16,(vertex&1)*.5f);
                MemoryUtil.memPutFloat(address+vertex*28+20,(vertex/2)*.5f);
                MemoryUtil.memPutInt(address+vertex*28+24,0x00f00080);
                MemoryUtil.memCopy(address+vertex*28,address+(4+((4-vertex)&3))*28,28);
            }
            try(var data=new MeshData(buffer.build(),new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK,8,12,PrimitiveTopology.QUADS,IndexType.SHORT))) {
                var source=TerrainMesh.copy(data,layer,null,new int[]{4});
                assertEquals(8,source.vertexCount);assertEquals(6,source.indexCount());
                assertEquals(12,source.rasterIndexCount());
                var fact=source.section(0,0,0,1);
                var selection=new TerrainReceiverSelection();selection.begin();selection.beginSection();
                selection.add(fact,data.drawState().indexCount());
                assertTrue(selection.apply(new TerrainFrame(1,true,java.util.List.of(fact))).complete(),
                        "Native raster count must not be compared to deduplicated RT topology: "+layer);
                var asset=top.ceroxe.mcvulkanrt.renderer.MeshConverter.convert(source);
                assertEquals(2,asset.triangleCount());
                for(int i=0;i<source.indexCount();i++)assertTrue(source.index(i)<4);
                for(int vertex=0;vertex<8;vertex++)
                    assertEquals(0x804080ff,source.vertices().getInt(vertex*28+12));
                assertEquals(224,data.vertexBuffer().remaining());
            }
        }
    }
    @Test void fluidProductionSidecarUsesRawNativeTintWithEmittedAlphaAndNeverChangesRaster() {
        var translucent=java.util.Arrays.stream(net.minecraft.client.renderer.chunk.ChunkSectionLayer.values())
                .filter(net.minecraft.client.renderer.chunk.ChunkSectionLayer::translucent).findFirst().orElseThrow();
        int tint=0x40a0c0e0;float[] xyz={0,0,0,1,0,0,1,1,0,0,1,0};
        for(boolean doubleSided:new boolean[]{false,true})for(float shade:new float[]{1,.5f,.4f}) {
            int count=doubleSided?8:4,bytes=count*28;
            int rasterArgb=(net.minecraft.util.ARGB.scaleRGB(tint,shade)&0x00ffffff)|0x5a000000;
            int rasterRgba=net.minecraft.util.ARGB.toABGR(rasterArgb);
            int rawRgba=net.minecraft.util.ARGB.toABGR((tint&0x00ffffff)|(rasterArgb&0xff000000));
            var tints=new it.unimi.dsi.fastutil.ints.IntArrayList();
            TerrainFaceCopies.captureTint(tints,0,tint,rasterArgb,doubleSided);
            assertEquals(doubleSided?10:5,tints.size());
            try(var buffer=new ByteBufferBuilder(bytes)) {
                long address=buffer.reserve(bytes);MemoryUtil.memSet(address,0,bytes);
                for(int vertex=0;vertex<4;vertex++) {
                    for(int axis=0;axis<3;axis++)MemoryUtil.memPutFloat(address+vertex*28+axis*4,xyz[vertex*3+axis]);
                    MemoryUtil.memPutInt(address+vertex*28+12,rasterRgba);
                    MemoryUtil.memPutInt(address+vertex*28+24,0x00f00080);
                    if(doubleSided)MemoryUtil.memCopy(address+vertex*28,address+(4+((4-vertex)&3))*28,28);
                }
                try(var data=new MeshData(buffer.build(),new MeshData.DrawState(
                        DefaultVertexFormat.BLOCK,count,count/4*6,PrimitiveTopology.QUADS,IndexType.SHORT))) {
                    var rt=TerrainMesh.copy(data,translucent,tints.toIntArray(),doubleSided?new int[]{4}:null);
                    var asset=top.ceroxe.mcvulkanrt.renderer.MeshConverter.convert(rt);
                    assertEquals(6,rt.indexCount(),"One physical face contributes once");
                    for(int vertex=0;vertex<count;vertex++) {
                        assertEquals(rawRgba,rt.vertices().getInt(vertex*28+12));
                        assertEquals(0x5a,rt.vertices().getInt(vertex*28+12)>>>24,"Emitted alpha wins over tint alpha");
                        assertEquals(rasterRgba,MemoryUtil.memGetInt(address+vertex*28+12));
                        assertEquals(0x00f00080,rt.vertices().getInt(vertex*28+24));
                    }
                    for(int vertex=0;vertex<asset.vertexCount();vertex++)assertEquals(rawRgba,asset.vertexColorsRgba8().get(vertex));
                }
            }
        }
    }
    @Test void rtxptDeduplicationIgnoresLightmapButPreservesGeometryTintUvsAndLayer() {
        var original=quadSnapshot(0,-1,false);
        for(int byteOffset:new int[]{24,26,27,111})
            assertTrue(original.sameRtxptContent(quadSnapshot(0,byteOffset,false)));
        for(int byteOffset:new int[]{0,12,16,23})
            assertFalse(original.sameRtxptContent(quadSnapshot(0,byteOffset,false)));
        assertFalse(original.sameRtxptContent(quadSnapshot(0,-1,true)));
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
        assertEquals(224+snapshot.frames().bytes(), snapshot.ownedArrayBytes());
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

    @Test void productionConversionKeepsQuadSharingAndSuppliesCompleteFrames() {
        var snapshot=quadSnapshot(0,-1,false);
        var asset=top.ceroxe.mcvulkanrt.renderer.MeshConverter.convert(snapshot);
        assertEquals(4,asset.vertexCount());
        assertEquals(6,asset.triangleIndices().remaining());
        assertEquals(12,asset.normals().remaining());
        assertEquals(16,asset.tangents().remaining());
        for(int i=0;i<4;i++) {
            assertEquals(1,asset.normals().get(i*3+2));
            for(int axis=0;axis<4;axis++)assertTrue(Float.isFinite(asset.tangents().get(i*4+axis)));
        }
    }
    @Test void splitCornersKeepEveryProductionAttributeAndTriangleMaterial() {
        try(var buffer=new ByteBufferBuilder(112)) {
            long address=buffer.reserve(112);MemoryUtil.memSet(address,0,112);
            float[] xyz={0,0,0,1,0,0,1,1,0,0,1,1};
            for(int v=0;v<4;v++) {
                for(int a=0;a<3;a++)MemoryUtil.memPutFloat(address+v*28+a*4,xyz[v*3+a]);
                MemoryUtil.memPutInt(address+v*28+12,0xff005500|v);
                MemoryUtil.memPutFloat(address+v*28+16,v*.1f);MemoryUtil.memPutFloat(address+v*28+20,v*.2f);
                MemoryUtil.memPutShort(address+v*28+24,(short)(v*16));MemoryUtil.memPutShort(address+v*28+26,(short)240);
            }
            try(var data=new MeshData(buffer.build(),new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK,4,6,PrimitiveTopology.QUADS,IndexType.SHORT))) {
                var source=TerrainMesh.copy(data,true);var asset=top.ceroxe.mcvulkanrt.renderer.MeshConverter.convert(source);
                assertEquals(6,asset.vertexCount());
                for(int v=0;v<6;v++) {
                    int original=source.frames().sourceVertex(v);
                    for(int a=0;a<3;a++)assertEquals(xyz[original*3+a],asset.positions().get(v*3+a));
                    assertEquals(0xff005500|original,asset.vertexColorsRgba8().get(v));
                    assertEquals(original*.1f,asset.textureCoordinates().get(v*2));
                    assertEquals(original*.2f,asset.textureCoordinates().get(v*2+1));
                    assertEquals(original*16/240f,asset.lightmapCoordinates().get(v*2));
                    assertEquals(1,asset.lightmapCoordinates().get(v*2+1));
                }
                for(int t=0;t<2;t++)assertEquals(2,asset.triangleMaterialIds().get(t));
            }
        }
    }
}
