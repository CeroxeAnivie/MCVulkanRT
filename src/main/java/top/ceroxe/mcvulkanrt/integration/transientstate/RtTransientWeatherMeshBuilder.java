package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;

import top.ceroxe.rt.renderer.api.MeshAsset;

/** Exact CPU expansion of vanilla rain/snow columns into one frame-replaced world-space mesh. */
final class RtTransientWeatherMeshBuilder {
    MeshAsset build(
            RtWeatherColumnBuffer source,
            double cameraX,
            double cameraZ,
            long meshId,
            long rainMaterialId,
            long snowMaterialId
    ) {
        int columns = visibleColumnCount(source, cameraX, cameraZ);
        if (columns == 0) return null;
        int vertices = Math.multiplyExact(columns, 4);
        int triangles = Math.multiplyExact(columns, 2);
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[Math.multiplyExact(vertices, 3)];
        float[] uvs = new float[Math.multiplyExact(vertices, 2)];
        float[] lightmap = new float[Math.multiplyExact(vertices, 2)];
        int[] colors = new int[vertices];
        int[] indices = new int[Math.multiplyExact(triangles, 3)];
        long[] triangleMaterials = new long[triangles];

        int cameraBlockX = floorToInt(cameraX);
        int cameraBlockZ = floorToInt(cameraZ);
        int output = 0;
        for (int input = 0; input < source.size(); input++) {
            int deltaX = Math.subtractExact(source.x(input), cameraBlockX);
            int deltaZ = Math.subtractExact(source.z(input), cameraBlockZ);
            if (deltaX == 0 && deltaZ == 0) {
                // Vanilla's 32x32 orientation table contains 0/0 at its center. Its four NaN
                // vertices cannot cover a raster sample; omitting that one undefined quad keeps
                // the RT mesh finite without inventing visible geometry.
                continue;
            }
            append(source, input, output++, cameraX, cameraZ, deltaX, deltaZ,
                    positions, normals, uvs, lightmap, colors, indices,
                    triangleMaterials, rainMaterialId, snowMaterialId);
        }
        return MeshAsset.builder(meshId, positions, indices, triangleMaterials)
                .normals(normals)
                .textureCoordinates(uvs)
                .lightmapCoordinates(lightmap)
                .vertexColorsRgba8(colors)
                .build();
    }

    private static int visibleColumnCount(
            RtWeatherColumnBuffer source,
            double cameraX,
            double cameraZ
    ) {
        int cameraBlockX = floorToInt(cameraX);
        int cameraBlockZ = floorToInt(cameraZ);
        int columns = source.size();
        for (int index = 0; index < source.size(); index++) {
            if (source.x(index) == cameraBlockX && source.z(index) == cameraBlockZ) columns--;
        }
        return columns;
    }

    private static void append(
            RtWeatherColumnBuffer source,
            int input,
            int column,
            double cameraX,
            double cameraZ,
            int deltaX,
            int deltaZ,
            float[] positions,
            float[] normals,
            float[] uvs,
            float[] lightmap,
            int[] colors,
            int[] indices,
            long[] triangleMaterials,
            long rainMaterialId,
            long snowMaterialId
    ) {
        float distance = (float) Math.sqrt((double) deltaX * deltaX + (double) deltaZ * deltaZ);
        float halfSizeX = -deltaZ / distance * 0.5F;
        float halfSizeZ = deltaX / distance * 0.5F;
        float centerX = checkedFloat(source.x(input) + 0.5D);
        float centerZ = checkedFloat(source.z(input) + 0.5D);
        float x0 = centerX - halfSizeX;
        float x1 = centerX + halfSizeX;
        float z0 = centerZ - halfSizeZ;
        float z1 = centerZ + halfSizeZ;
        float y0 = source.bottomY(input);
        float y1 = source.topY(input);
        float normalX = deltaX / distance;
        float normalZ = deltaZ / distance;

        int vertex = column * 4;
        putVertex(positions, normals, vertex, x0, y1, z0, normalX, normalZ);
        putVertex(positions, normals, vertex + 1, x1, y1, z1, normalX, normalZ);
        putVertex(positions, normals, vertex + 2, x1, y0, z1, normalX, normalZ);
        putVertex(positions, normals, vertex + 3, x0, y0, z0, normalX, normalZ);

        float u0 = source.uOffset(input);
        float u1 = u0 + 1.0F;
        float v0 = source.bottomY(input) * 0.25F + source.vOffset(input);
        float v1 = source.topY(input) * 0.25F + source.vOffset(input);
        int uv = vertex * 2;
        uvs[uv] = u0; uvs[uv + 1] = v0;
        uvs[uv + 2] = u1; uvs[uv + 3] = v0;
        uvs[uv + 4] = u1; uvs[uv + 5] = v1;
        uvs[uv + 6] = u0; uvs[uv + 7] = v1;

        int packedLight = source.packedLight(input);
        float blockLight = packedLight & 0xffff;
        float skyLight = packedLight >>> 16 & 0xffff;
        float relativeX = checkedFloat(source.x(input) + 0.5D - cameraX);
        float relativeZ = checkedFloat(source.z(input) + 0.5D - cameraZ);
        float distanceSquared = relativeX * relativeX + relativeZ * relativeZ;
        float radiusSquared = (float) source.radius() * source.radius();
        float distanceFactor = Math.min(distanceSquared / radiusSquared, 1.0F);
        float maximumAlpha = source.snow(input) ? 0.8F : 1.0F;
        float alpha = (maximumAlpha + (0.5F - maximumAlpha) * distanceFactor)
                * source.intensity();
        if (!Float.isFinite(alpha)) {
            throw new IllegalArgumentException("weather alpha is non-finite");
        }
        int rgba8 = RtRgba8.fromRgbAlpha(0x00ff_ffff,
                (int) Math.floor(alpha * 255.0F));
        for (int offset = 0; offset < 4; offset++) {
            int light = (vertex + offset) * 2;
            lightmap[light] = blockLight;
            lightmap[light + 1] = skyLight;
            colors[vertex + offset] = rgba8;
        }

        int index = column * 6;
        indices[index] = vertex;
        indices[index + 1] = vertex + 1;
        indices[index + 2] = vertex + 2;
        indices[index + 3] = vertex + 2;
        indices[index + 4] = vertex + 3;
        indices[index + 5] = vertex;
        long material = source.snow(input) ? snowMaterialId : rainMaterialId;
        triangleMaterials[column * 2] = material;
        triangleMaterials[column * 2 + 1] = material;
    }

    private static void putVertex(
            float[] positions,
            float[] normals,
            int vertex,
            float x,
            float y,
            float z,
            float normalX,
            float normalZ
    ) {
        int position = vertex * 3;
        positions[position] = x;
        positions[position + 1] = y;
        positions[position + 2] = z;
        normals[position] = normalX;
        normals[position + 1] = 0.0F;
        normals[position + 2] = normalZ;
    }

    private static int floorToInt(double value) {
        if (!Double.isFinite(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("weather camera position is outside the block range");
        }
        return (int) Math.floor(value);
    }

    private static float checkedFloat(double value) {
        float result = (float) value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("weather position overflow");
        return result;
    }
}
