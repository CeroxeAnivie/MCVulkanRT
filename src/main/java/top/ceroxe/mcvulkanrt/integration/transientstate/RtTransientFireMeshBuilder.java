package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.rt.renderer.api.MeshAsset;

/** Exact CPU expansion of vanilla FlameFeatureRenderer's bounded crossed fire quads. */
final class RtTransientFireMeshBuilder {
    private static final int MAX_QUADS = 1 << 16;

    MeshAsset build(
            RtFirePayloadBuffer source,
            long meshId,
            long fire0MaterialId,
            long fire1MaterialId
    ) {
        int quads = 0;
        for (int fire = 0; fire < source.size(); fire++) {
            quads = Math.addExact(quads, layerCount(source.width(fire), source.height(fire)));
            if (quads > MAX_QUADS) {
                throw new IllegalArgumentException("entity fire quad budget exceeded");
            }
        }
        if (quads == 0) throw new IllegalArgumentException("entity fire payload is empty");
        int vertices = Math.multiplyExact(quads, 4);
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[Math.multiplyExact(vertices, 3)];
        float[] uvs = new float[Math.multiplyExact(vertices, 2)];
        float[] lightmap = new float[Math.multiplyExact(vertices, 2)];
        int[] colors = new int[vertices];
        int[] indices = new int[Math.multiplyExact(quads, 6)];
        long[] triangleMaterials = new long[Math.multiplyExact(quads, 2)];

        int quad = 0;
        for (int fire = 0; fire < source.size(); fire++) {
            float scale = source.width(fire) * 1.4F;
            float height = source.height(fire) / scale;
            float radius = 0.5F;
            float yOffset = 0.0F;
            float zOffset = 0.3F - (int) height * 0.02F;
            int layer = 0;
            int light = withFullBlockLight(source.packedLight(fire));
            while (height > 0.0F) {
                float u0 = 0.0F;
                float u1 = 1.0F;
                if (layer / 2 % 2 == 0) {
                    float swap = u1;
                    u1 = u0;
                    u0 = swap;
                }
                int vertex = quad * 4;
                appendVertex(source, fire, vertex, -radius, -yOffset, zOffset,
                        u1, 1.0F, scale, normals, positions, uvs, lightmap, colors, light);
                appendVertex(source, fire, vertex + 1, radius, -yOffset, zOffset,
                        u0, 1.0F, scale, normals, positions, uvs, lightmap, colors, light);
                appendVertex(source, fire, vertex + 2, radius, 1.4F - yOffset, zOffset,
                        u0, 0.0F, scale, normals, positions, uvs, lightmap, colors, light);
                appendVertex(source, fire, vertex + 3, -radius, 1.4F - yOffset, zOffset,
                        u1, 0.0F, scale, normals, positions, uvs, lightmap, colors, light);

                int index = quad * 6;
                indices[index] = vertex;
                indices[index + 1] = vertex + 1;
                indices[index + 2] = vertex + 2;
                indices[index + 3] = vertex + 2;
                indices[index + 4] = vertex + 3;
                indices[index + 5] = vertex;
                long material = layer % 2 == 0 ? fire0MaterialId : fire1MaterialId;
                triangleMaterials[quad * 2] = material;
                triangleMaterials[quad * 2 + 1] = material;
                quad++;

                height -= 0.45F;
                yOffset -= 0.45F;
                radius *= 0.9F;
                zOffset -= 0.03F;
                layer++;
            }
        }
        return MeshAsset.builder(meshId, positions, indices, triangleMaterials)
                .normals(normals)
                .textureCoordinates(uvs)
                .lightmapCoordinates(lightmap)
                .vertexColorsRgba8(colors)
                .build();
    }

    private static int layerCount(float width, float height) {
        float remaining = height / (width * 1.4F);
        int layers = 0;
        while (remaining > 0.0F) {
            if (++layers > MAX_QUADS) throw new IllegalArgumentException("entity fire height is unbounded");
            remaining -= 0.45F;
        }
        return layers;
    }

