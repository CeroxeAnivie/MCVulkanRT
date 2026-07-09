package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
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
            int[] fluidTypeIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] fluidAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] fluidFlowX = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] fluidFlowZ = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] materialFlags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            byte[] shadeBrightnesses = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
            BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
            Map<BlockState, BlockMaterialFacts> materialFacts = new IdentityHashMap<>();
            Map<Fluid, Integer> fluidTypeFamilyIds = new IdentityHashMap<>();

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
                        mapColors[index] = extractTintMapColorAndLight(state, level, blockPos);
                        lightEmissions[index] = facts.lightEmission();
                        shadeBrightnesses[index] = packShadeBrightness(state, level, blockPos);

                        int fluidAmount = 0;
                        if (hasFluid) {
                            FluidState fluid = section.getFluidState(x, y, z);
                            if (fluid != null && !fluid.isEmpty()) {
                                fluidAmount = fluid.getAmount();
                                fluidAmounts[index] = (byte) fluidAmount;
                                BlockState fluidBlockState = fluid.createLegacyBlock();
                                fluidBlockStateIds[index] = Block.getId(fluidBlockState);
                                fluidTypeIds[index] = fluidTypeFamilyIds.computeIfAbsent(fluid.getType(), ChunkSectionExtractor::fluidTypeFamilyId);
                                fluidMapColors[index] = extractTintMapColorAndLight(fluidBlockState, level, blockPos);
                                Vec3 flow = fluid.getFlow(level, blockPos);
                                fluidFlowX[index] = quantizeFluidFlow(flow == null ? 0.0D : flow.x);
                                fluidFlowZ[index] = quantizeFluidFlow(flow == null ? 0.0D : flow.z);
                            }
                        }
                        materialFlags[index] = packMaterialFlags(state, level, blockPos, facts);
                    }
                }
            }

            return new SectionVoxelSnapshot(
                    key,
                    blockStateIds,
                    fluidBlockStateIds,
                    fluidTypeIds,
                    fluidAmounts,
                    fluidFlowX,
                    fluidFlowZ,
                    mapColors,
                    fluidMapColors,
                    lightEmissions,
                    materialFlags,
                    shadeBrightnesses,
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
        int[] fluidTypeIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluidAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluidFlowX = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluidFlowZ = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        if (hasFluid) {
            FluidState fluid = state.getFluidState();
            if (fluid != null && !fluid.isEmpty()) {
                java.util.Arrays.fill(fluidBlockStateIds, Block.getId(fluid.createLegacyBlock()));
                java.util.Arrays.fill(fluidTypeIds, fluidTypeFamilyId(fluid.getType()));
                java.util.Arrays.fill(fluidAmounts, (byte) fluid.getAmount());
                fillSingletonFluidFlow(level, key, fluid, fluidFlowX, fluidFlowZ);
            }
        }
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        fillSingletonTintMapColorAndLight(state, level, key, mapColors);
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        if (hasFluid) {
            fillSingletonFluidTintMapColorAndLight(state, level, key, fluidMapColors);
        }
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(lightEmissions, (byte) clampUnsignedByte(state.getLightEmission()));
        byte[] materialFlags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        fillSingletonVanillaLightingFacts(state, level, key, materialFlags, shadeBrightnesses);

        return new SectionVoxelSnapshot(
                key,
                blockStateIds,
                fluidBlockStateIds,
                fluidTypeIds,
                fluidAmounts,
                fluidFlowX,
                fluidFlowZ,
                mapColors,
                fluidMapColors,
                lightEmissions,
                materialFlags,
                shadeBrightnesses,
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

    private static int extractTintOrMapColor(BlockState state, Level level, BlockPos pos) {
        int tint = extractBlockTintColor(state, level, pos);
        if (tint != SectionVoxelSnapshot.NO_MAP_COLOR) {
            return tint;
        }
        return extractMapColor(state, level, pos);
    }

    private static int extractTintMapColorAndLight(BlockState state, Level level, BlockPos pos) {
        return SectionVoxelSnapshot.packMapColorAndLight(
                extractTintOrMapColor(state, level, pos),
                extractLight(level, LightLayer.SKY, pos),
                extractLight(level, LightLayer.BLOCK, pos)
        );
    }

    private static void fillSingletonTintMapColorAndLight(
            BlockState state,
            Level level,
            SectionKey key,
            int[] target
    ) {
        if (target.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("singleton map color target length must match section size");
        }
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                    target[SectionVoxelSnapshot.localBlockIndex(x, y, z)] =
                            extractTintMapColorAndLight(state, level, blockPos);
                }
            }
        }
    }

    private static void fillSingletonFluidTintMapColorAndLight(
            BlockState state,
            Level level,
            SectionKey key,
            int[] target
    ) {
        if (target.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("singleton fluid map color target length must match section size");
        }
        FluidState fluid = state.getFluidState();
        if (fluid == null || fluid.isEmpty()) {
            return;
        }
        BlockState fluidBlockState = fluid.createLegacyBlock();
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                    target[SectionVoxelSnapshot.localBlockIndex(x, y, z)] =
                            extractTintMapColorAndLight(fluidBlockState, level, blockPos);
                }
            }
        }
    }

    private static int extractLight(Level level, LightLayer layer, BlockPos pos) {
        try {
            return Math.max(0, Math.min(15, level.getBrightness(layer, pos)));
        } catch (RuntimeException | LinkageError ex) {
            return 0;
        }
    }

    private static void fillSingletonFluidFlow(
            Level level,
            SectionKey key,
            FluidState fluid,
            byte[] targetX,
            byte[] targetZ
    ) {
        if (targetX.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION
                || targetZ.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("singleton fluid flow targets must match section size");
        }
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                    Vec3 flow = fluid.getFlow(level, blockPos);
                    int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
                    targetX[index] = quantizeFluidFlow(flow == null ? 0.0D : flow.x);
                    targetZ[index] = quantizeFluidFlow(flow == null ? 0.0D : flow.z);
                }
            }
        }
    }

    private static byte quantizeFluidFlow(double component) {
        if (!Double.isFinite(component)) {
            return 0;
        }
        int signed = (int) Math.round(Math.max(-1.0D, Math.min(1.0D, component)) * Byte.MAX_VALUE);
        return (byte) Math.max(Byte.MIN_VALUE, Math.min(Byte.MAX_VALUE, signed));
    }

    private static int fluidTypeFamilyId(Fluid fluid) {
        if (fluid == null) {
            return 0;
        }
        int canonical = BuiltInRegistries.FLUID.getId(fluid);
        for (Fluid candidate : BuiltInRegistries.FLUID) {
            if (candidate != null && (fluid.isSame(candidate) || candidate.isSame(fluid))) {
                int candidateId = BuiltInRegistries.FLUID.getId(candidate);
                if (candidateId >= 0) {
                    canonical = canonical < 0 ? candidateId : Math.min(canonical, candidateId);
                }
            }
        }
        return Math.max(0, canonical);
    }

    private static void fillSingletonVanillaLightingFacts(
            BlockState state,
            Level level,
            SectionKey key,
            byte[] materialFlags,
            byte[] shadeBrightnesses
    ) {
        if (materialFlags.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION
                || shadeBrightnesses.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("singleton vanilla lighting targets must match section size");
        }
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        BlockMaterialFacts facts = BlockMaterialFacts.from(state);
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                    int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
                    materialFlags[index] = packMaterialFlags(state, level, blockPos, facts);
                    shadeBrightnesses[index] = packShadeBrightness(state, level, blockPos);
                }
            }
        }
    }

    private static int extractBlockTintColor(BlockState state, Level level, BlockPos pos) {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null) {
                return SectionVoxelSnapshot.NO_MAP_COLOR;
            }
            BlockColors blockColors = minecraft.getBlockColors();
            if (blockColors == null) {
                return SectionVoxelSnapshot.NO_MAP_COLOR;
            }
            /*
             * Minecraft 26.2 stores per-block tint providers as BlockTintSource
             * lists. The current RT material table still has one tint color per
             * block-state sample, not a per-quad tint index, so tint index 0 is the
             * least-wrong bridge until the material table is widened. Crucially this
             * uses the same BlockTintSource path as vanilla instead of multiplying
             * foliage/cutout quads by unrelated MapColor values.
             */
            BlockTintSource tintSource = blockColors.getTintSource(state, 0);
            if (tintSource == null) {
                return SectionVoxelSnapshot.NO_MAP_COLOR;
            }
            int color = level instanceof BlockAndTintGetter tintGetter
                    ? tintSource.colorInWorld(state, tintGetter, pos)
                    : tintSource.color(state);
            return color & 0x00FF_FFFF;
        } catch (RuntimeException | LinkageError ex) {
            return SectionVoxelSnapshot.NO_MAP_COLOR;
        }
    }

    private static byte packMaterialFlags(
            BlockState state,
            Level level,
            BlockPos pos,
            BlockMaterialFacts facts
    ) {
        int flags = SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
        if (facts.renderShapeVisible()) {
            flags |= SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
        }
        if (facts.air()) {
            flags |= SectionVoxelSnapshot.FLAG_AIR;
        }
        if (facts.liquid()) {
            flags |= SectionVoxelSnapshot.FLAG_LIQUID;
        }
        if (facts.occludesNeighbors()) {
            flags |= SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS;
        }
        if (isVanillaAoTranslucent(state, level, pos)) {
            flags |= SectionVoxelSnapshot.FLAG_VANILLA_AO_TRANSLUCENT;
        }
        if (facts.fluidHeightSolid()) {
            flags |= SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID;
        }
        return (byte) flags;
    }

    private static byte packShadeBrightness(BlockState state, Level level, BlockPos pos) {
        try {
            return (byte) Math.round(clamp01(state.getShadeBrightness(level, pos)) * 255.0F);
        } catch (RuntimeException | LinkageError ex) {
            return (byte) 255;
        }
    }

    private static boolean isVanillaAoTranslucent(BlockState state, Level level, BlockPos pos) {
        try {
            return !state.isViewBlocking(level, pos) || state.getLightDampening() == 0;
        } catch (RuntimeException | LinkageError ex) {
            return !state.canOcclude() || state.isAir() || state.liquid();
        }
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0.0F;
        }
        return Math.max(0.0F, Math.min(1.0F, value));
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
            boolean occludesNeighbors,
            boolean fluidHeightSolid
    ) {
        private static BlockMaterialFacts from(BlockState state) {
            return new BlockMaterialFacts(
                    Block.getId(state),
                    (byte) clampUnsignedByte(state.getLightEmission()),
                    state.getRenderShape() != RenderShape.INVISIBLE,
                    state.isAir(),
                    state.liquid(),
                    state.canOcclude(),
                    isFluidHeightSolid(state)
            );
        }

        private byte materialFlags() {
            int flags = SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;
            flags |= SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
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
            if (fluidHeightSolid) {
                flags |= SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID;
            }
            return (byte) flags;
        }
    }

    private static boolean isFluidHeightSolid(BlockState state) {
        try {
            /*
             * FluidRenderer.getHeight uses BlockState.isSolid() for non-fluid
             * samples. Capture that exact vanilla fact at extraction time so RT
             * fluid corners do not approximate it from render occlusion or
             * collision-shape metadata later in the pipeline.
             */
            return state.isSolid();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }
}
