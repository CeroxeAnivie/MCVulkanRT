package top.ceroxe.mcvulkanrt.lighting;

import java.util.Random;
import net.minecraft.util.SimpleBitStorage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PacketSkyPackedAirTest {
    @Test void selectedFieldsMatchScalarReadsAcrossWordsRowsAndPadding() {
        var random = new Random(0x26_02_aa);
        int base = 32;
        int[] first = new int[256];
        long[] scratch = new long[64];
        for (int bits = 1; bits <= 32; bits++) {
            int lanes = Long.SIZE / bits;
            int air = bits == 32 ? 0x76543210 : (int)((1L << bits) - 1);
            var storage = new SimpleBitStorage(bits, 4096);
            for (int i = 0; i < first.length; i++) first[i] = base - 4 + random.nextInt(25);
            for (int i = 0; i < 4096; i++) storage.set(i, base + (i >> 8) >= first[i & 255] ? air : 0);
            // Poison high padding, including unused lanes in the last word. Neither is a block.
            long[] words = storage.getRaw();
            for (int w = 0; w < words.length; w++) {
                int used = Math.min(lanes, 4096 - w * lanes) * bits;
                if (used < Long.SIZE) words[w] |= -1L << used;
            }
            assertTrue(PacketSkyPackedAir.matchesWords(words, bits, air, base, first, scratch), "bits=" + bits);
            for (int i : new int[] {0, 1, lanes - 1, lanes, 63, 64, 127, 128, 254, 255, 256, 257, 2047, 4094, 4095}) {
                int saved = storage.get(i);
                storage.set(i, air ^ 1);
                assertEquals(scalarMatches(storage, air, base, first),
                        PacketSkyPackedAir.matchesWords(words, bits, air, base, first, scratch), "bits=" + bits + " i=" + i);
                storage.set(i, saved);
            }
        }
    }

    private static boolean scalarMatches(SimpleBitStorage storage, int air, int base, int[] first) {
        for (int i = 0; i < 4096; i++) {
            if (base + (i >> 8) >= first[i & 255] && storage.get(i) != air) return false;
        }
        return true;
    }
}
