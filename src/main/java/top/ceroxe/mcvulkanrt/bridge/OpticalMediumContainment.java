package top.ceroxe.mcvulkanrt.bridge;

/** Immutable section-local index for positive-Y winding queries. */
final class OpticalMediumContainment {
    private static final int SECTION_SIZE = 16;
    private static final int INDEX_THRESHOLD = 64;
    private static final long WORD_MASK = 0xffff_ffffL;

    private final float[] positions;
    private final int[] indices;
    private final float minX, minY, minZ, maxX, maxY, maxZ;
    private final int[] offsets, candidates;

    OpticalMediumContainment(float[] positions, int[] indices) {
        this.positions = positions;
        this.indices = indices;
        float lowX = Float.POSITIVE_INFINITY, lowY = lowX, lowZ = lowX;
        float highX = Float.NEGATIVE_INFINITY, highY = highX, highZ = highX;
        for (int index : indices) {
            int p = 3 * index;
            float x = positions[p], y = positions[p + 1], z = positions[p + 2];
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                throw new IllegalArgumentException("Non-finite optical medium vertex");
            }
            lowX = Math.min(lowX, x); lowY = Math.min(lowY, y); lowZ = Math.min(lowZ, z);
            highX = Math.max(highX, x); highY = Math.max(highY, y); highZ = Math.max(highZ, z);
        }
        minX = lowX; minY = lowY; minZ = lowZ;
        maxX = highX; maxY = highY; maxZ = highZ;
        if (indices.length >= 3 * INDEX_THRESHOLD && minX >= 0 && minZ >= 0
                && maxX <= SECTION_SIZE && maxZ <= SECTION_SIZE) {
            offsets = new int[SECTION_SIZE * SECTION_SIZE + 1];
            binTriangles(offsets, null);
            for (int i = 1; i < offsets.length; i++) offsets[i] += offsets[i - 1];
            candidates = new int[offsets[offsets.length - 1]];
            binTriangles(offsets.clone(), candidates);
        } else {
            offsets = null;
            candidates = null;
        }
    }

    long indexBytes() {
        return offsets == null ? 0 : ((long) offsets.length + candidates.length) * Integer.BYTES;
    }

    boolean contains(float x, float y, float z) {
        if (!(x >= minX && x < maxX && y >= minY && y < maxY && z >= minZ && z < maxZ)) return false;
        int winding = 0;
        if (offsets == null) {
            for (int i = 0; i < indices.length; i += 3) winding += crossing(i, 0, x, y, z);
        } else {
            int column = (int) x + SECTION_SIZE * (int) z;
            for (int i = offsets[column], end = offsets[column + 1]; i < end; i++) {
                int entry = candidates[i];
                winding += entry < 0 ? crossing(~entry, -1, x, y, z) : crossing(entry, 1, x, y, z);
            }
        }
        return winding != 0;
    }

    private void binTriangles(int[] cursor, int[] triangles) {
        for (int i = 0; i < indices.length; i += 3) {
            int a = 3 * indices[i], b = 3 * indices[i + 1], c = 3 * indices[i + 2];
            float ax = positions[a], az = positions[a + 2], bx = positions[b], bz = positions[b + 2];
            float cx = positions[c], cz = positions[c + 2];
            int area = orient(ax, az, bx, bz, cx, cz);
            if (area == 0) continue;
            int x0 = (int) Math.min(ax, Math.min(bx, cx)), x1 = (int) Math.ceil(Math.max(ax, Math.max(bx, cx)));
            int z0 = (int) Math.min(az, Math.min(bz, cz)), z1 = (int) Math.ceil(Math.max(az, Math.max(bz, cz)));
            for (int z = z0; z < z1; z++) {
                for (int x = x0; x < x1; x++) {
                    int column = x + SECTION_SIZE * z;
                    if (triangles == null) cursor[column + 1]++;
                    // Encode winding in the sign bit without a second per-candidate array.
                    else triangles[cursor[column]++] = area < 0 ? ~i : i;
                }
            }
        }
    }

    private int crossing(int offset, int area, float x, float y, float z) {
        int a = 3 * indices[offset], b = 3 * indices[offset + 1], c = 3 * indices[offset + 2];
        float ay = positions[a + 1], by = positions[b + 1], cy = positions[c + 1];
        if (y >= Math.max(ay, Math.max(by, cy))) return 0;
        float ax = positions[a], az = positions[a + 2], bx = positions[b], bz = positions[b + 2];
        float cx = positions[c], cz = positions[c + 2];
        if (x < Math.min(ax, Math.min(bx, cx)) || x >= Math.max(ax, Math.max(bx, cx))
                || z < Math.min(az, Math.min(bz, cz)) || z >= Math.max(az, Math.max(bz, cz))) return 0;
        if (area == 0) area = orient(ax, az, bx, bz, cx, cz);
        if (area == 0 || edge(ax, az, bx, bz, x, z) != area || edge(bx, bz, cx, cz, x, z) != area
                || edge(cx, cz, ax, az, x, z) != area) return 0;
        if (y < Math.min(ay, Math.min(by, cy))) return area;

        int side = planeSide(ax, ay, az, bx, by, bz, cx, cy, cz, x, y, z);
        // At an exact hit, apply the same symbolic perturbation as the projected edges.
        if (side == 0) side = orient(ay, az, by, bz, cy, cz);
        if (side == 0) side = orient(ax, ay, bx, by, cx, cy);
        return side == area ? area : 0;
    }

    private static int edge(float ax, float az, float bx, float bz, float x, float z) {
        int side = orient(ax, az, bx, bz, x, z);
        if (side != 0) return side;
        // Ray origin is (x + e, y + e^3, z + e^2) for a positive infinitesimal e.
        // Both owners evaluate a shared edge with opposite signs, including at a vertex.
        if (az != bz) return az > bz ? 1 : -1;
        return bx > ax ? 1 : -1;
    }

    private static int orient(float ax, float az, float bx, float bz, float x, float z) {
        if (ax == bx) return compare(bz, az) * compare(ax, x);
        if (az == bz) return compare(bx, ax) * compare(z, az);
        double u = (double) bx - ax, v = (double) bz - az, s = (double) x - ax, t = (double) z - az;
        double left = u * t, right = v * s, det = left - right;
        if (Math.abs(det) > 1e-15 * (Math.abs(left) + Math.abs(right))) return det > 0 ? 1 : -1;
        // For exact differences, a rounded product tie is resolved by its exact FMA residual.
        if (exactDifference(bx, ax, u) && exactDifference(bz, az, v)
                && exactDifference(x, ax, s) && exactDifference(z, az, t)) {
            if (left != right) return left > right ? 1 : -1;
            return compare(Math.fma(u, t, -left), Math.fma(v, s, -right));
        }
        long carry = 0;
        boolean nonzero = false;
        for (int bit = -320; bit <= 256; bit += 32) {
            long word = carry + determinantWord(ax, az, 1, bx, bz, 1, x, z, 1, bit);
            nonzero |= (int) word != 0;
            carry = word >> 32;
        }
        return carry < 0 ? -1 : carry > 0 || nonzero ? 1 : 0;
    }

    private static boolean exactDifference(float a, float b, double difference) {
        return Math.abs(a) >= Math.abs(b) ? difference - a == -(double) b : difference + b == a;
    }

    private static int compare(double a, double b) {
        return a > b ? 1 : a < b ? -1 : 0;
    }

    private static int planeSide(float ax, float ay, float az, float bx, float by, float bz, float cx, float cy,
            float cz, float x, float y, float z) {
        double u = (double) bx - ax, v = (double) by - ay, w = (double) bz - az;
        double s = (double) cx - ax, t = (double) cy - ay, r = (double) cz - az;
        double px = (double) x - ax, py = (double) y - ay, pz = (double) z - az;
        double a = v * r, b = w * t, c = w * s, d = u * r, e = u * t, f = v * s;
        double det = (a - b) * px + (c - d) * py + (e - f) * pz;
        double scale = (Math.abs(a) + Math.abs(b)) * Math.abs(px) + (Math.abs(c) + Math.abs(d)) * Math.abs(py)
                + (Math.abs(e) + Math.abs(f)) * Math.abs(pz);
        if (Math.abs(det) > 2e-15 * scale) return det > 0 ? 1 : -1;
        // Sum exact radix-2^32 words of the homogeneous determinant, low word first.
        // This cold path keeps boundary decisions exact without allocating wide integers.
        long carry = 0;
        boolean nonzero = false;
        for (int bit = -448; bit <= 384; bit += 32) {
            long word = carry + determinantWord(bx, by, bz, cx, cy, cz, x, y, z, bit)
                    - determinantWord(ax, ay, az, cx, cy, cz, x, y, z, bit)
                    + determinantWord(ax, ay, az, bx, by, bz, x, y, z, bit)
                    - determinantWord(ax, ay, az, bx, by, bz, cx, cy, cz, bit);
            nonzero |= (int) word != 0;
            carry = word >> 32;
        }
        return carry < 0 ? -1 : carry > 0 || nonzero ? 1 : 0;
    }

    private static long determinantWord(float ax, float ay, float az, float bx, float by, float bz,
            float cx, float cy, float cz, int bit) {
        return productWord(ax, by, cz, bit) + productWord(ay, bz, cx, bit) + productWord(az, bx, cy, bit)
                - productWord(ax, bz, cy, bit) - productWord(ay, bx, cz, bit) - productWord(az, by, cx, bit);
    }

    private static long productWord(float a, float b, float c, int bit) {
        if (a == 0 || b == 0 || c == 0) return 0;
        int x = Float.floatToRawIntBits(a), y = Float.floatToRawIntBits(b), z = Float.floatToRawIntBits(c);
        int ex = (x >>> 23) & 255, ey = (y >>> 23) & 255, ez = (z >>> 23) & 255;
        // Unpack the three binary32 factors, including subnormals. Their product is at most 72 bits.
        int shift = bit + 450 - Math.max(1, ex) - Math.max(1, ey) - Math.max(1, ez);
        if (shift <= -32 || shift >= 72) return 0;
        long ab = significand(x, ex) * significand(y, ey), sc = significand(z, ez);
        long low = (ab & WORD_MASK) * sc, high = (ab >>> 32) * sc + (low >>> 32);
        long word;
        if (shift < 0) word = low << -shift;
        else if (shift < 32) word = ((low & WORD_MASK) >>> shift) | (high << (32 - shift));
        else word = high >>> (shift - 32);
        word &= WORD_MASK;
        return (x ^ y ^ z) < 0 ? -word : word;
    }

    private static long significand(int bits, int exponent) {
        return (bits & 0x7f_ffff) | (exponent == 0 ? 0 : 0x80_0000);
    }
}
