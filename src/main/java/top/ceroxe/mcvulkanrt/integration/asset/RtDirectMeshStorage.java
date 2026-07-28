package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.MeshAsset;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;

/**
 * One exact native allocation for one immutable Section mesh generation.
 *
 * <p>The storage is deliberately not pooled. {@link MeshAsset} retains the supplied buffers but
 * exposes no release callback, so reusing a backing allocation could mutate a generation still
 * retained by a transaction or the renderer. Sealing drops every writable alias owned here and
 * publishes only read-only direct slices.</p>
 */
final class RtDirectMeshStorage {
    private static final FloatBuffer EMPTY_FLOATS = ByteBuffer.allocateDirect(0)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().asReadOnlyBuffer();
    private static final long BYTES_PER_QUAD = 216L;

    private ByteBuffer backing;
    private FloatBuffer positions;
    private FloatBuffer normals;
    private FloatBuffer textureCoordinates;
    private FloatBuffer lightmapCoordinates;
    private IntBuffer colors;
    private IntBuffer indices;
    private LongBuffer materialIds;
    private final int byteCount;

    RtDirectMeshStorage(int quadCount) {
        if (quadCount <= 0 || quadCount > RtSectionQuadWalker.MAX_QUADS) {
            throw new IllegalArgumentException("quadCount is outside the admitted range");
        }
        int vertices = Math.multiplyExact(quadCount, 4);
        int positionElements = Math.multiplyExact(vertices, 3);
        int attributeElements = Math.multiplyExact(vertices, 2);
        int indexElements = Math.multiplyExact(quadCount, 6);
        int materialElements = Math.multiplyExact(quadCount, 2);

        byteCount = Math.toIntExact(Math.multiplyExact(BYTES_PER_QUAD, quadCount));
        backing = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder());
        int offset = 0;
        positions = floats(offset, positionElements);
        offset = Math.addExact(offset, Math.multiplyExact(positionElements, Float.BYTES));
        normals = floats(offset, positionElements);
        offset = Math.addExact(offset, Math.multiplyExact(positionElements, Float.BYTES));
        textureCoordinates = floats(offset, attributeElements);
        offset = Math.addExact(offset, Math.multiplyExact(attributeElements, Float.BYTES));
        lightmapCoordinates = floats(offset, attributeElements);
        offset = Math.addExact(offset, Math.multiplyExact(attributeElements, Float.BYTES));
        colors = ints(offset, vertices);
        offset = Math.addExact(offset, Math.multiplyExact(vertices, Integer.BYTES));
        indices = ints(offset, indexElements);
        offset = Math.addExact(offset, Math.multiplyExact(indexElements, Integer.BYTES));
        materialIds = longs(offset, materialElements);
        offset = Math.addExact(offset, Math.multiplyExact(materialElements, Long.BYTES));
        if (offset != byteCount) {
            throw new IllegalStateException("direct mesh layout byte count diverged");
        }
    }

    static long retainedBytes(int quadCount) {
        if (quadCount < 0 || quadCount > RtSectionQuadWalker.MAX_QUADS) {
            throw new IllegalArgumentException("quadCount is outside the admitted range");
        }
        return Math.multiplyExact(BYTES_PER_QUAD, quadCount);
    }

    void position(int element, float value) {
        requireWritable().positions.put(element, value);
    }

    void normal(int element, float value) {
        requireWritable().normals.put(element, value);
    }

    void textureCoordinate(int element, float value) {
        requireWritable().textureCoordinates.put(element, value);
    }

    void lightmapCoordinate(int element, float value) {
        requireWritable().lightmapCoordinates.put(element, value);
    }

    void color(int element, int value) {
        requireWritable().colors.put(element, value);
    }

    void index(int element, int value) {
        requireWritable().indices.put(element, value);
    }

    void materialId(int element, long value) {
        requireWritable().materialIds.put(element, value);
    }

    MeshAsset seal(long meshId) {
        requireWritable();
        FloatBuffer immutablePositions = positions.asReadOnlyBuffer();
        FloatBuffer immutableNormals = normals.asReadOnlyBuffer();
        FloatBuffer immutableTextureCoordinates = textureCoordinates.asReadOnlyBuffer();
        FloatBuffer immutableLightmapCoordinates = lightmapCoordinates.asReadOnlyBuffer();
        IntBuffer immutableColors = colors.asReadOnlyBuffer();
        IntBuffer immutableIndices = indices.asReadOnlyBuffer();
        LongBuffer immutableMaterialIds = materialIds.asReadOnlyBuffer();
        try {
            return MeshAsset.wrapImmutableDirect(
                    meshId,
                    immutablePositions,
                    immutableNormals,
                    EMPTY_FLOATS,
                    immutableTextureCoordinates,
                    immutableLightmapCoordinates,
                    immutableColors,
                    immutableIndices,
                    immutableMaterialIds
            );
        } finally {
            // The asset's read-only views keep the allocation alive. Dropping every writable view
            // here is the ownership transfer required by wrapImmutableDirect, including failures.
            backing = null;
            positions = null;
            normals = null;
            textureCoordinates = null;
            lightmapCoordinates = null;
            colors = null;
            indices = null;
            materialIds = null;
        }
    }

    int byteCount() {
        return byteCount;
    }

    private RtDirectMeshStorage requireWritable() {
        if (backing == null) throw new IllegalStateException("direct mesh storage is sealed");
        return this;
    }

    private FloatBuffer floats(int offset, int elements) {
        return backing.slice(offset, Math.multiplyExact(elements, Float.BYTES))
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private IntBuffer ints(int offset, int elements) {
        return backing.slice(offset, Math.multiplyExact(elements, Integer.BYTES))
                .order(ByteOrder.nativeOrder()).asIntBuffer();
    }

    private LongBuffer longs(int offset, int elements) {
        return backing.slice(offset, Math.multiplyExact(elements, Long.BYTES))
                .order(ByteOrder.nativeOrder()).asLongBuffer();
    }
}
