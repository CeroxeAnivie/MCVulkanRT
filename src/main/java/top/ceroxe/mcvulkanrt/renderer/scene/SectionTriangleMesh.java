package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * section-local triangle/index buffer 的 CPU staging 表示。
 *
 * <p>坐标使用 section-local fixed-point 网格。单位立方体面仍然精确落在 [0, 16]，
 * baked model quad 的 1/16 方块坐标也能无损进入 BLAS；这样不会为了草、植物、
 * 可可豆等非整块模型把几何偷偷截断回整数格。</p>
 */
public record SectionTriangleMesh(
        SectionKey key,
        short[] vertexPositions,
        int[] indices,
        int[] faceBlockStateIds,
        byte[] faceFluidAmounts,
        byte[] faceDirections,
        int[] faceMapColors,
        int[] faceVertexLighting0,
        int[] faceVertexLighting1,
        int[] faceVertexLighting2,
        int[] faceVertexLighting3,
        byte[] faceLightEmissions,
        byte[] faceMaterialFlags,
        int[] faceTextureIds,
        int[] faceUv0,
        int[] faceUv1,
        int[] faceUv2,
        int[] faceUv3,
        byte[] faceTintFlags,
        byte[] faceAlphaCutoutFlags
) {
    private static final int COMPONENTS_PER_VERTEX = 3;
    private static final int VERTICES_PER_FACE = 4;
    private static final int INDICES_PER_FACE = 6;
    public static final int POSITION_SCALE = 1024;

    public SectionTriangleMesh {
        key = Objects.requireNonNull(key, "key");
        vertexPositions = copyShortArray(vertexPositions, "vertexPositions");
        indices = copyIntArray(indices, "indices");
        faceBlockStateIds = copyIntArray(faceBlockStateIds, "faceBlockStateIds");
        faceFluidAmounts = copyByteArray(faceFluidAmounts, "faceFluidAmounts", faceBlockStateIds.length);
        faceDirections = copyByteArray(faceDirections, "faceDirections", faceBlockStateIds.length);
        faceMapColors = copyIntArray(faceMapColors, "faceMapColors", faceBlockStateIds.length);
        faceVertexLighting0 = copyIntArray(faceVertexLighting0, "faceVertexLighting0", faceBlockStateIds.length);
        faceVertexLighting1 = copyIntArray(faceVertexLighting1, "faceVertexLighting1", faceBlockStateIds.length);
        faceVertexLighting2 = copyIntArray(faceVertexLighting2, "faceVertexLighting2", faceBlockStateIds.length);
        faceVertexLighting3 = copyIntArray(faceVertexLighting3, "faceVertexLighting3", faceBlockStateIds.length);
        faceLightEmissions = copyByteArray(faceLightEmissions, "faceLightEmissions", faceBlockStateIds.length);
        faceMaterialFlags = copyByteArray(faceMaterialFlags, "faceMaterialFlags", faceBlockStateIds.length);
        faceTextureIds = copyIntArray(faceTextureIds, "faceTextureIds", faceBlockStateIds.length);
        faceUv0 = copyIntArray(faceUv0, "faceUv0", faceBlockStateIds.length);
        faceUv1 = copyIntArray(faceUv1, "faceUv1", faceBlockStateIds.length);
        faceUv2 = copyIntArray(faceUv2, "faceUv2", faceBlockStateIds.length);
        faceUv3 = copyIntArray(faceUv3, "faceUv3", faceBlockStateIds.length);
        faceTintFlags = copyByteArray(faceTintFlags, "faceTintFlags", faceBlockStateIds.length);
        faceAlphaCutoutFlags = copyByteArray(faceAlphaCutoutFlags, "faceAlphaCutoutFlags", faceBlockStateIds.length);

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
        validateTextureIds(faceTextureIds);
    }

    public SectionTriangleMesh(
            SectionKey key,
            short[] vertexPositions,
            int[] indices,
            int[] faceBlockStateIds,
            byte[] faceFluidAmounts,
            byte[] faceDirections
    ) {
        this(
                key,
                vertexPositions,
                indices,
                faceBlockStateIds,
                faceFluidAmounts,
                faceDirections,
                new int[faceBlockStateIds.length],
                defaultVertexLighting(faceBlockStateIds.length),
                defaultVertexLighting(faceBlockStateIds.length),
                defaultVertexLighting(faceBlockStateIds.length),
                defaultVertexLighting(faceBlockStateIds.length),
                new byte[faceBlockStateIds.length],
                defaultMaterialFlags(faceBlockStateIds, faceFluidAmounts),
                defaultTextureIds(faceBlockStateIds.length),
                defaultUv0(faceBlockStateIds.length),
                defaultUv1(faceBlockStateIds.length),
                defaultUv2(faceBlockStateIds.length),
                defaultUv3(faceBlockStateIds.length),
                new byte[faceBlockStateIds.length],
                new byte[faceBlockStateIds.length]
        );
    }

    public SectionTriangleMesh(
            SectionKey key,
            short[] vertexPositions,
            int[] indices,
            int[] faceBlockStateIds,
            byte[] faceFluidAmounts,
            byte[] faceDirections,
            int[] faceMapColors,
            byte[] faceLightEmissions,
            byte[] faceMaterialFlags
    ) {
        this(
                key,
                vertexPositions,
                indices,
                faceBlockStateIds,
                faceFluidAmounts,
                faceDirections,
                faceMapColors,
                defaultVertexLighting(faceMapColors, faceDirections, 0),
                defaultVertexLighting(faceMapColors, faceDirections, 1),
                defaultVertexLighting(faceMapColors, faceDirections, 2),
                defaultVertexLighting(faceMapColors, faceDirections, 3),
                faceLightEmissions,
                faceMaterialFlags,
                defaultTextureIds(faceBlockStateIds.length),
                defaultUv0(faceBlockStateIds.length),
                defaultUv1(faceBlockStateIds.length),
                defaultUv2(faceBlockStateIds.length),
                defaultUv3(faceBlockStateIds.length),
                new byte[faceBlockStateIds.length],
                new byte[faceBlockStateIds.length]
        );
    }

    public SectionTriangleMesh(
            SectionKey key,
            short[] vertexPositions,
            int[] indices,
            int[] faceBlockStateIds,
            byte[] faceFluidAmounts,
            byte[] faceDirections,
            int[] faceMapColors,
            byte[] faceLightEmissions,
            byte[] faceMaterialFlags,
            int[] faceTextureIds,
            int[] faceUv0,
            int[] faceUv1,
            int[] faceUv2,
            int[] faceUv3,
            byte[] faceTintFlags,
            byte[] faceAlphaCutoutFlags
    ) {
        this(
                key,
                vertexPositions,
                indices,
                faceBlockStateIds,
                faceFluidAmounts,
                faceDirections,
                faceMapColors,
                defaultVertexLighting(faceMapColors, faceDirections, 0),
                defaultVertexLighting(faceMapColors, faceDirections, 1),
                defaultVertexLighting(faceMapColors, faceDirections, 2),
                defaultVertexLighting(faceMapColors, faceDirections, 3),
                faceLightEmissions,
                faceMaterialFlags,
                faceTextureIds,
                faceUv0,
                faceUv1,
                faceUv2,
                faceUv3,
                faceTintFlags,
                faceAlphaCutoutFlags
        );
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
                + faceDirections.length
                + Integer.BYTES * faceMapColors.length
                + Integer.BYTES * faceVertexLighting0.length
                + Integer.BYTES * faceVertexLighting1.length
                + Integer.BYTES * faceVertexLighting2.length
                + Integer.BYTES * faceVertexLighting3.length
                + faceLightEmissions.length
                + faceMaterialFlags.length
                + Integer.BYTES * faceTextureIds.length
                + Integer.BYTES * faceUv0.length
                + Integer.BYTES * faceUv1.length
                + Integer.BYTES * faceUv2.length
                + Integer.BYTES * faceUv3.length
                + faceTintFlags.length
                + faceAlphaCutoutFlags.length;
    }

    public boolean hasAlphaCutoutFaces() {
        for (byte flag : faceAlphaCutoutFlags) {
            if (flag != 0) {
                return true;
            }
        }
        return false;
    }

    public int alphaCutoutFaceCount() {
        int count = 0;
        for (byte flag : faceAlphaCutoutFlags) {
            if (flag != 0) {
                count++;
            }
        }
        return count;
    }

    public boolean hasSameBaseGeometry(SectionTriangleMesh other) {
        Objects.requireNonNull(other, "other");
        return faceCount() == other.faceCount()
                && triangleCount() == other.triangleCount()
                && vertexCount() == other.vertexCount()
                && Arrays.equals(vertexPositions, other.vertexPositions)
                && Arrays.equals(indices, other.indices)
                && Arrays.equals(faceAlphaCutoutFlags, other.faceAlphaCutoutFlags);
    }

    public boolean hasSameProxyGeometry(SectionTriangleMesh other) {
        Objects.requireNonNull(other, "other");
        return hasSameBaseGeometry(other)
                && Arrays.equals(faceDirections, other.faceDirections);
    }

    public int faceBlockStateId(int faceIndex) {
        validateFaceIndex(faceIndex);
        return faceBlockStateIds[faceIndex];
    }

    public int faceFluidAmount(int faceIndex) {
        validateFaceIndex(faceIndex);
        return Byte.toUnsignedInt(faceFluidAmounts[faceIndex]);
    }

    public int faceDirectionOrdinal(int faceIndex) {
        validateFaceIndex(faceIndex);
        return Byte.toUnsignedInt(faceDirections[faceIndex]);
    }

    public int faceMapColor(int faceIndex) {
        validateFaceIndex(faceIndex);
        return faceMapColors[faceIndex];
    }

    public int faceVertexLighting(int faceIndex, int vertexIndex) {
        validateFaceIndex(faceIndex);
        return switch (vertexIndex) {
            case 0 -> faceVertexLighting0[faceIndex];
            case 1 -> faceVertexLighting1[faceIndex];
            case 2 -> faceVertexLighting2[faceIndex];
            case 3 -> faceVertexLighting3[faceIndex];
            default -> throw new IllegalArgumentException("vertexIndex outside quad range: " + vertexIndex);
        };
    }

    public int faceLightEmission(int faceIndex) {
        validateFaceIndex(faceIndex);
        return Byte.toUnsignedInt(faceLightEmissions[faceIndex]);
    }

    public int faceMaterialFlagBits(int faceIndex) {
        validateFaceIndex(faceIndex);
        return Byte.toUnsignedInt(faceMaterialFlags[faceIndex]);
    }

    public int faceTextureId(int faceIndex) {
        validateFaceIndex(faceIndex);
        return faceTextureIds[faceIndex];
    }

    public int faceUv(int faceIndex, int vertexIndex) {
        validateFaceIndex(faceIndex);
        return switch (vertexIndex) {
            case 0 -> faceUv0[faceIndex];
            case 1 -> faceUv1[faceIndex];
            case 2 -> faceUv2[faceIndex];
            case 3 -> faceUv3[faceIndex];
            default -> throw new IllegalArgumentException("vertexIndex outside quad range: " + vertexIndex);
        };
    }

    public boolean faceTinted(int faceIndex) {
        validateFaceIndex(faceIndex);
        return faceTintFlags[faceIndex] != 0;
    }

    public boolean faceAlphaCutout(int faceIndex) {
        validateFaceIndex(faceIndex);
        return faceAlphaCutoutFlags[faceIndex] != 0;
    }

    public List<SectionTriangleMesh> splitByAlphaCutout() {
        int alphaFaces = 0;
        for (byte flag : faceAlphaCutoutFlags) {
            if (flag != 0) {
                alphaFaces++;
            }
        }
        if (alphaFaces == 0 || alphaFaces == faceCount()) {
            return List.of(this);
        }

        List<SectionTriangleMesh> parts = new ArrayList<>(2);
        parts.add(copyFaces(false, faceCount() - alphaFaces));
        parts.add(copyFaces(true, alphaFaces));
        return List.copyOf(parts);
    }

    /**
     * Streams the geometry partitions needed by a Vulkan BLAS without cloning
     * face material, lighting, texture or UV payload. Those records remain
     * owned by this mesh's material-table path; duplicating them only to split
     * opaque from any-hit geometry was the dominant allocation source during
     * real 32-chunk streaming.
     */
    public void forEachTriangleGeometryByAlphaCutout(TriangleGeometryConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        int alphaFaces = 0;
        for (byte flag : faceAlphaCutoutFlags) {
            if (flag != 0) {
                alphaFaces++;
            }
        }
        if (alphaFaces == 0 || alphaFaces == faceCount()) {
            consumer.accept(vertexPositionsAsFloats(), indices, alphaFaces == 0);
            return;
        }
        emitTriangleGeometryPartition(consumer, false, faceCount() - alphaFaces);
        emitTriangleGeometryPartition(consumer, true, alphaFaces);
    }

    private void emitTriangleGeometryPartition(
            TriangleGeometryConsumer consumer,
            boolean alphaCutout,
            int copiedFaceCount
    ) {
        float[] copiedVertices = new float[copiedFaceCount * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX];
        int[] copiedIndices = new int[copiedFaceCount * INDICES_PER_FACE];
        int targetFace = 0;
        for (int sourceFace = 0; sourceFace < faceCount(); sourceFace++) {
            if ((faceAlphaCutoutFlags[sourceFace] != 0) != alphaCutout) {
                continue;
            }
            int sourceVertexOffset = sourceFace * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX;
            int targetVertexOffset = targetFace * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX;
            for (int component = 0; component < VERTICES_PER_FACE * COMPONENTS_PER_VERTEX; component++) {
                copiedVertices[targetVertexOffset + component] =
                        vertexPositions[sourceVertexOffset + component] / (float) POSITION_SCALE;
            }
            int sourceVertexBase = sourceFace * VERTICES_PER_FACE;
            int targetVertexBase = targetFace * VERTICES_PER_FACE;
            int sourceIndexOffset = sourceFace * INDICES_PER_FACE;
            int targetIndexOffset = targetFace * INDICES_PER_FACE;
            for (int index = 0; index < INDICES_PER_FACE; index++) {
                int localVertex = indices[sourceIndexOffset + index] - sourceVertexBase;
                if (localVertex < 0 || localVertex >= VERTICES_PER_FACE) {
                    throw new IllegalStateException("section face indices must reference their own four vertices");
                }
                copiedIndices[targetIndexOffset + index] = targetVertexBase + localVertex;
            }
            targetFace++;
        }
        if (targetFace != copiedFaceCount) {
            throw new IllegalStateException("copied alpha-cutout face count mismatch");
        }
        consumer.accept(copiedVertices, copiedIndices, !alphaCutout);
    }

    @FunctionalInterface
    public interface TriangleGeometryConsumer {
        void accept(float[] vertexPositions, int[] indices, boolean opaque);
    }

    private SectionTriangleMesh copyFaces(boolean alphaCutout, int copiedFaceCount) {
        if (copiedFaceCount <= 0) {
            throw new IllegalArgumentException("copiedFaceCount must be positive");
        }

        short[] copiedVertices = new short[copiedFaceCount * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX];
        int[] copiedIndices = new int[copiedFaceCount * INDICES_PER_FACE];
        int[] copiedBlockStateIds = new int[copiedFaceCount];
        byte[] copiedFluidAmounts = new byte[copiedFaceCount];
        byte[] copiedDirections = new byte[copiedFaceCount];
        int[] copiedMapColors = new int[copiedFaceCount];
        int[] copiedVertexLighting0 = new int[copiedFaceCount];
        int[] copiedVertexLighting1 = new int[copiedFaceCount];
        int[] copiedVertexLighting2 = new int[copiedFaceCount];
        int[] copiedVertexLighting3 = new int[copiedFaceCount];
        byte[] copiedLightEmissions = new byte[copiedFaceCount];
        byte[] copiedMaterialFlags = new byte[copiedFaceCount];
        int[] copiedTextureIds = new int[copiedFaceCount];
        int[] copiedUv0 = new int[copiedFaceCount];
        int[] copiedUv1 = new int[copiedFaceCount];
        int[] copiedUv2 = new int[copiedFaceCount];
        int[] copiedUv3 = new int[copiedFaceCount];
        byte[] copiedTintFlags = new byte[copiedFaceCount];
        byte[] copiedAlphaCutoutFlags = new byte[copiedFaceCount];

        int targetFace = 0;
        for (int sourceFace = 0; sourceFace < faceCount(); sourceFace++) {
            boolean sourceAlphaCutout = faceAlphaCutoutFlags[sourceFace] != 0;
            if (sourceAlphaCutout != alphaCutout) {
                continue;
            }

            int sourceVertexOffset = sourceFace * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX;
            int targetVertexOffset = targetFace * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX;
            System.arraycopy(
                    vertexPositions,
                    sourceVertexOffset,
                    copiedVertices,
                    targetVertexOffset,
                    VERTICES_PER_FACE * COMPONENTS_PER_VERTEX
            );

            int sourceVertexBase = sourceFace * VERTICES_PER_FACE;
            int targetVertexBase = targetFace * VERTICES_PER_FACE;
            int sourceIndexOffset = sourceFace * INDICES_PER_FACE;
            int targetIndexOffset = targetFace * INDICES_PER_FACE;
            for (int index = 0; index < INDICES_PER_FACE; index++) {
                int sourceVertex = indices[sourceIndexOffset + index];
                int localVertex = sourceVertex - sourceVertexBase;
                if (localVertex < 0 || localVertex >= VERTICES_PER_FACE) {
                    throw new IllegalStateException("section face indices must reference their own four vertices");
                }
                copiedIndices[targetIndexOffset + index] = targetVertexBase + localVertex;
            }

            copiedBlockStateIds[targetFace] = faceBlockStateIds[sourceFace];
            copiedFluidAmounts[targetFace] = faceFluidAmounts[sourceFace];
            copiedDirections[targetFace] = faceDirections[sourceFace];
            copiedMapColors[targetFace] = faceMapColors[sourceFace];
            copiedVertexLighting0[targetFace] = faceVertexLighting0[sourceFace];
            copiedVertexLighting1[targetFace] = faceVertexLighting1[sourceFace];
            copiedVertexLighting2[targetFace] = faceVertexLighting2[sourceFace];
            copiedVertexLighting3[targetFace] = faceVertexLighting3[sourceFace];
            copiedLightEmissions[targetFace] = faceLightEmissions[sourceFace];
            copiedMaterialFlags[targetFace] = faceMaterialFlags[sourceFace];
            copiedTextureIds[targetFace] = faceTextureIds[sourceFace];
            copiedUv0[targetFace] = faceUv0[sourceFace];
            copiedUv1[targetFace] = faceUv1[sourceFace];
            copiedUv2[targetFace] = faceUv2[sourceFace];
            copiedUv3[targetFace] = faceUv3[sourceFace];
            copiedTintFlags[targetFace] = faceTintFlags[sourceFace];
            copiedAlphaCutoutFlags[targetFace] = faceAlphaCutoutFlags[sourceFace];
            targetFace++;
        }

        if (targetFace != copiedFaceCount) {
            throw new IllegalStateException("copied alpha-cutout face count mismatch");
        }
        return new SectionTriangleMesh(
                key,
                copiedVertices,
                copiedIndices,
                copiedBlockStateIds,
                copiedFluidAmounts,
                copiedDirections,
                copiedMapColors,
                copiedVertexLighting0,
                copiedVertexLighting1,
                copiedVertexLighting2,
                copiedVertexLighting3,
                copiedLightEmissions,
                copiedMaterialFlags,
                copiedTextureIds,
                copiedUv0,
                copiedUv1,
                copiedUv2,
                copiedUv3,
                copiedTintFlags,
                copiedAlphaCutoutFlags
        );
    }

    public float[] vertexPositionsAsFloats() {
        float[] positions = new float[vertexPositions.length];
        for (int index = 0; index < vertexPositions.length; index++) {
            positions[index] = vertexPositions[index] / (float) POSITION_SCALE;
        }
        return positions;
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

    @Override
    public int[] faceMapColors() {
        return Arrays.copyOf(faceMapColors, faceMapColors.length);
    }

    @Override
    public int[] faceVertexLighting0() {
        return Arrays.copyOf(faceVertexLighting0, faceVertexLighting0.length);
    }

    @Override
    public int[] faceVertexLighting1() {
        return Arrays.copyOf(faceVertexLighting1, faceVertexLighting1.length);
    }

    @Override
    public int[] faceVertexLighting2() {
        return Arrays.copyOf(faceVertexLighting2, faceVertexLighting2.length);
    }

    @Override
    public int[] faceVertexLighting3() {
        return Arrays.copyOf(faceVertexLighting3, faceVertexLighting3.length);
    }

    @Override
    public byte[] faceLightEmissions() {
        return Arrays.copyOf(faceLightEmissions, faceLightEmissions.length);
    }

    @Override
    public byte[] faceMaterialFlags() {
        return Arrays.copyOf(faceMaterialFlags, faceMaterialFlags.length);
    }

    @Override
    public int[] faceTextureIds() {
        return Arrays.copyOf(faceTextureIds, faceTextureIds.length);
    }

    @Override
    public int[] faceUv0() {
        return Arrays.copyOf(faceUv0, faceUv0.length);
    }

    @Override
    public int[] faceUv1() {
        return Arrays.copyOf(faceUv1, faceUv1.length);
    }

    @Override
    public int[] faceUv2() {
        return Arrays.copyOf(faceUv2, faceUv2.length);
    }

    @Override
    public int[] faceUv3() {
        return Arrays.copyOf(faceUv3, faceUv3.length);
    }

    @Override
    public byte[] faceTintFlags() {
        return Arrays.copyOf(faceTintFlags, faceTintFlags.length);
    }

    @Override
    public byte[] faceAlphaCutoutFlags() {
        return Arrays.copyOf(faceAlphaCutoutFlags, faceAlphaCutoutFlags.length);
    }

    private static short[] copyShortArray(short[] source, String name) {
        Objects.requireNonNull(source, name);
        return Arrays.copyOf(source, source.length);
    }

    private static int[] copyIntArray(int[] source, String name) {
        Objects.requireNonNull(source, name);
        return Arrays.copyOf(source, source.length);
    }

    private static int[] copyIntArray(int[] source, String name, int expectedLength) {
        Objects.requireNonNull(source, name);
        if (source.length != expectedLength) {
            throw new IllegalArgumentException(name + " length must be " + expectedLength + ", got " + source.length);
        }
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

    private static void validateTextureIds(int[] textureIds) {
        for (int textureId : textureIds) {
            if (textureId < 0) {
                throw new IllegalArgumentException("face texture id must not be negative: " + textureId);
            }
        }
    }

    private void validateFaceIndex(int faceIndex) {
        if (faceIndex < 0 || faceIndex >= faceCount()) {
            throw new IllegalArgumentException("faceIndex outside mesh range: " + faceIndex);
        }
    }

    private static byte[] defaultMaterialFlags(int[] blockStateIds, byte[] fluidAmounts) {
        Objects.requireNonNull(blockStateIds, "blockStateIds");
        Objects.requireNonNull(fluidAmounts, "fluidAmounts");
        if (blockStateIds.length != fluidAmounts.length) {
            throw new IllegalArgumentException("legacy face material arrays must have matching lengths");
        }
        byte[] flags = new byte[blockStateIds.length];
        for (int index = 0; index < flags.length; index++) {
            if (blockStateIds[index] != 0 || Byte.toUnsignedInt(fluidAmounts[index]) > 0) {
                flags[index] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
            } else {
                flags[index] = SectionVoxelSnapshot.FLAG_AIR;
            }
        }
        return flags;
    }

    private static int[] defaultTextureIds(int faceCount) {
        return new int[faceCount];
    }

    private static int[] defaultVertexLighting(int faceCount) {
        int[] values = new int[faceCount];
        Arrays.fill(values, VanillaQuadLighting.packVertex(
                VanillaQuadLighting.SMOOTH_LIGHT_MAX,
                VanillaQuadLighting.SMOOTH_LIGHT_MAX,
                1.0F
        ));
        return values;
    }

    private static int[] defaultVertexLighting(int[] faceMapColors, byte[] faceDirections, int vertexIndex) {
        Objects.requireNonNull(faceMapColors, "faceMapColors");
        Objects.requireNonNull(faceDirections, "faceDirections");
        if (faceMapColors.length != faceDirections.length) {
            throw new IllegalArgumentException("legacy vertex lighting defaults require matching face arrays");
        }
        if (vertexIndex < 0 || vertexIndex >= VERTICES_PER_FACE) {
            throw new IllegalArgumentException("vertexIndex outside quad range: " + vertexIndex);
        }
        int[] values = new int[faceMapColors.length];
        for (int face = 0; face < faceMapColors.length; face++) {
            int directionOrdinal = Byte.toUnsignedInt(faceDirections[face]);
            FaceDirection direction = directionOrdinal >= 0 && directionOrdinal < FaceDirection.values().length
                    ? FaceDirection.values()[directionOrdinal]
                    : FaceDirection.POSITIVE_Y;
            values[face] = VanillaQuadLighting.packFlatVertex(faceMapColors[face], direction);
        }
        return values;
    }

    private static int[] defaultUv0(int faceCount) {
        int[] values = new int[faceCount];
        Arrays.fill(values, RtTextureCatalog.packUv16(0.0F, 0.0F));
        return values;
    }

    private static int[] defaultUv1(int faceCount) {
        int[] values = new int[faceCount];
        Arrays.fill(values, RtTextureCatalog.packUv16(1.0F, 0.0F));
        return values;
    }

    private static int[] defaultUv2(int faceCount) {
        int[] values = new int[faceCount];
        Arrays.fill(values, RtTextureCatalog.packUv16(1.0F, 1.0F));
        return values;
    }

    private static int[] defaultUv3(int faceCount) {
        int[] values = new int[faceCount];
        Arrays.fill(values, RtTextureCatalog.packUv16(0.0F, 1.0F));
        return values;
    }
}
