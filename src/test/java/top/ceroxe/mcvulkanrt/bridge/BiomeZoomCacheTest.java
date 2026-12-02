package top.ceroxe.mcvulkanrt.bridge;

import java.util.SplittableRandom;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class BiomeZoomCacheTest {
    @Test
    void selectsTheSameSourceCoordinatesAcrossCellsSeedsAndColdQueries() {
        var expected = new CoordinateSource();
        var actual = new CoordinateSource();
        var random = new SplittableRandom(1122);
        for (long seed : new long[] {0, Long.MIN_VALUE, 9127920076398671465L, -1, 0}) {
            var vanilla = new BiomeManager(expected, seed);
            for (int y = -66; y < -53; y++) {
                for (int z = 103; z < 122; z++) {
                    for (int x = -863; x < -842; x++) {
                        compare(vanilla, expected, actual, seed, new BlockPos(x, y, z));
                        compare(vanilla, expected, actual, seed, new BlockPos(x, y, z));
                    }
                }
            }
            for (int i = 0; i < 5_000; i++) {
                compare(vanilla, expected, actual, seed, new BlockPos(random.nextInt(), random.nextInt(), random.nextInt()));
            }
            compare(vanilla, expected, actual, seed, new BlockPos(Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE + 1));
        }
    }

    private static void compare(BiomeManager vanilla, CoordinateSource expected, CoordinateSource actual, long seed, BlockPos position) {
        vanilla.getBiome(position);
        BiomeZoomCache.sample(actual, seed, position.getX(), position.getY(), position.getZ());
        assertEquals(expected.x, actual.x);
        assertEquals(expected.y, actual.y);
        assertEquals(expected.z, actual.z);
    }

    private static final class CoordinateSource implements BiomeManager.NoiseBiomeSource {
        int x, y, z;

        @Override public Holder<Biome> getNoiseBiome(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
            return null;
        }
    }
}
