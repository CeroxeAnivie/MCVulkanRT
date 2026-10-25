package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.util.Arrays;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.rt.renderer.api.MeshAsset;

public final class MeshConverter {
    private MeshConverter() {}
    public static MeshAsset convert(TerrainMesh mesh) {
        return decode(mesh.id, mesh.vertices(), mesh.vertexCount, mesh.indexCount(), mesh::index, mesh.cutout ? 2 : 1);
    }
    static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material) {
        float[] positions = new float[count * 3], uv = new float[count * 2], light = new float[count * 2];
        int[] colors = new int[count], indices = new int[indexCount];
        long[] materials = new long[indexCount / 3];
        Arrays.fill(materials, material);
        for (int i = 0; i < count; i++) {
            int p = i * 28;
            for (int axis = 0; axis < 3; axis++) positions[i * 3 + axis] = v.getFloat(p + axis * 4);
            // API packed RGBA8 has red in the low byte, matching BLOCK's byte order.
            colors[i] = v.getInt(p + 12);
            uv[i * 2] = v.getFloat(p + 16); uv[i * 2 + 1] = v.getFloat(p + 20);
            light[i * 2] = Short.toUnsignedInt(v.getShort(p + 24));
            light[i * 2 + 1] = Short.toUnsignedInt(v.getShort(p + 26));
        }
        for (int i = 0; i < indexCount; i++) indices[i] = index.applyAsInt(i);
        return MeshAsset.builder(id, positions, indices, materials)
                .textureCoordinates(uv).lightmapCoordinates(light).vertexColorsRgba8(colors).build();
    }
}
