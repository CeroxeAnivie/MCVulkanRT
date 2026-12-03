package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;

/** Cells behind closed opaque surfaces from either winding. Built by the terrain compiler. */
final class SealedSectionCells {
    private static final int SIDE = 16, CELLS = SIDE * SIDE * SIDE;
    private static final int[] STEP = {1, SIDE, SIDE * SIDE};
    private static final ThreadLocal<Builder> BUILDERS = ThreadLocal.withInitial(Builder::new);
    private final long[] cells;

    private SealedSectionCells(long[] cells) { this.cells = cells; }

    static SealedSectionCells fromOpaqueQuads(float[] positions) {
        if (positions.length < 6 * 12) return null;
        Builder builder = BUILDERS.get();
        Arrays.fill(builder.barriers, (byte) 0);
        int directions = 0;
        for (int i = 0; i < positions.length; i += 12) directions |= builder.addFace(positions, i);
        if (directions != 63 || !builder.flood(false)) return null;
        System.arraycopy(builder.visited, 0, builder.firstPass, 0, builder.visited.length);
        if (!builder.flood(true)) return null;
        long[] sealed = null;
        for (int i = 0; i < builder.visited.length; i++) {
            long bits = ~(builder.firstPass[i] | builder.visited[i]);
            if (bits == 0) continue;
            if (sealed == null) sealed = new long[CELLS / Long.SIZE];
            sealed[i] = bits;
        }
        return sealed == null ? null : new SealedSectionCells(sealed);
    }

    boolean hides(int x, int y, int z, double[] box, double eyeX, double eyeY, double eyeZ) {
        // Give the near plane and ray-origin offsets clearance, including FP32 world-space rounding.
        double padding = Math.max(.125, 4.0 * Math.max(Math.ulp((float) x), Math.max(Math.ulp((float) y), Math.ulp((float) z))));
        if (!(eyeX < x - 1 || eyeX > x + 17 || eyeY < y - 1 || eyeY > y + 17 || eyeZ < z - 1 || eyeZ > z + 17)) return false;
        double x0 = box[0] - x - padding, y0 = box[1] - y - padding, z0 = box[2] - z - padding;
        double x1 = box[3] - x + padding, y1 = box[4] - y + padding, z1 = box[5] - z + padding;
        if (!(x0 >= 0 && y0 >= 0 && z0 >= 0 && x1 < SIDE && y1 < SIDE && z1 < SIDE
                && box[0] <= box[3] && box[1] <= box[4] && box[2] <= box[5])) return false;
        return covers((int) x0, (int) y0, (int) z0, (int) x1, (int) y1, (int) z1);
    }

    /** Inclusive section-local cell bounds. Every cell touched by the whole part must qualify. */
    boolean covers(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (x0 < 0 || y0 < 0 || z0 < 0 || x1 >= SIDE || y1 >= SIDE || z1 >= SIDE
                || x1 < x0 || y1 < y0 || z1 < z0) return false;
        long row = ((2L << (x1 - x0)) - 1) << x0;
        for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) {
            int start = z * SIDE * SIDE + y * SIDE;
            long mask = row << (start & 63);
            if ((cells[start >>> 6] & mask) != mask) return false;
        }
        return true;
    }

    long bytes() { return cells.length * (long) Long.BYTES; }

    private static final class Builder {
        // Even bit: a front face blocks travel towards -axis. Odd bit: towards +axis.
        final byte[] barriers = new byte[CELLS];
        final short[] queue = new short[CELLS];
        final long[] visited = new long[CELLS / Long.SIZE], firstPass = new long[CELLS / Long.SIZE];
        int tail;

        int addFace(float[] p, int i) {
            int axis = p[i] == p[i + 6] ? 0 : p[i + 1] == p[i + 7] ? 1 : 2;
            int u = (axis + 1) % 3, v = (axis + 2) % 3;
            float plane = p[i + axis];
            // Section edges are always open: the neighboring mesh may not be resident.
            if (!(plane >= 1 && plane < SIDE) || plane != (int) plane || p[i + 3 + axis] != plane
                    || p[i + 6 + axis] != plane || p[i + 9 + axis] != plane) return 0;
            float u0 = p[i + u], v0 = p[i + v], u2 = p[i + 6 + u], v2 = p[i + 6 + v];
            float du = u2 - u0, dv = v2 - v0;
            if (Math.abs(du) != 1 || Math.abs(dv) != 1 || u0 != (int) u0 || v0 != (int) v0
                    || u2 != (int) u2 || v2 != (int) v2) return 0;
            int loU = (int) Math.min(u0, u2), loV = (int) Math.min(v0, v2);
            if (loU < 0 || loU >= SIDE || loV < 0 || loV >= SIDE) return 0;
            int sign;
            if (p[i + 3 + u] == u2 && p[i + 3 + v] == v0 && p[i + 9 + u] == u0 && p[i + 9 + v] == v2) sign = 1;
            else if (p[i + 3 + u] == u0 && p[i + 3 + v] == v2 && p[i + 9 + u] == u2 && p[i + 9 + v] == v0) sign = -1;
            else return 0;
            boolean positiveNormal = sign * du * dv > 0;
            int cell = ((int) plane - (positiveNormal ? 0 : 1)) * STEP[axis] + loU * STEP[u] + loV * STEP[v];
            int direction = 1 << (2 * axis + (positiveNormal ? 0 : 1));
            barriers[cell] |= (byte) direction;
            return direction;
        }

        boolean flood(boolean reverse) {
            Arrays.fill(visited, 0);
            tail = 0;
            for (int a = 0; a < SIDE; a++) for (int b = 0; b < SIDE; b++) {
                int xFace = (a << 4) + (b << 8), yFace = a + (b << 8), zFace = a + (b << 4);
                visit(xFace); visit(xFace + 15);
                visit(yFace); visit(yFace + (15 << 4));
                visit(zFace); visit(zFace + (15 << 8));
            }
            for (int head = 0; head < tail; head++) {
                int cell = queue[head];
                for (int axis = 0; axis < 3; axis++) {
                    int coordinate = (cell >>> (axis * 4)) & 15, step = STEP[axis], bit = 1 << (axis * 2);
                    if (coordinate > 0 && (reverse ? (barriers[cell - step] & (bit << 1)) : (barriers[cell] & bit)) == 0) visit(cell - step);
                    if (coordinate < 15 && (reverse ? (barriers[cell + step] & bit) : (barriers[cell] & (bit << 1))) == 0) visit(cell + step);
                }
            }
            return tail < CELLS;
        }

        private void visit(int cell) {
            long bit = 1L << (cell & 63);
            int word = cell >>> 6;
            if ((visited[word] & bit) != 0) return;
            visited[word] |= bit;
            queue[tail++] = (short) cell;
        }
    }
}
