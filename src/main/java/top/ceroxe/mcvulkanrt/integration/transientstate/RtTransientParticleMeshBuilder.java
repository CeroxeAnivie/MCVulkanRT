package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;

import top.ceroxe.rt.renderer.api.MeshAsset;

/** Direct expansion of vanilla's final particle quads into one bounded per-frame mesh. */
final class RtTransientParticleMeshBuilder {
    MeshAsset build(RtParticleQuadBuffer source, long meshId, long[] materialIds) {
        int particles = source.size();
        if (particles <= 0 || materialIds.length < particles) {
            throw new IllegalArgumentException("particle mesh cardinality is invalid");
        }
        int vertices = Math.multiplyExact(particles, 4);
        int triangles = Math.multiplyExact(particles, 2);
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[Math.multiplyExact(vertices, 3)];
        float[] uvs = new float[Math.multiplyExact(vertices, 2)];
        float[] lightmap = new float[Math.multiplyExact(vertices, 2)];
        int[] colors = new int[vertices];
        int[] indices = new int[Math.multiplyExact(triangles, 3)];
        long[] triangleMaterials = new long[triangles];

        for (int particle = 0; particle < particles; particle++) {
            append(source, particle, positions, normals, uvs, lightmap, colors, indices);
            int material = particle * 2;
            triangleMaterials[material] = materialIds[particle];
            triangleMaterials[material + 1] = materialIds[particle];
        }
        return MeshAsset.builder(meshId, positions, indices, triangleMaterials)
                .normals(normals)
                .textureCoordinates(uvs)
                .lightmapCoordinates(lightmap)
                .vertexColorsRgba8(colors)
                .build();
    }

    private static void append(
            RtParticleQuadBuffer source,
            int particle,
            float[] positions,
            float[] normals,
            float[] uvs,
            float[] lightmap,
            int[] colors,
            int[] indices
    ) {
        float qx = source.rotationX(particle);
        float qy = source.rotationY(particle);
        float qz = source.rotationZ(particle);
        float qw = source.rotationW(particle);
        float scale = source.scale(particle);
        float centerX = checkedFloat(source.cameraX() + source.x(particle));
        float centerY = checkedFloat(source.cameraY() + source.y(particle));
        float centerZ = checkedFloat(source.cameraZ() + source.z(particle));

        float m00 = 1.0F - 2.0F * (qy * qy + qz * qz);
        float m01 = 2.0F * (qx * qy - qz * qw);
        float m10 = 2.0F * (qx * qy + qz * qw);
        float m11 = 1.0F - 2.0F * (qx * qx + qz * qz);
        float m20 = 2.0F * (qx * qz - qy * qw);
        float m21 = 2.0F * (qy * qz + qx * qw);
        float normalX = 2.0F * (qx * qz + qy * qw);
        float normalY = 2.0F * (qy * qz - qx * qw);
        float normalZ = 1.0F - 2.0F * (qx * qx + qy * qy);

        int vertex = particle * 4;
        putVertex(positions, normals, vertex, centerX, centerY, centerZ,
                m00, m01, m10, m11, m20, m21, 1.0F, -1.0F, scale,
                normalX, normalY, normalZ);
        putVertex(positions, normals, vertex + 1, centerX, centerY, centerZ,
                m00, m01, m10, m11, m20, m21, 1.0F, 1.0F, scale,
                normalX, normalY, normalZ);
        putVertex(positions, normals, vertex + 2, centerX, centerY, centerZ,
                m00, m01, m10, m11, m20, m21, -1.0F, 1.0F, scale,
                normalX, normalY, normalZ);
        putVertex(positions, normals, vertex + 3, centerX, centerY, centerZ,
                m00, m01, m10, m11, m20, m21, -1.0F, -1.0F, scale,
                normalX, normalY, normalZ);

        int uv = vertex * 2;
        uvs[uv] = source.u1(particle); uvs[uv + 1] = source.v1(particle);
        uvs[uv + 2] = source.u1(particle); uvs[uv + 3] = source.v0(particle);
        uvs[uv + 4] = source.u0(particle); uvs[uv + 5] = source.v0(particle);
        uvs[uv + 6] = source.u0(particle); uvs[uv + 7] = source.v1(particle);

        int packedLight = source.packedLight(particle);
        float blockLight = packedLight & 0xffff;
        float skyLight = packedLight >>> 16 & 0xffff;
        int rgba8 = RtRgba8.fromArgb(source.argb(particle));
        for (int offset = 0; offset < 4; offset++) {
            int light = (vertex + offset) * 2;
            lightmap[light] = blockLight;
            lightmap[light + 1] = skyLight;
            colors[vertex + offset] = rgba8;
        }

        int index = particle * 6;
        indices[index] = vertex;
        indices[index + 1] = vertex + 1;
        indices[index + 2] = vertex + 2;
        indices[index + 3] = vertex + 2;
        indices[index + 4] = vertex + 3;
        indices[index + 5] = vertex;
    }

    private static void putVertex(
            float[] positions,
            float[] normals,
            int vertex,
            float centerX, float centerY, float centerZ,
            float m00, float m01, float m10, float m11, float m20, float m21,
            float x, float y, float scale,
            float normalX, float normalY, float normalZ
    ) {
        int position = vertex * 3;
        positions[position] = checkedFloat(centerX + (m00 * x + m01 * y) * scale);
        positions[position + 1] = checkedFloat(centerY + (m10 * x + m11 * y) * scale);
        positions[position + 2] = checkedFloat(centerZ + (m20 * x + m21 * y) * scale);
        normals[position] = normalX;
        normals[position + 1] = normalY;
        normals[position + 2] = normalZ;
    }

    private static float checkedFloat(double value) {
        float result = (float) value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("particle world position overflow");
        return result;
    }
}
