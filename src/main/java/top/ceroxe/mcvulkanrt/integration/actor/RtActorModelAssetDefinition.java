package top.ceroxe.mcvulkanrt.integration.actor;

import java.util.Arrays;

/** Immutable local-space ModelPart.Cube geometry owned by one resource generation. */
public record RtActorModelAssetDefinition(
        long resourceGeneration,
        int assetId,
        float[] positions,
        float[] uvs,
        float[] normals,
        int[] indices
) {
    public RtActorModelAssetDefinition {
        if (resourceGeneration <= 0L || assetId < 0) {
            throw new IllegalArgumentException("model asset identity must be positive");
        }
        positions = positions.clone();
        uvs = uvs.clone();
        normals = normals.clone();
        indices = indices.clone();
        int vertices = positions.length / 3;
        if (positions.length == 0 || positions.length % 3 != 0
                || uvs.length != vertices * 2 || normals.length != vertices * 3
                || indices.length == 0 || indices.length % 3 != 0) {
            throw new IllegalArgumentException("model asset arrays have inconsistent cardinality");
        }
        for (int index : indices) {
            if (index < 0 || index >= vertices) throw new IllegalArgumentException("model index out of range");
        }
        for (float value : positions) requireFinite(value, "position");
        for (float value : uvs) requireFinite(value, "uv");
        for (float value : normals) requireFinite(value, "normal");
    }

    @Override public float[] positions() { return positions.clone(); }
    @Override public float[] uvs() { return uvs.clone(); }
    @Override public float[] normals() { return normals.clone(); }
    @Override public int[] indices() { return indices.clone(); }

    float[] positionsUnsafe() { return positions; }
    float[] uvsUnsafe() { return uvs; }
    float[] normalsUnsafe() { return normals; }
    int[] indicesUnsafe() { return indices; }

    long primitiveBytes() {
        return (long) (positions.length + uvs.length + normals.length) * Float.BYTES
                + (long) indices.length * Integer.BYTES;
    }

    boolean sameDefinition(RtActorModelAssetDefinition other) {
        return other != null
                && resourceGeneration == other.resourceGeneration
                && assetId == other.assetId
                && Arrays.equals(positions, other.positions)
                && Arrays.equals(uvs, other.uvs)
                && Arrays.equals(normals, other.normals)
                && Arrays.equals(indices, other.indices);
    }

    private static void requireFinite(float value, String field) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("model " + field + " must be finite");
        }
    }
}
