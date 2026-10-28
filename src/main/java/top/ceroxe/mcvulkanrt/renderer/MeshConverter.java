package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.util.Arrays;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.rt.renderer.api.MeshAsset;

public final class MeshConverter {
    private MeshConverter() {}
    public static boolean opaque(TerrainMesh mesh, AtlasReader atlas) {
        if (mesh.layer.translucent()) return false;
        for (var tile:atlas.mapping(mesh)) if (!tile.opaque) return false;
        var vertices=mesh.vertices();
        for (int i=0;i<mesh.vertexCount;i++) if ((vertices.getInt(i*28+12) >>> 24) != 255) return false;
        return true;
    }
    public static MeshAsset convert(TerrainMesh mesh) {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.MESH_CONVERT)) {
        return decode(mesh.id, mesh.vertices(), mesh.vertexCount, mesh.indexCount(), mesh::index, mesh.cutout ? 2 : 1);

        }
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas) {
        return convert(mesh, atlas, mesh.id);
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas, long residentId) {
        return decode(residentId, mesh.vertices(), mesh.vertexCount, mesh.indexCount(), mesh::index, 1,
                atlas.mapping(mesh), true, mesh.layer);
    }
    static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material) {
        return decode(id, v, count, indexCount, index, material, null, true);
    }
    static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material, AtlasReader.Tile[] tiles, boolean fullAttributes) {
        return decode(id,v,count,indexCount,index,material,tiles,fullAttributes,
                net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID);
    }
    static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material, AtlasReader.Tile[] tiles, boolean fullAttributes,
            net.minecraft.client.renderer.chunk.ChunkSectionLayer layer) {
        // Native Minecraft owns color. Shadow geometry needs UVs only for alpha-tested sprites.
        float[] positions = new float[count * 3], uv = new float[fullAttributes || tiles != null ? count * 2 : 0], light = new float[count * 2];
        int[] colors = new int[fullAttributes ? count : 0], indices = new int[indexCount];
        long[] materials = new long[indexCount / 3];
        Arrays.fill(materials, material);
        for (int i = 0; i < count; i++) {
            int p = i * 28;
            for (int axis = 0; axis < 3; axis++) positions[i * 3 + axis] = v.getFloat(p + axis * 4);
            // API packed RGBA8 has red in the low byte, matching BLOCK's byte order.
            if (colors.length != 0) colors[i] = v.getInt(p + 12);
            if (uv.length != 0) { uv[i * 2] = v.getFloat(p + 16); uv[i * 2 + 1] = v.getFloat(p + 20); }
            if (tiles != null) {
                var tile = tiles[i / 4];
                uv[i * 2] = (uv[i * 2] - tile.u0) / (tile.u1 - tile.u0);
                uv[i * 2 + 1] = (uv[i * 2 + 1] - tile.v0) / (tile.v1 - tile.v0);
            }
            light[i * 2] = Math.clamp(Short.toUnsignedInt(v.getShort(p + 24)) / 240f, 0f, 1f);
            light[i * 2 + 1] = Math.clamp(Short.toUnsignedInt(v.getShort(p + 26)) / 240f, 0f, 1f);
        }
        for (int i = 0; i < indexCount; i++) indices[i] = index.applyAsInt(i);
        if (tiles != null) for (int t = 0; t < materials.length; t++) {
            int quad = indices[t * 3] / 4;
            if (indices[t * 3 + 1] / 4 != quad || indices[t * 3 + 2] / 4 != quad) {
                throw new IllegalArgumentException("Cutout triangle crosses native sprite quads");
            }
            var role = meshBlend(layer, tiles[quad]);
            materials[t] = tiles[quad].materialId(role);
        }
        return MeshAsset.builder(id, positions, indices, materials)
                .textureCoordinates(uv).lightmapCoordinates(light).vertexColorsRgba8(colors).build();
    }
    private static top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode meshBlend(
            net.minecraft.client.renderer.chunk.ChunkSectionLayer layer, AtlasReader.Tile tile) {
        if (layer.translucent()) return top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.TRANSLUCENT;
        return layer == net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT || !tile.opaque
                ? top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.MASKED
                : top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.OPAQUE;
    }
}