    private static void appendVertex(
            RtFirePayloadBuffer source,
            int fire,
            int vertex,
            float x,
            float y,
            float z,
            float u,
            float v,
            float scale,
            float[] normals,
            float[] positions,
            float[] uvs,
            float[] lightmap,
            int[] colors,
            int packedLight
    ) {
        float translatedZ = z;
        float qx = source.rotationX(fire);
        float qy = source.rotationY(fire);
        float qz = source.rotationZ(fire);
        float qw = source.rotationW(fire);
        float rx = rotateX(qx, qy, qz, qw, x, y, translatedZ);
        float ry = rotateY(qx, qy, qz, qw, x, y, translatedZ);
        float rz = rotateZ(qx, qy, qz, qw, x, y, translatedZ);
        rx *= scale;
        ry *= scale;
        rz *= scale;
        int p = vertex * 3;
        positions[p] = transformX(source, fire, rx, ry, rz);
        positions[p + 1] = transformY(source, fire, rx, ry, rz);
        positions[p + 2] = transformZ(source, fire, rx, ry, rz);

        // FlameFeatureRenderer submits a transformed up normal. The normal matrix is captured
        // separately from the pose so non-uniform parent transforms remain exact.
        float nx = normalX(source, fire, qx, qy, qz, qw);
        float ny = normalY(source, fire, qx, qy, qz, qw);
        float nz = normalZ(source, fire, qx, qy, qz, qw);
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(length > 0.0F) || !Float.isFinite(length)) {
            throw new IllegalArgumentException("entity fire normal is degenerate");
        }
        normals[p] = nx / length;
        normals[p + 1] = ny / length;
        normals[p + 2] = nz / length;
        int uv = vertex * 2;
        uvs[uv] = u;
        uvs[uv + 1] = v;
        lightmap[uv] = packedLight & 0xffff;
        lightmap[uv + 1] = packedLight >>> 16 & 0xffff;
        colors[vertex] = 0xffff_ffff;
    }

    private static int withFullBlockLight(int packedLight) {
        return (packedLight & 0xfff0_0000) | 0x0000_00f0;
    }

    private static float transformX(RtFirePayloadBuffer source, int fire, float x, float y, float z) {
        return source.transform(fire, 0) * x + source.transform(fire, 4) * y
                + source.transform(fire, 8) * z + source.transform(fire, 12);
    }

    private static float transformY(RtFirePayloadBuffer source, int fire, float x, float y, float z) {
        return source.transform(fire, 1) * x + source.transform(fire, 5) * y
                + source.transform(fire, 9) * z + source.transform(fire, 13);
    }

    private static float transformZ(RtFirePayloadBuffer source, int fire, float x, float y, float z) {
        return source.transform(fire, 2) * x + source.transform(fire, 6) * y
                + source.transform(fire, 10) * z + source.transform(fire, 14);
    }

    private static float normalX(
            RtFirePayloadBuffer source, int fire, float qx, float qy, float qz, float qw
    ) {
        float x = 2.0F * (qx * qy - qz * qw);
        float y = 1.0F - 2.0F * (qx * qx + qz * qz);
        float z = 2.0F * (qy * qz + qx * qw);
        return source.normalTransform(fire, 0) * x
                + source.normalTransform(fire, 3) * y
                + source.normalTransform(fire, 6) * z;
    }

    private static float normalY(
            RtFirePayloadBuffer source, int fire, float qx, float qy, float qz, float qw
    ) {
        float x = 2.0F * (qx * qy - qz * qw);
        float y = 1.0F - 2.0F * (qx * qx + qz * qz);
        float z = 2.0F * (qy * qz + qx * qw);
        return source.normalTransform(fire, 1) * x
                + source.normalTransform(fire, 4) * y
                + source.normalTransform(fire, 7) * z;
    }

    private static float normalZ(
            RtFirePayloadBuffer source, int fire, float qx, float qy, float qz, float qw
    ) {
        float x = 2.0F * (qx * qy - qz * qw);
        float y = 1.0F - 2.0F * (qx * qx + qz * qz);
        float z = 2.0F * (qy * qz + qx * qw);
        return source.normalTransform(fire, 2) * x
                + source.normalTransform(fire, 5) * y
                + source.normalTransform(fire, 8) * z;
    }

    private static float rotateX(
            float qx, float qy, float qz, float qw, float x, float y, float z
    ) {
        return (1.0F - 2.0F * (qy * qy + qz * qz)) * x
                + 2.0F * (qx * qy - qz * qw) * y
                + 2.0F * (qx * qz + qy * qw) * z;
    }

    private static float rotateY(
            float qx, float qy, float qz, float qw, float x, float y, float z
    ) {
        return 2.0F * (qx * qy + qz * qw) * x
                + (1.0F - 2.0F * (qx * qx + qz * qz)) * y
                + 2.0F * (qy * qz - qx * qw) * z;
    }

    private static float rotateZ(
            float qx, float qy, float qz, float qw, float x, float y, float z
    ) {
        return 2.0F * (qx * qz - qy * qw) * x
                + 2.0F * (qy * qz + qx * qw) * y
                + (1.0F - 2.0F * (qx * qx + qy * qy)) * z;
    }
}
