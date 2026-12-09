package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static top.ceroxe.mcvulkanrt.bridge.PackedFeatureAttribute.Kind.*;

class PackedFeatureAttributeTest {
    @Test void immutableExportSurvivesGlobalSlotEvictionAndKeepsWritableViewsSeparate(){
        var bytes=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        var first=PackedFeatureAttribute.decode(NORMAL,bytes,0,4,0,4,4,null);
        var published=first.immutableMeshValues();
        // These canonical words collide in the bounded face table for four normals.
        for(int i=0;i<4;i++)bytes.putInt(i*4,256);
        PackedFeatureAttribute.decode(NORMAL,bytes,0,4,0,4,4,null).immutableMeshValues();
        assertSame(published,first.immutableMeshValues());
        for(int i=0;i<4;i++)bytes.putInt(i*4,0);
        var fresh=PackedFeatureAttribute.decode(NORMAL,bytes,0,4,0,4,4,null).immutableMeshValues();
        assertNotSame(published,fresh);
        var writable=first.expanded();assertNotSame(published,writable);writable[0]=42;
        assertEquals(0,published[0]);assertSame(published,first.immutableMeshValues());
    }

    @Test void largePerCornerChannelsExpandOnceAndNeverBorrowAPublicWritableArray(){
        int count=1024;var bytes=ByteBuffer.allocate(count*4).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<count;i++)bytes.putInt(i*4,i&127);
        var packed=PackedFeatureAttribute.decode(NORMAL,bytes,0,4,0,count,4,null);
        var writable=packed.expanded();var published=packed.immutableMeshValues();
        assertArrayEquals(writable,published);assertNotSame(writable,published);
        assertSame(published,packed.immutableMeshValues());
        writable[3]=42;assertEquals(1/127f,published[3]);
        assertEquals(java.util.Arrays.hashCode(published),packed.valueHash());
    }

    private static final VertexFormat FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT).addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("UV2", GpuFormat.RG16_SINT).addAttribute("Normal", GpuFormat.RGBA8_SNORM).build();

    @Test void everyNativeComponentExportsTheSameFloatBitsAsScalarDecode() {
        int count = 65536;
        var data = ByteBuffer.allocate(count * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            data.putShort((short)i).putShort((short)~i);
            data.put((byte)i).put((byte)(i + 1)).put((byte)~i).put((byte)(i >> 8));
        }
        var light = PackedFeatureAttribute.decode(LIGHT, data, 0, 8, 0, count, 4, null).expanded();
        var normals = PackedFeatureAttribute.decode(NORMAL, data, 0, 8, 4, count, 4, null).expanded();
        for (int i = 0; i < count; i++) {
            for (int a = 0; a < 2; a++) assertBits(scalarLight(data, i * 8 + a * 2), light[i * 2 + a]);
            for (int a = 0; a < 3; a++) assertBits(scalarNormal(data, i * 8 + 4 + a), normals[i * 3 + a]);
        }
    }

    @Test void usesOnlyAsManyKeysAsNeededAndSnapshotsOutliveTheNativeBuffer() {
        for (int corners : new int[]{3, 4}) {
            for (var kind : PackedFeatureAttribute.Kind.values()) {
                int count = 2 * corners;
                var data = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.LITTLE_ENDIAN);
                var constant = PackedFeatureAttribute.decode(kind, data, 0, 4, 0, count, corners, null);
                assertEquals(0, constant.packedBytes());
                for (int i = corners; i < count; i++) data.putInt(i * 4, 65);
                var flat = PackedFeatureAttribute.decode(kind, data, 0, 4, 0, count, corners, constant);
                assertEquals(2 * Integer.BYTES, flat.packedBytes());
                assertSame(flat, PackedFeatureAttribute.decode(kind, data, 0, 4, 0, count, corners, flat));
                data.putInt((count - 1) * 4, 66);
                var mixed = PackedFeatureAttribute.decode(kind, data, 0, 4, 0, count, corners, flat);
                assertEquals(count * Integer.BYTES, mixed.packedBytes());
                assertSame(mixed, PackedFeatureAttribute.decode(kind, data, 0, 4, 0, count, corners, mixed));
                data.putInt((count - 1) * 4, 65);
                assertTrue(flat.same(PackedFeatureAttribute.decode(kind, data, 0, 4, 0, count, corners, mixed)));
                assertFalse(flat.same(mixed));
                assertEquals(0f, constant.expanded()[(count - 1) * kind.width]);
                float divisor = kind == LIGHT ? 240f : 127f;
                assertBits(65 / divisor, flat.expanded()[(count - 1) * kind.width]);
                assertBits(66 / divisor, mixed.expanded()[(count - 1) * kind.width]);
            }
        }
    }

    @Test void canonicalComparisonIgnoresPaddingAndSaturationButSeesLastCornerChanges() {
        int stride = FORMAT.getVertexSize();
        int lm = FORMAT.getElement("UV2").offset(), norm = FORMAT.getElement("Normal").offset();
        var data = ByteBuffer.allocate(stride * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            data.putInt(i * stride + lm, 0xffff00f0).putInt(i * stride + norm, 0x00808080);
        }
        var first = FeatureVertices.decode(data, FORMAT, PrimitiveTopology.QUADS, 4, 0, 0, 0);
        data.putInt(3 * stride + lm, 0x00f0ffff).putInt(3 * stride + norm, 0x77818181);
        assertSame(first, FeatureVertices.decodeRange(data, FORMAT, PrimitiveTopology.QUADS, 0, 4, 0, 0, 0, first));
        data.putInt(3 * stride + lm, 0x00afffff);
        var dim = FeatureVertices.decodeRange(data, FORMAT, PrimitiveTopology.QUADS, 0, 4, 0, 0, 0, first);
        assertTrue(first.sameRtxptContent(dim));
        assertFalse(first.same(dim));
        data.putInt(3 * stride + norm, 0x77818182);
        var tilted = FeatureVertices.decodeRange(data, FORMAT, PrimitiveTopology.QUADS, 0, 4, 0, 0, 0, dim);
        assertFalse(dim.sameRtxptContent(tilted));
        assertSame(dim.light(), tilted.light());
        assertSame(first.normals(), dim.normals());
    }

    @Test void atlasSplitExpandsIntoFinalVertexOrderAndDirectExportUsesTheOriginalOrder() throws Exception {
        int stride = FORMAT.getVertexSize(), prefix = 9;
        int start = prefix + stride;
        int uv = FORMAT.getElement("UV0").offset(), lm = FORMAT.getElement("UV2").offset();
        int norm = FORMAT.getElement("Normal").offset();
        var data = ByteBuffer.allocateDirect(start + 4 * stride).order(ByteOrder.LITTLE_ENDIAN);
        float[] u = {.5f, 0, .5f, 1}, expectedLight = new float[8], expectedNormals = new float[12];
        for (int i = 0; i < 4; i++) {
            int base = start + i * stride;
            data.putFloat(base, i == 1 || i == 2 ? 1 : 0).putFloat(base + 4, i >= 2 ? 1 : 0);
            data.putFloat(base + uv, u[i]);
            data.putShort(base + lm, (short)(20 * i)).putShort(base + lm + 2, (short)(240 - i));
            data.putInt(base + norm, 0x40a07f80 + i * 0x02010403);
            for (int a = 0; a < 2; a++) expectedLight[2 * i + a] = scalarLight(data, base + lm + 2 * a);
            for (int a = 0; a < 3; a++) expectedNormals[3 * i + a] = scalarNormal(data, base + norm + a);
        }
        var source = FeatureVertices.decodeRange(data.position(prefix).order(ByteOrder.BIG_ENDIAN), FORMAT,
                PrimitiveTopology.QUADS, 1, 4, 0, 0, 0);
        assertEquals(prefix, data.position());
        assertEquals(ByteOrder.BIG_ENDIAN, data.order());
        assertEquals(52 * 4 + 6 * Integer.BYTES, source.bytes());
        for (int at = start; at < data.limit(); at++) data.put(at, (byte)0);
        try (var atlas = new AtlasReader()) {
            var tiles = AtlasTestAccess.stage(atlas, 20, 4, null, null);
            var material = new FeatureGeometry.Material(BlockAtlas.TEXTURE_LOCATION, true, false);
            var mesh = atlas.feature(source, material).asset(1);
            int[] split = {0, 1, 2, 2, 3, 0};
            for (int i = 0; i < split.length; i++) {
                for (int a = 0; a < 2; a++) assertBits(expectedLight[split[i] * 2 + a], mesh.lightmapCoordinates().get(i * 2 + a));
                for (int a = 0; a < 3; a++) assertBits(expectedNormals[split[i] * 3 + a], mesh.normals().get(i * 3 + a));
            }
            assertEquals(IntBuffer.wrap(new int[]{0, 1, 2, 3, 4, 5}), mesh.triangleIndices());
            assertEquals(LongBuffer.wrap(new long[]{tiles.left().materialId(true), tiles.right().materialId(true)}), mesh.triangleMaterialIds());
            for (String channel : new String[]{"packedLight", "packedNormals"}) {
                var field = FeatureVertices.class.getDeclaredField(channel);
                field.setAccessible(true);
                var expanded = PackedFeatureAttribute.class.getDeclaredField("expanded");
                expanded.setAccessible(true);
                assertNull(expanded.get(field.get(source)), "Atlas export allocated an intermediate " + channel);
            }
        }
        var direct = source.asset(2, 3);
        assertEquals(FloatBuffer.wrap(expectedLight), direct.lightmapCoordinates());
        assertEquals(FloatBuffer.wrap(expectedNormals), direct.normals());
        var explicit = new FeatureVertices(source.positions(), source.uv(), expectedLight, expectedNormals, source.colors(), source.indices());
        assertTrue(source.same(explicit));
        assertTrue(explicit.same(source));
    }

    private static float scalarLight(ByteBuffer data, int at) {
        return Math.clamp(Short.toUnsignedInt(data.getShort(at)) / 240f, 0f, 1f);
    }
    private static float scalarNormal(ByteBuffer data, int at) {
        return Math.max(-1f, data.get(at) / 127f);
    }
    private static void assertBits(float expected, float actual) {
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual));
    }
}
