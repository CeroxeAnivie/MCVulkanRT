package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;

import top.ceroxe.rt.renderer.api.MeshAsset;

/** Finite world-space expansion of the visible vanilla world-border planes. */
final class RtTransientWorldBorderMeshBuilder {
    MeshAsset build(
            RtWorldBorderSnapshot border,
            double cameraX,
            double cameraY,
            double cameraZ,
            long meshId,
            long materialId
    ) {
        double renderDistance = border.renderDistance();
        double minX = Math.max(Math.floor(cameraX - renderDistance), border.minX());
        double maxX = Math.min(Math.ceil(cameraX + renderDistance), border.maxX());
        double minZ = Math.max(Math.floor(cameraZ - renderDistance), border.minZ());
        double maxZ = Math.min(Math.ceil(cameraZ + renderDistance), border.maxZ());
        int sides = 0;
        if (cameraZ - border.minZ() < renderDistance) sides++;
        if (border.maxZ() - cameraZ < renderDistance) sides++;
        if (cameraX - border.minX() < renderDistance) sides++;
        if (border.maxX() - cameraX < renderDistance) sides++;
        if (sides == 0 || minX > maxX || minZ > maxZ) return null;

        int vertices = Math.multiplyExact(sides, 4);
        int triangles = Math.multiplyExact(sides, 2);
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[Math.multiplyExact(vertices, 3)];
        float[] uvs = new float[Math.multiplyExact(vertices, 2)];
        float[] lightmap = new float[Math.multiplyExact(vertices, 2)];
        int[] colors = new int[vertices];
        int[] indices = new int[Math.multiplyExact(triangles, 3)];
        long[] triangleMaterials = new long[triangles];

        float bottomY = checkedFloat(cameraY - border.depthFar());
        float topY = checkedFloat(cameraY + border.depthFar());
        float v0 = checkedFloat(-fraction(cameraY * 0.5D) + border.textureOffset());
        float v1 = checkedFloat(v0 + border.depthFar());
        float offset = border.textureOffset();
        int rgba8 = rgba8(border.tint(), border.alpha());
        int side = 0;
        if (cameraZ - border.minZ() < renderDistance) {
            float u0 = checkedFloat(((long) Math.floor(minX) & 1L) * 0.5D + offset);
            float u1 = checkedFloat((maxX - minX) * 0.5D + u0);
            append(side++, positions, normals, uvs, lightmap, colors, indices,
                    triangleMaterials, materialId, rgba8,
                    checkedFloat(maxX), bottomY, checkedFloat(border.minZ()), u0, v1,
                    checkedFloat(minX), topY, checkedFloat(border.minZ()), u1, v0,
                    0.0F, 0.0F, -1.0F);
        }
        if (border.maxZ() - cameraZ < renderDistance) {
            float u0 = checkedFloat(((long) Math.floor(minX) & 1L) * 0.5D + offset);
            float u1 = checkedFloat((maxX - minX) * 0.5D + u0);
            append(side++, positions, normals, uvs, lightmap, colors, indices,
                    triangleMaterials, materialId, rgba8,
                    checkedFloat(minX), bottomY, checkedFloat(border.maxZ()), u0, v1,
                    checkedFloat(maxX), topY, checkedFloat(border.maxZ()), u1, v0,
                    0.0F, 0.0F, 1.0F);
        }
        if (cameraX - border.minX() < renderDistance) {
            float u0 = checkedFloat(((long) Math.floor(minZ) & 1L) * 0.5D + offset);
            float u1 = checkedFloat((maxZ - minZ) * 0.5D + u0);
            append(side++, positions, normals, uvs, lightmap, colors, indices,
                    triangleMaterials, materialId, rgba8,
                    checkedFloat(border.minX()), bottomY, checkedFloat(minZ), u0, v1,
                    checkedFloat(border.minX()), topY, checkedFloat(maxZ), u1, v0,
                    -1.0F, 0.0F, 0.0F);
        }
        if (border.maxX() - cameraX < renderDistance) {
            float u0 = checkedFloat(((long) Math.floor(minZ) & 1L) * 0.5D + offset);
            float u1 = checkedFloat((maxZ - minZ) * 0.5D + u0);
            append(side, positions, normals, uvs, lightmap, colors, indices,
                    triangleMaterials, materialId, rgba8,
                    checkedFloat(border.maxX()), bottomY, checkedFloat(maxZ), u0, v1,
                    checkedFloat(border.maxX()), topY, checkedFloat(minZ), u1, v0,
                    1.0F, 0.0F, 0.0F);
        }
        return MeshAsset.builder(meshId, positions, indices, triangleMaterials)
                .normals(normals)
                .textureCoordinates(uvs)
                .lightmapCoordinates(lightmap)
                .vertexColorsRgba8(colors)
                .build();
    }

    private static void append(
            int side,
            float[] positions,
            float[] normals,
            float[] uvs,
            float[] lightmap,
            int[] colors,
            int[] indices,
            long[] triangleMaterials,
            long materialId,
            int rgba8,
            float bottomAx, float bottomAy, float bottomAz, float u0, float v1,
            float topBx, float topBy, float topBz, float u1, float v0,
            float normalX, float normalY, float normalZ
    ) {
        int vertex = side * 4;
        put(positions, normals, uvs, lightmap, colors, vertex,
                bottomAx, bottomAy, bottomAz, u0, v1, normalX, normalY, normalZ, rgba8);
        put(positions, normals, uvs, lightmap, colors, vertex + 1,
                topBx, bottomAy, topBz, u1, v1, normalX, normalY, normalZ, rgba8);
        put(positions, normals, uvs, lightmap, colors, vertex + 2,
                topBx, topBy, topBz, u1, v0, normalX, normalY, normalZ, rgba8);
        put(positions, normals, uvs, lightmap, colors, vertex + 3,
                bottomAx, topBy, bottomAz, u0, v0, normalX, normalY, normalZ, rgba8);
        int index = side * 6;
        indices[index] = vertex;
        indices[index + 1] = vertex + 1;
        indices[index + 2] = vertex + 2;
        indices[index + 3] = vertex + 2;
        indices[index + 4] = vertex + 3;
        indices[index + 5] = vertex;
        triangleMaterials[side * 2] = materialId;
        triangleMaterials[side * 2 + 1] = materialId;
    }

    private static void put(
            float[] positions, float[] normals, float[] uvs, float[] lightmap, int[] colors,
            int vertex, float x, float y, float z, float u, float v,
            float normalX, float normalY, float normalZ, int rgba8
    ) {
        int position = vertex * 3;
        positions[position] = x;
        positions[position + 1] = y;
        positions[position + 2] = z;
        normals[position] = normalX;
        normals[position + 1] = normalY;
        normals[position + 2] = normalZ;
        int uv = vertex * 2;
        uvs[uv] = u;
        uvs[uv + 1] = v;
        lightmap[uv] = 0xf0;
        lightmap[uv + 1] = 0xf0;
        colors[vertex] = rgba8;
    }

    private static int rgba8(int tint, double alpha) {
        int opacity = (int) Math.floor(alpha * 255.0D);
        return RtRgba8.fromRgbAlpha(tint & 0x00ff_ffff, opacity);
    }

    private static double fraction(double value) {
        return value - Math.floor(value);
    }

    private static float checkedFloat(double value) {
        float result = (float) value;
        if (!Float.isFinite(result)) {
            throw new IllegalArgumentException("world-border coordinate overflow");
        }
        return result;
    }
}
