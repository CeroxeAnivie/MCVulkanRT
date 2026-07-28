package top.ceroxe.mcvulkanrt.integration.actor;

import top.ceroxe.rt.renderer.api.MeshAsset;

/** Exact local-pose mesh expansion; root motion remains exclusively in SceneInstance. */
final class RtActorSceneMeshBuilder {
    MeshAsset build(
            RtActorPublishedFrame frame,
            int submission,
            long meshId,
            long materialId,
            float[] localTransforms
    ) {
        int firstPart = frame.firstPart(submission);
        int partCount = frame.submissionPartCount(submission);
        int vertices = 0;
        int triangles = 0;
        for (int partOffset = 0; partOffset < partCount; partOffset++) {
            RtActorModelAssetDefinition asset = frame.asset(
                    frame.partAssetId(firstPart + partOffset)
            );
            if (asset == null) throw new IllegalArgumentException("actor part asset is absent");
            vertices = Math.addExact(vertices, asset.positionsUnsafe().length / 3);
            triangles = Math.addExact(triangles, asset.indicesUnsafe().length / 3);
        }
        if (vertices == 0 || triangles == 0) {
            throw new IllegalArgumentException("actor submission has no geometry");
        }
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[positions.length];
        float[] uvs = new float[Math.multiplyExact(vertices, 2)];
        int[] indices = new int[Math.multiplyExact(triangles, 3)];
        long[] materialIds = new long[triangles];
        RtActorRenderTypeDefinition renderType = frame.renderType(frame.renderTypeId(submission));
        int vertexBase = 0;
        int indexCursor = 0;
        int triangleCursor = 0;
        for (int partOffset = 0; partOffset < partCount; partOffset++) {
            RtActorModelAssetDefinition asset = frame.asset(
                    frame.partAssetId(firstPart + partOffset)
            );
            float[] sourcePositions = asset.positionsUnsafe();
            float[] sourceNormals = asset.normalsUnsafe();
            float[] sourceUvs = asset.uvsUnsafe();
            int[] sourceIndices = asset.indicesUnsafe();
            int matrixOffset = partOffset * 12;
            writeVertices(
                    sourcePositions, sourceNormals, sourceUvs, localTransforms, matrixOffset,
                    renderType, positions, normals, uvs, vertexBase
            );
            for (int sourceIndex : sourceIndices) indices[indexCursor++] = vertexBase + sourceIndex;
            int partTriangles = sourceIndices.length / 3;
            java.util.Arrays.fill(
                    materialIds, triangleCursor, triangleCursor + partTriangles, materialId
            );
            triangleCursor += partTriangles;
            vertexBase += sourcePositions.length / 3;
        }
        return MeshAsset.builder(meshId, positions, indices, materialIds)
                .normals(normals)
                .textureCoordinates(uvs)
                .build();
    }

    private static void writeVertices(
            float[] sourcePositions,
            float[] sourceNormals,
            float[] sourceUvs,
            float[] matrix,
            int matrixOffset,
            RtActorRenderTypeDefinition renderType,
            float[] positions,
            float[] normals,
            float[] uvs,
            int vertexBase
    ) {
        float a00 = matrix[matrixOffset], a01 = matrix[matrixOffset + 1];
        float a02 = matrix[matrixOffset + 2], tx = matrix[matrixOffset + 3];
        float a10 = matrix[matrixOffset + 4], a11 = matrix[matrixOffset + 5];
        float a12 = matrix[matrixOffset + 6], ty = matrix[matrixOffset + 7];
        float a20 = matrix[matrixOffset + 8], a21 = matrix[matrixOffset + 9];
        float a22 = matrix[matrixOffset + 10], tz = matrix[matrixOffset + 11];
        float determinant = a00 * (a11 * a22 - a12 * a21)
                - a01 * (a10 * a22 - a12 * a20)
                + a02 * (a10 * a21 - a11 * a20);
        if (!Float.isFinite(determinant) || Math.abs(determinant) < 1.0E-8F) {
            throw new IllegalArgumentException("actor local pose is not invertible");
        }
        float inv = 1.0F / determinant;
        // inverse-transpose rows, used below as a direct normal transform
        float n00 = (a11 * a22 - a12 * a21) * inv;
        float n01 = (a12 * a20 - a10 * a22) * inv;
        float n02 = (a10 * a21 - a11 * a20) * inv;
        float n10 = (a02 * a21 - a01 * a22) * inv;
        float n11 = (a00 * a22 - a02 * a20) * inv;
        float n12 = (a01 * a20 - a00 * a21) * inv;
        float n20 = (a01 * a12 - a02 * a11) * inv;
        float n21 = (a02 * a10 - a00 * a12) * inv;
        float n22 = (a00 * a11 - a01 * a10) * inv;
        int vertexCount = sourcePositions.length / 3;
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            int source3 = vertex * 3;
            int target3 = (vertexBase + vertex) * 3;
            float x = sourcePositions[source3], y = sourcePositions[source3 + 1];
            float z = sourcePositions[source3 + 2];
            positions[target3] = a00 * x + a01 * y + a02 * z + tx;
            positions[target3 + 1] = a10 * x + a11 * y + a12 * z + ty;
            positions[target3 + 2] = a20 * x + a21 * y + a22 * z + tz;
            float nx = sourceNormals[source3], ny = sourceNormals[source3 + 1];
            float nz = sourceNormals[source3 + 2];
            float transformedX = n00 * nx + n01 * ny + n02 * nz;
            float transformedY = n10 * nx + n11 * ny + n12 * nz;
            float transformedZ = n20 * nx + n21 * ny + n22 * nz;
            float lengthSquared = transformedX * transformedX + transformedY * transformedY
                    + transformedZ * transformedZ;
            if (!Float.isFinite(lengthSquared) || lengthSquared < 1.0E-12F) {
                throw new IllegalArgumentException("actor normal transform is degenerate");
            }
            float inverseLength = (float) (1.0 / Math.sqrt(lengthSquared));
            normals[target3] = transformedX * inverseLength;
            normals[target3 + 1] = transformedY * inverseLength;
            normals[target3 + 2] = transformedZ * inverseLength;
            int source2 = vertex * 2;
            int target2 = (vertexBase + vertex) * 2;
            float u = sourceUvs[source2], v = sourceUvs[source2 + 1];
            if (renderType.applyTextureMatrix()) {
                uvs[target2] = renderType.textureM00() * u
                        + renderType.textureM10() * v + renderType.textureM30();
                uvs[target2 + 1] = renderType.textureM01() * u
                        + renderType.textureM11() * v + renderType.textureM31();
            } else {
                uvs[target2] = u;
                uvs[target2 + 1] = v;
            }
        }
    }
}
