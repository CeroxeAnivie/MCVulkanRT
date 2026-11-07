package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MeshConverterTest {
    @Test void translucentLayerCannotBecomeAnOpaqueOrAlphaTestedShadow() {
        var translucent=java.util.Arrays.stream(net.minecraft.client.renderer.chunk.ChunkSectionLayer.values())
                .filter(net.minecraft.client.renderer.chunk.ChunkSectionLayer::translucent).findFirst().orElseThrow();
        for(boolean textureOpaque:new boolean[]{false,true})
            assertEquals(top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.TRANSLUCENT,
                    MeshConverter.meshBlend(translucent,textureOpaque));
        assertEquals(top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.OPAQUE,
                MeshConverter.meshBlend(net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID,true));
        assertEquals(top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.MASKED,
                MeshConverter.meshBlend(net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID,false));
        assertEquals(top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.MASKED,
                MeshConverter.meshBlend(net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT,true));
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
