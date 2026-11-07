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
        return decode(mesh.id,mesh.vertices(),mesh.vertexCount,mesh.indexCount(),mesh::index,mesh.cutout?2:1,
                null,true,mesh.layer,mesh.frames());

        }
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas) {
        return convert(mesh, atlas, mesh.id);
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas, long residentId) {
        try(var diagnostic=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.MESH_CONVERT)) {
        return decode(residentId, mesh.vertices(), mesh.vertexCount, mesh.indexCount(), mesh::index, 1,
                atlas.mapping(mesh), true, mesh.layer,mesh.frames());
        }
    }
    static top.ceroxe.rt.renderer.api.NativeLightingPublication.MeshBaseline baseline(TerrainMesh mesh,long residentId) {
        var frames=mesh.frames();var vertices=mesh.vertices();
        float[] coordinates=new float[frames.vertexCount()*2];
        for(int vertex=0;vertex<frames.vertexCount();vertex++) {
            int source=frames.sourceVertex(vertex)*28;
            coordinates[vertex*2]=lightmap(vertices,source+24);
            coordinates[vertex*2+1]=lightmap(vertices,source+26);
        }
        return new top.ceroxe.rt.renderer.api.NativeLightingPublication.MeshBaseline(residentId,coordinates);
    }
    private static float lightmap(ByteBuffer vertices,int offset) {
        return Math.clamp(Short.toUnsignedInt(vertices.getShort(offset))/240f,0f,1f);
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
        return decode(id,v,count,indexCount,index,material,tiles,fullAttributes,layer,null);
    }
    private static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material, AtlasReader.Tile[] tiles, boolean fullAttributes,
            net.minecraft.client.renderer.chunk.ChunkSectionLayer layer,top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames frames) {
        // Native Minecraft owns color. Shadow geometry needs UVs only for alpha-tested sprites.
        int outputCount=frames==null?count:frames.vertexCount();
        float[] positions = new float[outputCount * 3], uv = new float[fullAttributes || tiles != null ? outputCount * 2 : 0], light = new float[outputCount * 2];
        float[] normals=new float[frames==null?0:outputCount*3],tangents=new float[frames==null?0:outputCount*4];
        int[] colors = new int[fullAttributes ? outputCount : 0], indices = new int[indexCount];
        long[] materials = new long[indexCount / 3];
        Arrays.fill(materials, material);
        for (int i = 0; i < outputCount; i++) {
            int source=frames==null?i:frames.sourceVertex(i),p=source*28;
            for (int axis = 0; axis < 3; axis++) positions[i * 3 + axis] = v.getFloat(p + axis * 4);
            if(frames!=null){for(int axis=0;axis<3;axis++)normals[i*3+axis]=frames.normal(i,axis);
                for(int axis=0;axis<4;axis++)tangents[i*4+axis]=frames.tangent(i,axis);}
            // API packed RGBA8 has red in the low byte, matching BLOCK's byte order.
            if (colors.length != 0) colors[i] = v.getInt(p + 12);
            if (uv.length != 0) { uv[i * 2] = v.getFloat(p + 16); uv[i * 2 + 1] = v.getFloat(p + 20); }
            if (tiles != null) {
                var tile = tiles[source / 4];
                uv[i * 2] = (uv[i * 2] - tile.u0) / (tile.u1 - tile.u0);
                uv[i * 2 + 1] = (uv[i * 2 + 1] - tile.v0) / (tile.v1 - tile.v0);
            }
            light[i * 2] = lightmap(v,p+24);
            light[i * 2 + 1] = lightmap(v,p+26);
        }
        for (int i = 0; i < indexCount; i++) indices[i] = frames==null?index.applyAsInt(i):frames.index(i);
        if (tiles != null) for (int t = 0; t < materials.length; t++) {
            int a=index.applyAsInt(t*3),b=index.applyAsInt(t*3+1),c=index.applyAsInt(t*3+2),quad=a/4;
            if (b / 4 != quad || c / 4 != quad) {
                throw new IllegalArgumentException("Cutout triangle crosses native sprite quads");
            }
            var role = meshBlend(layer, tiles[quad].opaque);
            materials[t] = tiles[quad].materialId(role);
        }
        return MeshAsset.builder(id, positions, indices, materials)
                .normals(normals).tangents(tangents).textureCoordinates(uv).lightmapCoordinates(light).vertexColorsRgba8(colors).build();
    }
    static top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode meshBlend(
            net.minecraft.client.renderer.chunk.ChunkSectionLayer layer, boolean textureOpaque) {
        if (layer.translucent()) return top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.TRANSLUCENT;
        return layer == net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT || !textureOpaque
                ? top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.MASKED
                : top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.OPAQUE;
    }
}
