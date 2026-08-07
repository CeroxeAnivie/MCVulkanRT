package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;

/**
 * Bounded final-vertex moving-block capture.
 *
 * <p>The vanilla tessellator supplies the only authoritative per-vertex AO, tint and light
 * values. A block is therefore committed only after its complete final quad stream is available;
 * an exception or capacity failure rolls its quads back without advancing the public ledger.</p>
 */
final class RtMovingBlockPayloadBuffer {
    private static final RtMovingBlockOwnerKind[] OWNER_KINDS = RtMovingBlockOwnerKind.values();
    private static final int BLOCK_CAPACITY = RtTransientKind.MOVING_BLOCK.maximumPerFrame();
    // 32K is enough for the normal 4K moving-block budget while bounding retained owner memory.
    private static final int QUAD_CAPACITY = 32_768;

    private final byte[] ownerKinds = new byte[BLOCK_CAPACITY];
    private final long[] ownerKeys = new long[BLOCK_CAPACITY];
    private final long[] blockPositions = new long[BLOCK_CAPACITY];
    private final long[] seedPositions = new long[BLOCK_CAPACITY];
    private final int[] blockStateIds = new int[BLOCK_CAPACITY];
    private final int[] firstQuads = new int[BLOCK_CAPACITY];
    private final int[] quadCounts = new int[BLOCK_CAPACITY];
    private final RtMatrix4fStore transforms = new RtMatrix4fStore(BLOCK_CAPACITY);

    private final float[] positions = new float[QUAD_CAPACITY * 12];
    private final float[] normals = new float[QUAD_CAPACITY * 3];
    private final float[] uvs = new float[QUAD_CAPACITY * 8];
    private final int[] colors = new int[QUAD_CAPACITY * 4];
    private final int[] lights = new int[QUAD_CAPACITY * 4];
    private final int[] spriteIds = new int[QUAD_CAPACITY];
    private final int[] layers = new int[QUAD_CAPACITY];
    private final int[] directions = new int[QUAD_CAPACITY];
    private final int[] overlays = new int[QUAD_CAPACITY];

    private int size;
    private int quadSize;
    private int openBlock = -1;
    private int openQuadStart;
    private boolean openOverflowed;

    void clear() {
        size = 0;
        quadSize = 0;
        openBlock = -1;
        openQuadStart = 0;
        openOverflowed = false;
    }

    boolean begin(
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long blockPosition,
            long seedPosition,
            int blockStateId,
            Matrix4fc transform
    ) {
        if (openBlock >= 0 || size == BLOCK_CAPACITY) return false;
        if (ownerKind == null || ownerKind == RtMovingBlockOwnerKind.UNKNOWN
                || ownerKey == Long.MIN_VALUE || blockStateId < 0) {
            throw new IllegalArgumentException("invalid moving-block identity");
        }
        openBlock = size;
        openQuadStart = quadSize;
        openOverflowed = false;
        ownerKinds[openBlock] = (byte) ownerKind.ordinal();
        ownerKeys[openBlock] = ownerKey;
        blockPositions[openBlock] = blockPosition;
        seedPositions[openBlock] = seedPosition;
        blockStateIds[openBlock] = blockStateId;
        transforms.write(openBlock, transform);
        return true;
    }

    boolean addQuad(RtMovingBlockQuadScratch quad) {
        if (openBlock < 0) throw new IllegalStateException("moving-block quad has no owner");
        if (openOverflowed || quadSize == QUAD_CAPACITY) {
            openOverflowed = true;
            return false;
        }
        quad.requireValid();
        int index = quadSize;
        System.arraycopy(quad.positions, 0, positions, index * 12, 12);
        System.arraycopy(quad.normal, 0, normals, index * 3, 3);
        System.arraycopy(quad.uvs, 0, uvs, index * 8, 8);
        System.arraycopy(quad.colors, 0, colors, index * 4, 4);
        System.arraycopy(quad.lights, 0, lights, index * 4, 4);
        spriteIds[index] = quad.spriteId;
        layers[index] = quad.layer;
        directions[index] = quad.direction;
        overlays[index] = quad.overlay;
        quadSize++;
        return true;
    }

    boolean end(boolean commit) {
        if (openBlock < 0) throw new IllegalStateException("moving-block owner is not open");
        int block = openBlock;
        boolean accepted = commit && !openOverflowed;
        if (accepted && quadSize != openQuadStart) {
            firstQuads[block] = openQuadStart;
            quadCounts[block] = quadSize - openQuadStart;
            size++;
        } else if (!accepted) {
            quadSize = openQuadStart;
        }
        openBlock = -1;
        openOverflowed = false;
        return accepted;
    }

    boolean open() { return openBlock >= 0; }
    boolean openOverflowed() { return openOverflowed; }
    int size() { return size; }
    int quadSize() { return quadSize; }
    RtMovingBlockOwnerKind ownerKind(int index) {
        return OWNER_KINDS[Byte.toUnsignedInt(ownerKinds[index])];
    }
    long ownerKey(int index) { return ownerKeys[index]; }
    long blockPosition(int index) { return blockPositions[index]; }
    long seedPosition(int index) { return seedPositions[index]; }
    int blockStateId(int index) { return blockStateIds[index]; }
    int firstQuad(int index) { return firstQuads[index]; }
    int quadCount(int index) { return quadCounts[index]; }
    float transform(int index, int component) { return transforms.value(index, component); }
    float position(int quad, int component) { return positions[quad * 12 + component]; }
    float normal(int quad, int component) { return normals[quad * 3 + component]; }
    float uv(int quad, int component) { return uvs[quad * 8 + component]; }
    int color(int quad, int vertex) { return colors[quad * 4 + vertex]; }
    int light(int quad, int vertex) { return lights[quad * 4 + vertex]; }
    int spriteId(int quad) { return spriteIds[quad]; }
    int layer(int quad) { return layers[quad]; }
    int direction(int quad) { return directions[quad]; }
    int overlay(int quad) { return overlays[quad]; }

    RtMovingBlockPayloadSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return new RtMovingBlockPayloadSnapshot(
                ownerKind(index), ownerKeys[index], blockPositions[index],
                seedPositions[index], blockStateIds[index],
                transforms.snapshot(index),
                firstQuads[index], quadCounts[index]
        );
    }

    RtMovingBlockQuadSnapshot quadSnapshot(int index) {
        if (index < 0 || index >= quadSize) throw new IndexOutOfBoundsException(index);
        return new RtMovingBlockQuadSnapshot(
                copy(positions, index * 12, 12), copy(normals, index * 3, 3),
                copy(uvs, index * 8, 8), copy(colors, index * 4, 4), copy(lights, index * 4, 4),
                spriteIds[index], layers[index], directions[index], overlays[index]
        );
    }

    long payloadBytes() {
        return size * (3L * Long.BYTES + 3L * Integer.BYTES + Byte.BYTES
                + RtMatrix4fStore.bytesPerEntry())
                + quadSize * (23L * Float.BYTES + 12L * Integer.BYTES);
    }

    private static float[] copy(float[] source, int offset, int length) {
        float[] result = new float[length];
        System.arraycopy(source, offset, result, 0, length);
        return result;
    }

    private static int[] copy(int[] source, int offset, int length) {
        int[] result = new int[length];
        System.arraycopy(source, offset, result, 0, length);
        return result;
    }
}
