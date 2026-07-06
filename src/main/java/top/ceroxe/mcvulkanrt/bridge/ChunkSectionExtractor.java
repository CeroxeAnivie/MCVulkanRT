package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 把 Minecraft chunk section 翻译成 renderer-owned voxel snapshot。
 *
 * <p>这里刻意只使用 26.2 public API：`LevelChunk.getSections()`、
 * `LevelChunkSection.getBlockState(...)` 和 `Block.getId(...)`。第一版先保证正确的
 * 所有权边界和可验证数据流，后续再优化成 palette/RLE 或直接 meshlet extraction。</p>
 */
public final class ChunkSectionExtractor {
    public ChunkSnapshot extract(LevelChunk chunk) {
        Objects.requireNonNull(chunk, "chunk");

        ChunkPos pos = chunk.getPos();
        LevelChunkSection[] sections = chunk.getSections();
        List<SectionVoxelSnapshot> snapshots = new ArrayList<>(sections.length);
        for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
            LevelChunkSection section = sections[sectionIndex];
            if (isSkippableAirSection(section)) {
                continue;
            }
            int sectionY = chunk.getSectionYFromSectionIndex(sectionIndex);
            SectionKey key = new SectionKey(pos.x(), sectionY, pos.z());
            snapshots.add(extractSection(key, section));
        }

        return new ChunkSnapshot(new ChunkKey(pos.x(), pos.z()), chunk.getMinSectionY(), snapshots);
    }

    private static boolean isSkippableAirSection(LevelChunkSection section) {
        if (section == null) {
            return false;
        }
        /*
         * A pure-air section has no RT-visible geometry. Omitting it at extraction
         * time avoids 4096 block-state reads and prevents the renderer queues from
         * spending frames building empty payloads during initial chunk streaming.
         * SceneDatabase treats omitted sections as stale removals for an existing
         * chunk snapshot, so a section that becomes air still removes old BLAS data.
         */
        return section.hasOnlyAir() && !section.hasFluid();
    }

    private static SectionVoxelSnapshot extractSection(SectionKey key, LevelChunkSection section) {
        if (section == null) {
            throw new IllegalStateException("LevelChunk contains null section at " + key);
        }

        section.acquire();
        try {
            boolean hasOnlyAir = section.hasOnlyAir();
            boolean hasFluid = section.hasFluid();
            int[] blockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] fluidAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];

            for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
                for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                    for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                        int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
                        BlockState state = section.getBlockState(x, y, z);
                        if (state == null) {
                            throw new IllegalStateException("LevelChunkSection returned null BlockState at " + key
                                    + " local=(" + x + ", " + y + ", " + z + ")");
                        }
                        blockStateIds[index] = Block.getId(state);

                        if (hasFluid) {
                            FluidState fluid = section.getFluidState(x, y, z);
                            fluidAmounts[index] = fluid == null || fluid.isEmpty() ? 0 : (byte) fluid.getAmount();
                        }
                    }
                }
            }

            return new SectionVoxelSnapshot(key, blockStateIds, fluidAmounts, hasOnlyAir, hasFluid);
        } finally {
            section.release();
        }
    }
}
