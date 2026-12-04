package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Exact atlas coordinates in native corner order. Repeated faces share one eight-float row. */
final class TerrainAtlasCoordinates {
    private static final int CORNERS = 4, WIDTH = 8, MAX_ROWS = 256;
    private static final int BLOCK_STRIDE = 28, UV_OFFSET = 16;
    private final int[] bits;
    private final byte[] rows;

    private TerrainAtlasCoordinates(int[] bits, byte[] rows) {
        this.bits = bits;
        this.rows = rows;
    }

    private static int read(ByteBuffer source, int face, int component) {
        return source.getInt(source.position() + (face * CORNERS + component / 2) * BLOCK_STRIDE
                + UV_OFFSET + (component % 2) * Integer.BYTES);
    }

    static TerrainAtlasCoordinates capture(ByteBuffer source, int vertices) {
        int faces = vertices / CORNERS;
        if (faces < 16) return raw(source, faces);
        Scratch scratch = SCRATCH.get();
        Arrays.fill(scratch.table, 0);
        int size = 0;
        byte[] rows = new byte[faces];
        for (int face = 0; face < faces; face++) {
            int hash = 1;
            for (int i = 0; i < WIDTH; i++) {
                int value = read(source, face, i);
                scratch.face[i] = value;
                hash = 31 * hash + value;
            }
            int slot = (hash ^ (hash >>> 16)) & (scratch.table.length - 1);
            int row;
            while ((row = scratch.table[slot] - 1) >= 0 && !Arrays.equals(scratch.face, 0, WIDTH,
                    scratch.dictionary, row * WIDTH, (row + 1) * WIDTH)) {
                slot = (slot + 1) & (scratch.table.length - 1);
            }
            if (row < 0) {
                if (size == MAX_ROWS || (size + 1L) * WIDTH * Integer.BYTES + faces >= (long)faces * WIDTH * Integer.BYTES)
                    return raw(source, faces);
                row = size++;
                System.arraycopy(scratch.face, 0, scratch.dictionary, row * WIDTH, WIDTH);
                scratch.table[slot] = row + 1;
            }
            rows[face] = (byte)row;
        }
        return new TerrainAtlasCoordinates(Arrays.copyOf(scratch.dictionary, size * WIDTH), rows);
    }

    private static TerrainAtlasCoordinates raw(ByteBuffer source, int faces) {
        int[] bits = new int[faces * WIDTH];
        for (int face = 0; face < faces; face++) for (int i = 0; i < WIDTH; i++)
            bits[face * WIDTH + i] = read(source, face, i);
        return new TerrainAtlasCoordinates(bits, null);
    }

    // Fixed scratch on the section compiler only. Published geometry owns its own rows and dictionary.
    private static final class Scratch {
        final int[] dictionary = new int[MAX_ROWS * WIDTH], table = new int[MAX_ROWS * 2], face = new int[WIDTH];
    }
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    float get(int i) {
        int offset = rows == null ? i : Byte.toUnsignedInt(rows[i / WIDTH]) * WIDTH + i % WIDTH;
        return Float.intBitsToFloat(bits[offset]);
    }

    long bytes() { return (long)bits.length * Integer.BYTES + (rows == null ? 0 : rows.length); }

    // Rows are numbered in order of first appearance, making the encoding deterministic.
    static boolean same(TerrainAtlasCoordinates a, TerrainAtlasCoordinates b) {
        return a == b || a != null && b != null && Arrays.equals(a.rows, b.rows) && Arrays.equals(a.bits, b.bits);
    }
}
