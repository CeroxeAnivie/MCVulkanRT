package top.ceroxe.mcvulkanrt.integration.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.Arrays;

/**
 * Client-thread-only cache for the nine Chunk owners touched by a 20x20x20 Section halo.
 *
 * <p>The snapshot still copies every semantic primitive before returning. This cache only removes
 * thousands of repeated chunk-map lookups from that synchronous copy. References are cleared in
 * {@link #close()} on every exit path so no live Minecraft owner crosses the capture boundary.</p>
 */
final class MinecraftSectionHalo implements AutoCloseable {
    private final LevelChunk[] chunks = new LevelChunk[9];
    private ClientLevel level;
    private BlockState air;
    private BlockState voidAir;
    private int sectionY;
    private boolean active;

    void open(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        if (active) throw new IllegalStateException("Minecraft Section halo is already active");
        this.level = java.util.Objects.requireNonNull(level, "level");
        active = true;
        try {
            // Resolve sentinels only after Minecraft has supplied a live level. Static resolution
            // makes pure coordinate/oracle tests initialize the registry before bootstrap, while
            // resolving inside blockState() would repeat the lookup throughout the 20^3 hot loop.
            air = Blocks.AIR.defaultBlockState();
            voidAir = Blocks.VOID_AIR.defaultBlockState();
            this.sectionY = sectionY;
            int index = 0;
            for (int deltaZ = -1; deltaZ <= 1; deltaZ++) {
                for (int deltaX = -1; deltaX <= 1; deltaX++) {
                    chunks[index++] = level.getChunkSource().getChunk(
                            sectionX + deltaX, sectionZ + deltaZ, ChunkStatus.FULL, false
                    );
                }
            }
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    BlockState blockState(
            int localX,
            int localY,
            int localZ,
            BlockPos.MutableBlockPos worldPosition
    ) {
        if (!active) throw new IllegalStateException("Minecraft Section halo is not active");
        // Debug worlds synthesize barrier/grid states in LevelChunk#getBlockState. Bypassing that
        // branch would silently change the oracle, so this rare mode intentionally uses vanilla.
        if (level.isDebug()) return level.getBlockState(worldPosition);
        // Level#getBlockState and EmptyLevelChunk both use VOID_AIR for coordinates that do not
        // resolve to loaded world content. Preserve that exact registry identity for the oracle.
        if (!level.isInValidBounds(worldPosition)) return voidAir;

        int chunkX = ownerOffset(localX);
        int chunkZ = ownerOffset(localZ);
        LevelChunk chunk = chunks[chunkZ * 3 + chunkX];
        if (chunk == null) return voidAir;
        int targetSectionY = sectionY + Math.floorDiv(localY, 16);
        int sectionIndex = chunk.getSectionIndexFromSectionY(targetSectionY);
        LevelChunkSection[] sections = chunk.getSections();
        if (sectionIndex < 0 || sectionIndex >= sections.length) return voidAir;
        LevelChunkSection section = sections[sectionIndex];
        if (section.hasOnlyAir()) return air;
        return section.getBlockState(localX & 15, localY & 15, localZ & 15);
    }

    static int ownerOffset(int localCoordinate) {
        int offset = Math.floorDiv(localCoordinate, 16) + 1;
        if (offset < 0 || offset > 2) {
            throw new IllegalArgumentException("coordinate is outside the fixed Section halo");
        }
        return offset;
    }

    @Override
    public void close() {
        Arrays.fill(chunks, null);
        level = null;
        air = null;
        voidAir = null;
        sectionY = 0;
        active = false;
    }
}
