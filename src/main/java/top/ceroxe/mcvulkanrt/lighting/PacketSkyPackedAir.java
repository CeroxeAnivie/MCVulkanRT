package top.ceroxe.mcvulkanrt.lighting;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;

/** Proves exactly the part of a 26.2 block section that the packet heightmap would skip. */
final class PacketSkyPackedAir {
    private static final int COLUMNS = 256, GROUPS = COLUMNS / Long.SIZE, SECTION_SIZE = 16 * COLUMNS;
    private static final Access ACCESS = Access.resolve();

    // Data is a private nested record. Read the volatile reference once so that the palette
    // and storage belong to the same snapshot. Cache only the layout, never a packet's data.
    private record Access(VarHandle data, VarHandle storage, VarHandle palette) {
        static Access resolve() {
            try {
                var lookup = MethodHandles.privateLookupIn(PalettedContainer.class, MethodHandles.lookup());
                var field = PalettedContainer.class.getDeclaredField("data");
                var type = field.getType();
                var recordLookup = MethodHandles.privateLookupIn(type, lookup);
                return new Access(lookup.unreflectVarHandle(field), recordLookup.findVarHandle(type, "storage", BitStorage.class),
                        recordLookup.findVarHandle(type, "palette", Palette.class));
            } catch (ReflectiveOperationException | SecurityException unavailable) {
                return null;
            }
        }
    }

    static boolean matches(PalettedContainer<BlockState> states, int base, int[] firstAir, int lowestColumn, long[] starts) {
        if (ACCESS == null || states.getClass() != PalettedContainer.class) return false;
        Object data = ACCESS.data.getVolatile(states);
        BitStorage storage = (BitStorage) ACCESS.storage.get(data);
        Palette<?> palette = (Palette<?>) ACCESS.palette.get(data);
        if (storage.getSize() != SECTION_SIZE) return false;
        if (storage.getClass() == ZeroBitStorage.class) return palette.valueFor(0) == Blocks.AIR.defaultBlockState();
        if (storage.getClass() != SimpleBitStorage.class) return false;

        int bits = storage.getBits();
        if (bits < 1 || bits > 32) return false;
        int lanes = Long.SIZE / bits;
        long[] words = storage.getRaw();
        if (words.length != Math.ceilDiv(SECTION_SIZE, lanes)) return false;

        // The lowest column always contributes at least one selected lane in this section.
        // Resolve its actual ID without idFor(), which can modify a local palette.
        int firstY = Math.max(0, firstAir[lowestColumn] - base);
        int airId = storage.get(firstY * COLUMNS + lowestColumn);
        if (palette.valueFor(airId) != Blocks.AIR.defaultBlockState()) return false;
        return matchesWords(words, bits, airId, base, firstAir, starts);
    }

    static boolean matchesWords(long[] words, int bits, int airId, int base, int[] firstAir, long[] starts) {
        Arrays.fill(starts, 0L);
        for (int column = 0; column < COLUMNS; column++) {
            int y = Math.max(0, firstAir[column] - base);
            if (y < 16) starts[y * GROUPS + column / Long.SIZE] |= 1L << (column % Long.SIZE);
        }
        int lanes = Long.SIZE / bits;
        long laneMask = (1L << bits) - 1;
        // One low bit per complete ID field. SimpleBitStorage leaves any high padding unused.
        long laneStarts = Long.divideUnsigned(-1L >>> (Long.SIZE % bits), laneMask);
        long airWord = laneStarts * airId;
        for (int group = 0; group < starts.length; group++) {
            if (group >= GROUPS) starts[group] |= starts[group - GROUPS];
            long remaining = starts[group];
            while (remaining != 0) {
                int first = Long.numberOfTrailingZeros(remaining);
                int index = group * Long.SIZE + first;
                int word = index / lanes, lane = index % lanes;
                long different = words[word] ^ airWord;
                if (different != 0) {
                    // Expand the selected columns into full ID fields. Ignore terrain below
                    // other columns' surfaces, as well as row, group and final-word padding.
                    long selected = (remaining >>> first) << lane;
                    if ((different & (Long.expand(selected, laneStarts) * laneMask)) != 0) return false;
                }
                int next = first + lanes - lane;
                if (next >= Long.SIZE) break;
                remaining &= -1L << next;
            }
        }
        return true;
    }

    private PacketSkyPackedAir() {}
}
