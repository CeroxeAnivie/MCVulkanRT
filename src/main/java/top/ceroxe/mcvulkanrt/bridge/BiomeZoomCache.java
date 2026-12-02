package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;
import net.minecraft.core.Holder;
import net.minecraft.util.LinearCongruentialGenerator;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;

/** Exact biome zoom selection, shared across biome sources with the same zoom seed. */
public final class BiomeZoomCache {
    private static final int CELL_COUNT = 256;
    private static final int CORNER_COUNT = 512;
    private static final int CELL_POSITIONS = 64;
    private static final int FIDDLE_MASK = 1023;
    private static final int CORNER_PRESENT = 1 << 30;
    private static final ThreadLocal<BiomeZoomCache> LOCAL = ThreadLocal.withInitial(BiomeZoomCache::new);

    private final int[] cellX = new int[CELL_COUNT];
    private final int[] cellY = new int[CELL_COUNT];
    private final int[] cellZ = new int[CELL_COUNT];
    private final long[] knownSelections = new long[CELL_COUNT];
    private final byte[] selections = new byte[CELL_COUNT * CELL_POSITIONS];
    private final int[] cornerX = new int[CORNER_COUNT];
    private final int[] cornerY = new int[CORNER_COUNT];
    private final int[] cornerZ = new int[CORNER_COUNT];
    private final int[] cornerFiddles = new int[CORNER_COUNT];
    private long seed;

    private BiomeZoomCache() {}

    public static Holder<Biome> sample(BiomeManager.NoiseBiomeSource source, long seed, int x, int y, int z) {
        // The biome zoom lattice is shifted two blocks relative to quart coordinates.
        int shiftedX = x - 2, shiftedY = y - 2, shiftedZ = z - 2;
        int quartX = shiftedX >> 2, quartY = shiftedY >> 2, quartZ = shiftedZ >> 2;
        int corner = LOCAL.get().select(seed, quartX, quartY, quartZ, shiftedX & 3, shiftedY & 3, shiftedZ & 3);
        return source.getNoiseBiome(quartX + (corner >> 2), quartY + ((corner >> 1) & 1), quartZ + (corner & 1));
    }

    private int select(long seed, int x, int y, int z, int localX, int localY, int localZ) {
        if (this.seed != seed) {
            this.seed = seed;
            Arrays.fill(knownSelections, 0);
            Arrays.fill(cornerFiddles, 0);
        }
        int slot = hash(x, y, z) & (CELL_COUNT - 1);
        if (cellX[slot] != x || cellY[slot] != y || cellZ[slot] != z) {
            cellX[slot] = x;
            cellY[slot] = y;
            cellZ[slot] = z;
            knownSelections[slot] = 0;
        }
        int localIndex = (localX * 4 + localY) * 4 + localZ;
        int selection = slot * CELL_POSITIONS + localIndex;
        long bit = 1L << localIndex;
        if ((knownSelections[slot] & bit) != 0) return selections[selection];

        int nearest = nearestCorner(x, y, z, localX * .25, localY * .25, localZ * .25);
        selections[selection] = (byte) nearest;
        knownSelections[slot] |= bit;
        return nearest;
    }

    private int nearestCorner(int x, int y, int z, double offsetX, double offsetY, double offsetZ) {
        int nearest = 0;
        double best = Double.POSITIVE_INFINITY;
        for (int corner = 0; corner < 8; corner++) {
            int dx = corner >> 2, dy = (corner >> 1) & 1, dz = corner & 1;
            int fiddles = cornerFiddles(x + dx, y + dy, z + dz);
            double fx = offsetX - dx + fiddle(fiddles);
            double fy = offsetY - dy + fiddle(fiddles >>> 10);
            double fz = offsetZ - dz + fiddle(fiddles >>> 20);
            // Keep vanilla's summation and tie order, including floating-point ties.
            double distance = fz * fz + fy * fy + fx * fx;
            if (distance < best) {
                best = distance;
                nearest = corner;
            }
        }
        return nearest;
    }

    private int cornerFiddles(int x, int y, int z) {
        int slot = hash(x, y, z) & (CORNER_COUNT - 1);
        int cached = cornerFiddles[slot];
        if (cached != 0 && cornerX[slot] == x && cornerY[slot] == y && cornerZ[slot] == z) return cached;

        long state = LinearCongruentialGenerator.next(seed, x);
        state = LinearCongruentialGenerator.next(state, y);
        state = LinearCongruentialGenerator.next(state, z);
        state = LinearCongruentialGenerator.next(state, x);
        state = LinearCongruentialGenerator.next(state, y);
        state = LinearCongruentialGenerator.next(state, z);
        int packed = fiddleBits(state);
        state = LinearCongruentialGenerator.next(state, seed);
        packed |= fiddleBits(state) << 10;
        state = LinearCongruentialGenerator.next(state, seed);
        packed |= fiddleBits(state) << 20;
        cornerX[slot] = x;
        cornerY[slot] = y;
        cornerZ[slot] = z;
        return cornerFiddles[slot] = packed | CORNER_PRESENT;
    }

    private static int fiddleBits(long state) {
        return (int) (state >>> 24) & FIDDLE_MASK;
    }

    private static double fiddle(int packed) {
        return (((packed & FIDDLE_MASK) / 1024.0) - .5) * .9;
    }

    private static int hash(int x, int y, int z) {
        int hash = x * 0x8da6b343 ^ y * 0xd8163841 ^ z * 0xcb1ab31f;
        return hash ^ (hash >>> 16);
    }
}
