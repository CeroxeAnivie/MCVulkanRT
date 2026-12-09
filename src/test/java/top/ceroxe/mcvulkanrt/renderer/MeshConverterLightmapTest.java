package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;

import static org.junit.jupiter.api.Assertions.*;

class MeshConverterLightmapTest {
    private static ByteBuffer faces(int quads, int packedLight) {
        var bytes = ByteBuffer.allocate(quads * 4 * 28).order(ByteOrder.LITTLE_ENDIAN);
        for (int q = 0; q < quads; q++) {
            for (int corner = 0; corner < 4; corner++) {
                int x = corner == 1 || corner == 2 ? 1 : 0;
                int y = corner >= 2 ? 1 : 0;
                float u = ((q & 1) + x) * .5f;
                if (u == .5f && y != 0) u = Math.nextUp(u);
                bytes.putFloat((q & 15) + x).putFloat((q >> 4) + y).putFloat(corner == 2 ? .125f : -0f);
                bytes.putInt(0x80123456 + corner).putFloat(u).putFloat(y).putInt(packedLight);
            }
        }
        return bytes.flip();
    }

    private static TerrainMesh capture(ByteBuffer bytes, ChunkSectionLayer layer) {
        int count = bytes.remaining() / 28;
        try (var buffer = new ByteBufferBuilder(bytes.remaining())) {
            MemoryUtil.memCopy(bytes.array(), buffer.reserve(bytes.remaining()), 0, bytes.remaining());
            try (var mesh = new MeshData(buffer.build(), new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK, count, count / 4 * 6, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                return TerrainMesh.copy(mesh, layer);
            }
        }
    }

    private static AtlasReader atlas() throws Exception {
        var atlas = new AtlasReader();
        AtlasTestAccess.stage(atlas, 16, 16, null, null);
        return atlas;
    }

    @Test void sharesOnlyTheExactLightChannelAcrossTexturedMeshes() throws Exception {
        var atlas = atlas();
        var bytes = faces(2, 0xffff0025);
        var cutout = capture(bytes, ChunkSectionLayer.CUTOUT);
        var first = MeshConverter.convert(cutout, atlas);
        assertEquals(bytes,cutout.vertices());
        assertEquals(MemorySegment.ofBuffer(first.positions()),MemorySegment.ofBuffer(cutout.shadowPositions()));
        assertEquals(0x80123456,first.vertexColorsRgba8().get(0));
        assertTrue(MeshConverter.sameShadowAssetInputs(first, cutout, atlas));
        assertNotEquals(first.triangleMaterialIds().get(0), first.triangleMaterialIds().get(2));
        bytes.putFloat(0, .375f);
        var translucent = capture(bytes, ChunkSectionLayer.TRANSLUCENT);
        var second = MeshConverter.convert(translucent, atlas);
        assertTrue(MeshConverter.sameShadowAssetInputs(second, translucent, atlas));
        assertNotEquals(first.positions(), second.positions());
        assertEquals(first.vertexColorsRgba8(), second.vertexColorsRgba8());
        assertEquals(MemorySegment.ofBuffer(first.lightmapCoordinates()), MemorySegment.ofBuffer(second.lightmapCoordinates()));
        assertEquals(MemorySegment.ofBuffer(first.triangleIndices()), MemorySegment.ofBuffer(second.triangleIndices()));

        var changed = capture(faces(2, 0x002500ff), ChunkSectionLayer.CUTOUT);
        var replacement = MeshConverter.convert(changed, atlas);
        assertTrue(MeshConverter.sameShadowAssetInputs(replacement, changed, atlas));
        assertEquals(37 / 240f, first.lightmapCoordinates().get(0));
        assertEquals(1f, first.lightmapCoordinates().get(1));
    }

    @Test void opaqueAlphaDoesNotEraseCutoutTintOrReuseAStaleMesh() throws Exception {
        var atlas=atlas();var bytes=faces(1,0x00f00040);
        for(int i=0;i<4;i++)bytes.putInt(i*28+12,-1);
        var untinted=capture(bytes,ChunkSectionLayer.CUTOUT);
        var white=MeshConverter.convert(untinted,atlas);
        assertFalse(white.vertexColorsRgba8().hasRemaining());
        int tint=0xff358a52;bytes.putInt(12,tint);
        var tinted=capture(bytes,ChunkSectionLayer.CUTOUT);var asset=MeshConverter.convert(tinted,atlas);
        assertEquals(tint,asset.vertexColorsRgba8().get(0));
        assertFalse(MeshConverter.sameShadowInputs(untinted,tinted));
        assertFalse(MeshConverter.sameShadowAssetInputs(white,tinted,atlas));
        var general=MeshConverter.decode(1,bytes,4,6,tinted::index,1,atlas.mapping(tinted),false);
        assertEquals(asset.vertexColorsRgba8(),general.vertexColorsRgba8());
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,tinted,atlas));
    }

    @Test void oneDifferentCornerKeepsItsOwnBlockOrSkyLight() throws Exception {
        var atlas = atlas();
        for (int delta : new int[]{1, 1 << 16}) {
            int light = 0x00900040;
            var bytes = faces(2, light);
            bytes.putInt(bytes.limit() - 4, light + delta);
            var mixed = capture(bytes, ChunkSectionLayer.CUTOUT);
            var asset = MeshConverter.convert(mixed, atlas);
            var general = MeshConverter.decode(1, bytes, mixed.vertexCount, mixed.indexCount(), mixed::index,
                    1, atlas.mapping(mixed), false);
            assertEquals(-1L, MemorySegment.ofBuffer(asset.lightmapCoordinates()).mismatch(MemorySegment.ofBuffer(general.lightmapCoordinates())));
            assertTrue(MeshConverter.sameShadowAssetInputs(asset, mixed, atlas));
        }
    }

    @Test void solidQuadsStoreUniformLightOnceAndPreserveAMixedCorner() throws Exception {
        int light=0xff400035;
        var bytes=faces(2,light);
        var solid=capture(bytes,ChunkSectionLayer.SOLID);
        var atlas=atlas();
        var first=MeshConverter.convert(solid,atlas);
        var second=MeshConverter.convert(capture(bytes,ChunkSectionLayer.SOLID),atlas);
        assertEquals(Integer.toUnsignedLong(light),solid.uniformPackedLight());
        assertEquals(MemorySegment.ofBuffer(first.lightmapCoordinates()),MemorySegment.ofBuffer(second.lightmapCoordinates()));
        bytes.putInt(bytes.limit()-4,light+1);
        var mixed=capture(bytes,ChunkSectionLayer.SOLID);
        var asset=MeshConverter.convert(mixed,atlas);
        assertEquals(-1L,mixed.uniformPackedLight());
        assertEquals(4L*solid.vertexCount,mixed.ownedArrayBytes()-solid.ownedArrayBytes());
        for(int i=0;i<solid.vertexCount;i++){
            int raw=bytes.getInt(i*28+24);
            assertEquals(raw,mixed.vertices().getInt(i*16+12));
            assertEquals((raw&65535)/240f,asset.lightmapCoordinates().get(i*2));
            assertEquals(1f,asset.lightmapCoordinates().get(i*2+1));
        }
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,mixed,atlas));
    }

    // Standalone microbenchmark on the test runtime classpath; each input mode runs in its own JVM.
    private static volatile top.ceroxe.rt.renderer.api.MeshAsset exported;

    public static void main(String[] args) throws Exception {
        boolean mixed = switch (args[0]) {
            case "uniform" -> false;
            case "mixed" -> true;
            default -> throw new IllegalArgumentException("Expected uniform or mixed");
        };
        var bytes = faces(1024, 0x00f00050);
        if (mixed) bytes.putInt(bytes.limit() - 4, 0x00f00051);
        var source = capture(bytes, ChunkSectionLayer.CUTOUT);
        var atlas = atlas();
        var counters = java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        for (int i = 0; i < 1200; i++) exported = MeshConverter.convert(source, atlas);
        for (int round = 0; round < 7; round++) {
            int iterations = 500;
            long startBytes = counters.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) exported = MeshConverter.convert(source, atlas);
            long elapsed = System.nanoTime() - start;
            long allocated = counters.getCurrentThreadAllocatedBytes() - startBytes;
            System.out.printf(java.util.Locale.ROOT, "%s %.3f us/op %d B/op%n", args[0],
                    elapsed / (iterations * 1000d), allocated / iterations);
        }
        assertTrue(MeshConverter.sameShadowAssetInputs(exported, source, atlas));
    }
}
