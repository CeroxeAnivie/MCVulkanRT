package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Arrays;
import java.util.Objects;

/**
 * section-local triangle/index buffer 的 CPU staging 表示。
 *
 * <p>坐标使用 section-local 整数网格 [0, 16]，每个 face 独立持有四个顶点和两个三角形。
 * 这不是最终去重/greedy mesh 格式，但非常适合早期 BLAS 输入验证：结构简单、可预测、
 * 不会把材质边界错误藏进顶点复用逻辑里。</p>
 */
public record SectionTriangleMesh(
        SectionKey key,
        short[] vertexPositions,
        int[] indices,
        int[] faceBlockStateIds,
        byte[] faceFluidAmounts,
        byte[] faceDirections
) {
    private static final int COMPONENTS_PER_VERTEX = 3;
    private static final int VERTICES_PER_FACE = 4;
    private static final int INDICES_PER_FACE = 6;

    public SectionTriangleMesh {
        key = Objects.requireNonNull(key, "key");
        vertexPositions = copyShortArray(vertexPositions, "vertexPositions");
        indices = copyIntArray(indices, "indices");
        faceBlockStateIds = copyIntArray(faceBlockStateIds, "faceBlockStateIds");
        faceFluidAmounts = copyByteArray(faceFluidAmounts, "faceFluidAmounts", faceBlockStateIds.length);
        faceDirections = copyByteArray(faceDirections, "faceDirections", faceBlockStateIds.length);

        if (vertexPositions.length % COMPONENTS_PER_VERTEX != 0) {
            throw new IllegalArgumentException("vertexPositions length must be divisible by " + COMPONENTS_PER_VERTEX);
        }
        if (indices.length % 3 != 0) {
            throw new IllegalArgumentException("indices length must be divisible by 3");
        }
        int vertexCount = vertexPositions.length / COMPONENTS_PER_VERTEX;
        int faceCount = faceBlockStateIds.length;
        if (vertexCount != faceCount * VERTICES_PER_FACE) {
            throw new IllegalArgumentException("vertex count must equal faceCount * " + VERTICES_PER_FACE);
        }
        if (indices.length != faceCount * INDICES_PER_FACE) {
            throw new IllegalArgumentException("index count must equal faceCount * " + INDICES_PER_FACE);
        }
        validateIndices(indices, vertexCount);
    }

    public int vertexCount() {
        return vertexPositions.length / COMPONENTS_PER_VERTEX;
    }

    public int faceCount() {
        return faceBlockStateIds.length;
    }

    public int triangleCount() {
        return indices.length / 3;
    }

    public int indexCount() {
        return indices.length;
    }

    public long estimatedBytes() {
        return Short.BYTES * vertexPositions.length
                + Integer.BYTES * indices.length
                + Integer.BYTES * faceBlockStateIds.length
                + faceFluidAmounts.length
                + faceDirections.length;
    }

    @Override
    public short[] vertexPositions() {
        return Arrays.copyOf(vertexPositions, vertexPositions.length);
    }

    @Override
    public int[] indices() {
        return Arrays.copyOf(indices, indices.length);
    }

    @Override
    public int[] faceBlockStateIds() {
        return Arrays.copyOf(faceBlockStateIds, faceBlockStateIds.length);
    }

    @Override
    public byte[] faceFluidAmounts() {
        return Arrays.copyOf(faceFluidAmounts, faceFluidAmounts.length);
    }

    @Override
    public byte[] faceDirections() {
        return Arrays.copyOf(faceDirections, faceDirections.length);
    }

    private static short[] copyShortArray(short[] source, String name) {
        Objects.requireNonNull(source, name);
        return Arrays.copyOf(source, source.length);
    }

    private static int[] copyIntArray(int[] source, String name) {
        Objects.requireNonNull(source, name);
        return Arrays.copyOf(source, source.length);
    }

    private static byte[] copyByteArray(byte[] source, String name, int expectedLength) {
        Objects.requireNonNull(source, name);
        if (source.length != expectedLength) {
            throw new IllegalArgumentException(name + " length must be " + expectedLength + ", got " + source.length);
        }
        return Arrays.copyOf(source, source.length);
    }

    private static void validateIndices(int[] indices, int vertexCount) {
        for (int index : indices) {
            if (index < 0 || index >= vertexCount) {
                throw new IllegalArgumentException("triangle index outside vertex buffer: " + index);
            }
        }
    }
}
