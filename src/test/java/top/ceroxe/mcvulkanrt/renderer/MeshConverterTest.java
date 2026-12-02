package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MeshConverterTest {
    @Test void immutableQuadPrefixesSurviveCacheGrowth() {
        var channels = new TerrainQuadChannels();
        var first = channels.indices(6);
        var threeTriangles = channels.materials(3);
        var extended = channels.indices(30);
        channels.materials(12);
        assertEquals(6, first.remaining());
        assertEquals(3, threeTriangles.remaining());
        int[] pattern = {0, 1, 2, 2, 3, 0};
        for (int i = 0; i < extended.remaining(); i++) {
            assertEquals(i / 6 * 4 + pattern[i % 6], extended.get(i));
            if (i < 6) assertEquals(extended.get(i), first.get(i));
        }
        for (int i = 0; i < threeTriangles.remaining(); i++) assertEquals(1, threeTriangles.get(i));
        assertTrue(first.isReadOnly());
        assertTrue(threeTriangles.isReadOnly());
    }

    @Test void blockVertexAbiAndPackedColorArePreserved() {
        ByteBuffer bytes = ByteBuffer.allocate(3 * 28).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 3; i++) {
            bytes.putFloat(i).putFloat(2).putFloat(-3);
            bytes.put((byte)0x12).put((byte)0x34).put((byte)0x56).put((byte)0x78);
            bytes.putFloat(.25f).putFloat(.75f).putShort((short)128).putShort((short)240);
        }
        var mesh = MeshConverter.decode(3, bytes, 3, 3, i -> i, 7);
        assertEquals(0x78563412, mesh.vertexColorsRgba8().get(0));
        assertEquals(.25f, mesh.textureCoordinates().get(0));
        assertEquals(128 / 240f, mesh.lightmapCoordinates().get(0));
        assertEquals(1, mesh.lightmapCoordinates().get(1));
        assertEquals(7, mesh.triangleMaterialIds().get(0));
        assertEquals(2, mesh.positions().get(6));
        var shadow = MeshConverter.decode(4, bytes, 3, 3, i -> i, 7, null, false);
        assertFalse(shadow.vertexColorsRgba8().hasRemaining(), "Native color must not be duplicated for shadows");
        assertFalse(shadow.textureCoordinates().hasRemaining(), "Opaque shadows do not sample color UVs");
        assertEquals(mesh.positions(), shadow.positions());
        assertEquals(mesh.lightmapCoordinates(), shadow.lightmapCoordinates());
        assertEquals(mesh.triangleIndices(), shadow.triangleIndices());
        assertEquals(mesh.triangleMaterialIds(), shadow.triangleMaterialIds());
    }
}
