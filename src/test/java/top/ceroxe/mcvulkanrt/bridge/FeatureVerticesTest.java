package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FeatureVerticesTest {
    @Test void uniformMaterialsStayImmutableAcrossLengthAndMaterialCollisions(){
        var first=FeatureVertices.uniformMaterials(8,1);
        assertSame(first,FeatureVertices.uniformMaterials(8,1));
        var other=FeatureVertices.uniformMaterials(8,129);
        assertNotSame(first,other);
        for(long id:other)assertEquals(129,id);
        for(long id:first)assertEquals(1,id);
        assertEquals(9,FeatureVertices.uniformMaterials(9,1).length);
        assertNotSame(FeatureVertices.uniformMaterials(4097,1),FeatureVertices.uniformMaterials(4097,1));
    }
    private static final VertexFormat POSITION=VertexFormat.builder(0)
            .addAttribute("Position",GpuFormat.RGB32_FLOAT).build();
    private static final VertexFormat ATTRIBUTES=VertexFormat.builder(0)
            .addAttribute("Position",GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0",GpuFormat.RG32_FLOAT)
            .addAttribute("Color",GpuFormat.RGBA8_UNORM)
            .addAttribute("UV2",GpuFormat.RG16_SINT)
            .addAttribute("Normal",GpuFormat.RGBA8_SNORM).build();

    @Test void rangeDecodeStartsAtVertexOffsetAndAppliesCameraOrigin(){
        var source=ByteBuffer.allocate(6*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<6;vertex++)source.putFloat(vertex).putFloat(vertex+1).putFloat(vertex+2);
        source.flip();

        var decoded=FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,3,3,10,20,30);

        assertArrayEquals(new float[]{13,24,35,14,25,36,15,26,37},decoded.positions());
        assertArrayEquals(new int[]{0,1,2},decoded.indices());
    }

    @Test void rangeDecodeRespectsSourcePositionAndRejectsTruncatedRange(){
        var source=ByteBuffer.allocate(4*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<4;vertex++)source.putFloat(vertex).putFloat(0).putFloat(0);
        source.flip();
        source.position(12);

        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,3,0,0,0);

        assertArrayEquals(new float[]{1,0,0,2,0,0,3,0,0},decoded.positions());
        assertThrows(IllegalArgumentException.class,()->FeatureVertices.decodeRange(
                source,POSITION,PrimitiveTopology.TRIANGLES,1,3,0,0,0));
    }

    @Test void quadIndicesKeepMinecraftWinding(){
        var source=ByteBuffer.allocate(4*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<4;vertex++)source.putFloat(vertex).putFloat(0).putFloat(0);
        source.flip();

        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.QUADS,4,0,0,0);

        assertArrayEquals(new int[]{0,1,2,2,3,0},decoded.indices());
    }

    @Test void immutableFaceNormalsReuseExactWordsAndKeepWritableViewsPrivate(){
        var bytes=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++)bytes.putInt(i*4,127);
        for(int i=4;i<8;i++)bytes.putInt(i*4,127<<8);
        var a=PackedFeatureAttribute.decode(PackedFeatureAttribute.Kind.NORMAL,bytes,0,4,0,8,4,null);
        var b=PackedFeatureAttribute.decode(PackedFeatureAttribute.Kind.NORMAL,bytes,0,4,0,8,4,null);
        var shared=a.immutableMeshValues();
        assertSame(shared,b.immutableMeshValues());
        assertArrayEquals(new float[]{1,0,0, 1,0,0, 1,0,0, 1,0,0, 0,1,0, 0,1,0, 0,1,0, 0,1,0},shared);
        assertNotSame(shared,b.expanded());
        bytes.putInt(16,127<<16);
        var seam=PackedFeatureAttribute.decode(PackedFeatureAttribute.Kind.NORMAL,bytes,0,4,0,8,4,null);
        assertEquals(1f,seam.immutableMeshValues()[14]);
        assertEquals(0f,shared[14]);
    }

    @Test void repeatedDecodeKeepsImplicitTriangleIndicesEquivalent(){
        var source=ByteBuffer.allocate(6*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<6;vertex++)source.putFloat(vertex).putFloat(vertex+1).putFloat(vertex+2);
        source.flip();

        var first=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,6,0,0,0);
        var second=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,6,0,0,0);

        assertTrue(first.sameRtxptContent(second));
        assertArrayEquals(new int[]{0,1,2,3,4,5},first.indices());
        assertNotSame(first.indices(),second.indices());
        assertEquals(168,first.bytes());
    }

    @Test void generatedIndexCountDoesNotMaterializeIndices(){
        var source=ByteBuffer.allocate(4*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<4;vertex++)source.putFloat(vertex).putFloat(0).putFloat(0);
        source.flip();

        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.QUADS,4,0,0,0);

        assertEquals(6,decoded.indexCount());
    }

    @Test void decodedRangeComparisonReusesOnlyExactAttributesAndOrigin(){
        var source=ByteBuffer.allocate(3*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<3;vertex++)source.putFloat(vertex).putFloat(vertex+1).putFloat(vertex+2);
        source.flip();
        var decoded=FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,6);

        assertSame(decoded,FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,6,decoded));
        assertNotSame(decoded,FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,7,decoded));
        source.putFloat(12,99);
        var changed=FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,6,decoded);
        assertNotSame(decoded,changed);
        assertArrayEquals(new float[]{4,6,8,103,7,9,6,8,10},changed.positions());
        assertEquals(5,decoded.positions()[3]);
    }

    @Test void movingVerticesReuseUnchangedAttributesAndCopyOnlyChangedArrays(){
        int stride=ATTRIBUTES.getVertexSize();
        var source=ByteBuffer.allocate(3*stride).order(ByteOrder.LITTLE_ENDIAN);
        int position=ATTRIBUTES.getElement("Position").offset();
        int uv=ATTRIBUTES.getElement("UV0").offset();
        int color=ATTRIBUTES.getElement("Color").offset();
        int light=ATTRIBUTES.getElement("UV2").offset();
        int normal=ATTRIBUTES.getElement("Normal").offset();
        for(int vertex=0;vertex<3;vertex++){
            int base=vertex*stride;
            source.putFloat(base+position,vertex).putFloat(base+position+4,vertex+1).putFloat(base+position+8,vertex+2);
            source.putFloat(base+uv,vertex*.25f).putFloat(base+uv+4,vertex*.5f);
            source.putInt(base+color,0xffaabbcc);
            source.putShort(base+light,(short)120).putShort(base+light+2,(short)180);
            source.put(base+normal,(byte)0).put(base+normal+1,(byte)127).put(base+normal+2,(byte)-127).put(base+normal+3,(byte)0);
        }
        source.limit(3*stride);

        var first=FeatureVertices.decodeRange(source,ATTRIBUTES,PrimitiveTopology.TRIANGLES,0,3,0,0,0);
        for(int vertex=0;vertex<3;vertex++)source.putFloat(vertex*stride+position,vertex+10);
        var moved=FeatureVertices.decodeRange(source,ATTRIBUTES,PrimitiveTopology.TRIANGLES,0,3,0,0,0,first);

        assertNotSame(first.positions(),moved.positions());
        assertSame(first.uv(),moved.uv());
        assertSame(first.light(),moved.light());
        assertSame(first.normals(),moved.normals());
        assertSame(first.colors(),moved.colors());
        assertEquals(10,moved.positions()[0]);

        source.putFloat(stride+uv,0.875f);
        var changedUv=FeatureVertices.decodeRange(source,ATTRIBUTES,PrimitiveTopology.TRIANGLES,0,3,0,0,0,moved);
        assertSame(moved.positions(),changedUv.positions());
        assertNotSame(moved.uv(),changedUv.uv());
        assertEquals(.25f,moved.uv()[2]);
        assertEquals(.875f,changedUv.uv()[2]);
        assertSame(moved.light(),changedUv.light());
        assertSame(moved.normals(),changedUv.normals());
        assertSame(moved.colors(),changedUv.colors());
    }

    @Test void localBoundsAreCopiedWithoutExposingTheCachedArray(){
        var source=ByteBuffer.allocate(3*12).order(ByteOrder.LITTLE_ENDIAN);
        source.putFloat(-2).putFloat(4).putFloat(1).putFloat(3).putFloat(-1).putFloat(8).putFloat(0).putFloat(2).putFloat(-4).flip();
        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,3,0,0,0);
        var bounds=new double[6];decoded.copyLocalBounds(bounds);
        assertArrayEquals(new double[]{-2,-1,-4,3,4,8},bounds);
        bounds[0]=100;
        decoded.copyLocalBounds(bounds);
        assertEquals(-2,bounds[0]);
    }

    @Test void retainedTranslationHonorsByteRangeAndNeverChangesOrdinaryDecodeCoordinates(){
        var source=ByteBuffer.allocate(12+6*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<6;i++){
            int at=12+i*12;source.putFloat(at,10+i).putFloat(at+4,20+i).putFloat(at+8,30+i);
        }
        source.position(12).order(ByteOrder.BIG_ENDIAN);
        var translation=new FeatureVertices.Translation(16,0,0);
        var local=FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,3,3,.5,0,0,null,translation);
        assertArrayEquals(new float[]{0,0,0,1,1,1,2,2,2},local.positions());
        assertEquals(13.5f,translation.x);assertEquals(23f,translation.y);assertEquals(33f,translation.z);
        var ordinary=FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,3,3,.5,0,0);
        assertArrayEquals(new float[]{13.5f,23,33,14.5f,24,34,15.5f,25,35},ordinary.positions());
        assertEquals(12,source.position());assertEquals(ByteOrder.BIG_ENDIAN,source.order());
    }
}
