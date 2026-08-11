package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Repackages one captured final moving-block quad range as reusable local geometry. */
final class RtMovingBlockFrameMeshBuilder {
    RtFramePrimitiveGeometry build(
            RtMovingBlockPayloadBuffer source,
            int block,
            long[] materialIds
    ) {
        int firstQuad = source.firstQuad(block);
        int quads = source.quadCount(block);
        if (quads <= 0 || materialIds.length < quads) {
            throw new IllegalArgumentException("moving-block mesh cardinality is invalid");
        }
        int vertices = Math.multiplyExact(quads, 4);
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[Math.multiplyExact(vertices, 3)];
        float[] uvs = new float[Math.multiplyExact(vertices, 2)];
        float[] lightmap = new float[Math.multiplyExact(vertices, 2)];
        int[] colors = new int[vertices];
        int[] indices = new int[Math.multiplyExact(quads, 6)];
        long[] triangleMaterials = new long[Math.multiplyExact(quads, 2)];
        for (int localQuad = 0; localQuad < quads; localQuad++) {
            int sourceQuad = firstQuad + localQuad;
            int vertexBase = localQuad * 4;
            for (int vertex = 0; vertex < 4; vertex++) {
                int output = vertexBase + vertex;
                int position = output * 3;
                int sourcePosition = vertex * 3;
                positions[position] = source.position(sourceQuad, sourcePosition);
                positions[position + 1] = source.position(sourceQuad, sourcePosition + 1);
                positions[position + 2] = source.position(sourceQuad, sourcePosition + 2);
                normals[position] = source.normal(sourceQuad, 0);
                normals[position + 1] = source.normal(sourceQuad, 1);
                normals[position + 2] = source.normal(sourceQuad, 2);
                int uv = output * 2;
                int sourceUv = vertex * 2;
                uvs[uv] = source.uv(sourceQuad, sourceUv);
                uvs[uv + 1] = source.uv(sourceQuad, sourceUv + 1);
                int packedLight = source.light(sourceQuad, vertex);
                lightmap[uv] = packedLight & 0xffff;
                lightmap[uv + 1] = packedLight >>> 16 & 0xffff;
                colors[output] = RtRgba8.fromArgb(source.color(sourceQuad, vertex));
            }
            int index = localQuad * 6;
            indices[index] = vertexBase;
            indices[index + 1] = vertexBase + 1;
            indices[index + 2] = vertexBase + 2;
            indices[index + 3] = vertexBase + 2;
            indices[index + 4] = vertexBase + 3;
            indices[index + 5] = vertexBase;
            triangleMaterials[localQuad * 2] = materialIds[localQuad];
            triangleMaterials[localQuad * 2 + 1] = materialIds[localQuad];
        }
        return new RtFramePrimitiveGeometry(
                positions, normals, uvs, lightmap, colors, indices, triangleMaterials
        );
    }

    /**
     * Compares the authoritative captured quad stream with a resident mesh before reuse.
     * The owner identity only selects a candidate; every encoded field remains authoritative,
     * so an identity collision or changed animation payload cannot alias stale geometry.
     */
    boolean contentEquals(
            RtMovingBlockPayloadBuffer source,
            int block,
            long[] materialIds,
            MeshAsset mesh
    ) {
        int firstQuad = source.firstQuad(block);
        int quads = source.quadCount(block);
        if (quads <= 0 || materialIds.length < quads) {
            throw new IllegalArgumentException("moving-block mesh cardinality is invalid");
        }
        int vertices = Math.multiplyExact(quads, 4);
        FloatBuffer positions = mesh.positions();
        FloatBuffer normals = mesh.normals();
        FloatBuffer uvs = mesh.textureCoordinates();
        FloatBuffer lightmap = mesh.lightmapCoordinates();
        IntBuffer colors = mesh.vertexColorsRgba8();
        IntBuffer indices = mesh.triangleIndices();
        LongBuffer triangleMaterials = mesh.triangleMaterialIds();
        if (positions.remaining() != vertices * 3
                || normals.remaining() != vertices * 3
                || uvs.remaining() != vertices * 2
                || lightmap.remaining() != vertices * 2
                || colors.remaining() != vertices
                || indices.remaining() != quads * 6
                || triangleMaterials.remaining() != quads * 2) return false;

        for (int localQuad = 0; localQuad < quads; localQuad++) {
            int sourceQuad = firstQuad + localQuad;
            int vertexBase = localQuad * 4;
            for (int vertex = 0; vertex < 4; vertex++) {
                int output = vertexBase + vertex;
                int position = output * 3;
                int sourcePosition = vertex * 3;
                if (!same(positions.get(position), source.position(sourceQuad, sourcePosition))
                        || !same(positions.get(position + 1),
                        source.position(sourceQuad, sourcePosition + 1))
                        || !same(positions.get(position + 2),
                        source.position(sourceQuad, sourcePosition + 2))
                        || !same(normals.get(position), source.normal(sourceQuad, 0))
                        || !same(normals.get(position + 1), source.normal(sourceQuad, 1))
                        || !same(normals.get(position + 2), source.normal(sourceQuad, 2))) return false;
                int uv = output * 2;
                int sourceUv = vertex * 2;
                int packedLight = source.light(sourceQuad, vertex);
                if (!same(uvs.get(uv), source.uv(sourceQuad, sourceUv))
                        || !same(uvs.get(uv + 1), source.uv(sourceQuad, sourceUv + 1))
                        || !same(lightmap.get(uv), packedLight & 0xffff)
                        || !same(lightmap.get(uv + 1), packedLight >>> 16 & 0xffff)
                        || colors.get(output)
                        != RtRgba8.fromArgb(source.color(sourceQuad, vertex))) return false;
            }
            int index = localQuad * 6;
            if (indices.get(index) != vertexBase
                    || indices.get(index + 1) != vertexBase + 1
                    || indices.get(index + 2) != vertexBase + 2
                    || indices.get(index + 3) != vertexBase + 2
                    || indices.get(index + 4) != vertexBase + 3
                    || indices.get(index + 5) != vertexBase
                    || triangleMaterials.get(localQuad * 2) != materialIds[localQuad]
                    || triangleMaterials.get(localQuad * 2 + 1) != materialIds[localQuad]) return false;
        }
        return true;
    }

    private static boolean same(float actual, float expected) {
        return Float.floatToRawIntBits(actual) == Float.floatToRawIntBits(expected);
    }
}
