package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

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
            snapshots.add(extractSection(chunk.getLevel(), key, section));
        }

        return new ChunkSnapshot(new ChunkKey(pos.x(), pos.z()), chunk.getMinSectionY(), snapshots);
    }

    public Optional<SectionVoxelSnapshot> extractSection(LevelChunk chunk, int sectionY) {
        Objects.requireNonNull(chunk, "chunk");

        int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
        LevelChunkSection[] sections = chunk.getSections();
        if (sectionIndex < 0 || sectionIndex >= sections.length) {
            return Optional.empty();
        }

        LevelChunkSection section = sections[sectionIndex];
        if (isSkippableAirSection(section)) {
            return Optional.empty();
        }

        ChunkPos pos = chunk.getPos();
        return Optional.of(extractSection(chunk.getLevel(), new SectionKey(pos.x(), sectionY, pos.z()), section));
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

    private static SectionVoxelSnapshot extractSection(Level level, SectionKey key, LevelChunkSection section) {
        Objects.requireNonNull(level, "level");
        if (section == null) {
            throw new IllegalStateException("LevelChunk contains null section at " + key);
        }

        section.acquire();
        try {
            boolean hasOnlyAir = section.hasOnlyAir();
            boolean hasFluid = section.hasFluid();
            SectionVoxelSnapshot singletonSnapshot = tryExtractSingletonPaletteSection(level, key, section, hasOnlyAir, hasFluid);
            if (singletonSnapshot != null) {
                return singletonSnapshot;
            }

            int[] blockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            int[] fluidBlockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] fluidAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] materialFlags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
            Map<BlockState, BlockMaterialFacts> materialFacts = new IdentityHashMap<>();

            for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
                for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                    for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                        int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
                        BlockState state = section.getBlockState(x, y, z);
                        if (state == null) {
                            throw new IllegalStateException("LevelChunkSection returned null BlockState at " + key
                                    + " local=(" + x + ", " + y + ", " + z + ")");
                        }
                        BlockMaterialFacts facts = materialFacts.computeIfAbsent(state, BlockMaterialFacts::from);
                        blockStateIds[index] = facts.blockStateId();
                        blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                        mapColors[index] = extractMapColor(state, level, blockPos);
                        lightEmissions[index] = facts.lightEmission();

                        int fluidAmount = 0;
                        if (hasFluid) {
                            FluidState fluid = section.getFluidState(x, y, z);
                            if (fluid != null && !fluid.isEmpty()) {
                                fluidAmount = fluid.getAmount();
                                fluidAmounts[index] = (byte) fluidAmount;
                                fluidBlockStateIds[index] = Block.getId(fluid.createLegacyBlock());
                            }
                        }
                        materialFlags[index] = facts.materialFlags();
                    }
                }
            }

            return new SectionVoxelSnapshot(
                    key,
                    blockStateIds,
                    fluidBlockStateIds,
                    fluidAmounts,
                    mapColors,
                    lightEmissions,
                    materialFlags,
                    hasOnlyAir,
                    hasFluid
            );
        } finally {
            section.release();
        }
    }

    private static SectionVoxelSnapshot tryExtractSingletonPaletteSection(
            Level level,
            SectionKey key,
            LevelChunkSection section,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        PaletteCount palette = countPaletteStates(section.getStates());
        if (palette.uniqueStates() != 1 || palette.totalBlocks() != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            return null;
        }

        BlockState state = palette.onlyState();
        if (state == null) {
            throw new IllegalStateException("LevelChunkSection palette returned null BlockState at " + key);
        }

        int[] blockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(blockStateIds, Block.getId(state));
        int[] fluidBlockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluidAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        if (hasFluid) {
            FluidState fluid = state.getFluidState();
            if (fluid != null && !fluid.isEmpty()) {
                java.util.Arrays.fill(fluidBlockStateIds, Block.getId(fluid.createLegacyBlock()));
                java.util.Arrays.fill(fluidAmounts, (byte) fluid.getAmount());
            }
        }
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        BlockPos representativePos = new BlockPos(key.x() << 4, key.y() << 4, key.z() << 4);
        java.util.Arrays.fill(mapColors, extractMapColor(state, level, representativePos));
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(lightEmissions, (byte) clampUnsignedByte(state.getLightEmission()));
        byte[] materialFlags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(materialFlags, packMaterialFlags(state));

        return new SectionVoxelSnapshot(
                key,
                blockStateIds,
                fluidBlockStateIds,
                fluidAmounts,
                mapColors,
                lightEmissions,
                materialFlags,
                hasOnlyAir,
                hasFluid
        );
    }

    private static int extractMapColor(BlockState state, Level level, BlockPos pos) {
        MapColor mapColor = state.getMapColor(level, pos);
        if (mapColor == null || mapColor == MapColor.NONE) {
            return SectionVoxelSnapshot.NO_MAP_COLOR;
        }
        return mapColor.col & 0x00FF_FFFF;
    }

    private static byte packMaterialFlags(BlockState state) {
        int flags = SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;
        if (state.getRenderShape() != RenderShape.INVISIBLE) {
            flags |= SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
        }
        if (state.isAir()) {
            flags |= SectionVoxelSnapshot.FLAG_AIR;
        }
        if (state.liquid()) {
            flags |= SectionVoxelSnapshot.FLAG_LIQUID;
        }
        if (state.canOcclude()) {
            flags |= SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS;
        }
        return (byte) flags;
    }

    private static int clampUnsignedByte(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static PaletteCount countPaletteStates(PalettedContainer<BlockState> states) {
        PaletteCount count = new PaletteCount();
        states.count(count::accept);
        return count;
    }

    private static final class PaletteCount {
        private int uniqueStates;
        private int totalBlocks;
        private BlockState onlyState;

        private void accept(BlockState state, int count) {
            if (count <= 0) {
                return;
            }
            uniqueStates++;
            totalBlocks += count;
            if (uniqueStates == 1) {
                onlyState = state;
            }
        }

        private int uniqueStates() {
            return uniqueStates;
        }

        private int totalBlocks() {
            return totalBlocks;
        }

        private BlockState onlyState() {
            return onlyState;
        }
    }

    private record BlockMaterialFacts(
            int blockStateId,
            byte lightEmission,
            boolean renderShapeVisible,
            boolean air,
            boolean liquid,
            boolean occludesNeighbors
    ) {
        private static BlockMaterialFacts from(BlockState state) {
            return new BlockMaterialFacts(
                    Block.getId(state),
                    (byte) clampUnsignedByte(state.getLightEmission()),
                    state.getRenderShape() != RenderShape.INVISIBLE,
                    state.isAir(),
                    state.liquid(),
                    state.canOcclude()
            );
        }

        private byte materialFlags() {
            int flags = SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;
            if (renderShapeVisible) {
                flags |= SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
            }
            if (air) {
                flags |= SectionVoxelSnapshot.FLAG_AIR;
            }
            if (liquid) {
                flags |= SectionVoxelSnapshot.FLAG_LIQUID;
            }
            if (occludesNeighbors) {
                flags |= SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS;
            }
            return (byte) flags;
        }
    }
}
