package top.ceroxe.mcvulkanrt.lighting;

import java.util.Arrays;
import java.util.function.BiPredicate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.MissingPaletteEntryException;
import net.minecraft.world.level.levelgen.Heightmap;

/** Seeds a packet's initial sky-source scan. No heights or section contents survive the apply. */
public final class PacketSkyLightSurface {
    private static final int WIDTH = 16, COLUMNS = WIDTH * WIDTH;
    // Each chunk packet is consumed on the client thread. No chunk, level or packet references here.
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    public interface Destination {
        void mcvulkanrt$setSkyEdge(int index, int edgeY);
    }

    private static final class Scratch {
        final int[] firstAir = new int[COLUMNS];
        final long[] prefixColumns = new long[WIDTH * (COLUMNS / Long.SIZE)];
    }

    private PacketSkyLightSurface() {}

    public static boolean tryFill(boolean local, ChunkAccess chunk, long[] packetSurface,
            Destination destination, BiPredicate<BlockState, BlockState> edgeOccluded) {
        if (!local || packetSurface == null || !chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE)) return false;
        Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);
        // Wrong-size arrays cause vanilla to re-prime; never mistake a repaired or stale map for this packet's map.
        if (!Arrays.equals(surface.getRawData(), packetSurface)) return false;
        int minY = chunk.getMinY(), height = chunk.getHeight();
        if ((minY & 15) != 0 || (height & 15) != 0 || height <= 0) return false;

        int highest = chunk.getHighestFilledSectionIndex();
        if (highest < 0) return false; // Vanilla already bulk-fills an empty chunk.
        Scratch scratch = SCRATCH.get();
        int lowestColumn = 0;
        for (int i = 0; i < COLUMNS; i++) {
            int offset = surface.getFirstAvailable(i & 15, i >> 4) - minY;
            if (offset < 0 || offset > (highest + 1) * WIDTH) return false;
            scratch.firstAir[i] = offset;
            if (offset < scratch.firstAir[lowestColumn]) lowestColumn = i;
        }
        try {
            if (!matchesSections(chunk.getSections(), highest, lowestColumn, scratch)) return false;
        } catch (MissingPaletteEntryException malformedPalette) {
            return false;
        }

        for (int i = 0; i < COLUMNS; i++) {
            int y = scratch.firstAir[i] - 1;
            BlockState above = Blocks.AIR.defaultBlockState();
            int edge = minY - 1; // ChunkSkyLightSources' internal representation of an open column.
            scan: while (y >= 0) {
                LevelChunkSection section = chunk.getSection(y >> 4);
                if (section.hasOnlyAir()) {
                    // Vanilla does not test an edge on entry into an entirely empty section.
                    above = Blocks.AIR.defaultBlockState();
                    y = (y & ~15) - 1;
                    continue;
                }
                for (int floor = y & ~15; y >= floor; y--) {
                    BlockState below = section.getBlockState(i & 15, y & 15, i >> 4);
                    if (edgeOccluded.test(above, below)) {
                        edge = minY + y + 1;
                        break scan;
                    }
                    above = below;
                }
            }
            destination.mcvulkanrt$setSkyEdge(i, edge);
        }
        return true;
    }

    // A correctly sized map from a local save can still be stale. Prove the skipped prefix
    // contains only canonical air and that the reported top exists, before writing any output.
    private static boolean matchesSections(LevelChunkSection[] sections, int highest, int lowestColumn, Scratch scratch) {
        for (int i = 0; i < COLUMNS; i++) {
            int top = scratch.firstAir[i] - 1;
            if (top < 0) continue;
            LevelChunkSection section = sections[top >> 4];
            if (section.hasOnlyAir() || section.getBlockState(i & 15, top & 15, i >> 4).isAir()) return false;
        }

        int minimum = scratch.firstAir[lowestColumn];
        for (int s = highest; s >= minimum / WIDTH; s--) {
            LevelChunkSection section = sections[s];
            if (section.hasOnlyAir()) continue;
            if (section.getClass() != LevelChunkSection.class || !PacketSkyPackedAir.matches(section.getStates(),
                    s * WIDTH, scratch.firstAir, lowestColumn, scratch.prefixColumns)) return false;
        }
        return true;
    }
}
