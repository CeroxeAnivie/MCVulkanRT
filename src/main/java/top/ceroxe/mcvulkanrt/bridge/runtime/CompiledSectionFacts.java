package top.ceroxe.mcvulkanrt.bridge.runtime;

import java.util.Arrays;
import java.util.Objects;

/**
 * Renderer-neutral result of one Minecraft section compilation.
 *
 * <p>This type is intentionally smaller than Minecraft's {@code MeshData} and contains no host
 * object, palette, block state, sprite, or Vulkan handle. A cancelled/failed compiler task must
 * never construct it. Empty geometry is valid and is handled as an explicit removal by the
 * conversion layer.</p>
 */
public record CompiledSectionFacts(
        int sectionX,
        int sectionY,
        int sectionZ,
        long sourceGeneration,
        float[] positions,
        int[] indices,
        long[] triangleMaterialIds
) {
    public CompiledSectionFacts {
        if (sourceGeneration <= 0L) {
            throw new IllegalArgumentException("sourceGeneration must be positive");
        }
        positions = copy(positions, "positions");
        indices = copy(indices, "indices");
        triangleMaterialIds = copy(triangleMaterialIds, "triangleMaterialIds");
        if (positions.length % 3 != 0) {
            throw new IllegalArgumentException("positions must contain xyz triples");
        }
        if (indices.length % 3 != 0) {
            throw new IllegalArgumentException("indices must contain triangle triples");
        }
        if (triangleMaterialIds.length != indices.length / 3) {
            throw new IllegalArgumentException("one material id is required per triangle");
        }
        if ((positions.length == 0) != (indices.length == 0)) {
            throw new IllegalArgumentException("section geometry must be entirely empty or contain vertices and triangles");
        }
        int vertexCount = positions.length / 3;
        for (float position : positions) {
            if (!Float.isFinite(position)) {
                throw new IllegalArgumentException("positions must be finite");
            }
        }
        for (int index : indices) {
            if (index < 0 || index >= vertexCount) {
                throw new IllegalArgumentException("triangle index outside vertex range: " + index);
            }
        }
        for (long materialId : triangleMaterialIds) {
            if (materialId < 0L) {
                throw new IllegalArgumentException("triangle material ids must not be negative");
            }
        }
    }

    public boolean hasGeometry() {
        return positions.length != 0;
    }

    public int vertexCount() {
        return positions.length / 3;
    }

    public int triangleCount() {
        return indices.length / 3;
    }

    @Override
    public float[] positions() { return positions.clone(); }

    @Override
    public int[] indices() { return indices.clone(); }

    @Override
    public long[] triangleMaterialIds() { return triangleMaterialIds.clone(); }

    private static float[] copy(float[] value, String name) {
        return Arrays.copyOf(Objects.requireNonNull(value, name), value.length);
    }

    private static int[] copy(int[] value, String name) {
        return Arrays.copyOf(Objects.requireNonNull(value, name), value.length);
    }

    private static long[] copy(long[] value, String name) {
        return Arrays.copyOf(Objects.requireNonNull(value, name), value.length);
    }
}
