package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionBoundarySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 把 Minecraft chunk section 翻译成 renderer-owned voxel snapshot。
 *
 * <p>这里刻意只使用 26.2 public API：`LevelChunk.getSections()`、
 * `LevelChunkSection.getBlockState(...)` 和 `Block.getId(...)`。第一版先保证正确的
 * 所有权边界和可验证数据流，后续再优化成 palette/RLE 或直接 meshlet extraction。</p>
 */
public final class ChunkSectionExtractor {
    private static final Direction[] HORIZONTAL_DIRECTIONS = {
            Direction.NORTH,
            Direction.EAST,
            Direction.SOUTH,
            Direction.WEST
    };
    private static final ClassValue<Boolean> VANILLA_FLOW_IMPLEMENTATION = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> fluidType) {
            if (!FlowingFluid.class.isAssignableFrom(fluidType)) {
                return false;
            }
            try {
                if (fluidType.getMethod("getFlow", BlockGetter.class, BlockPos.class, FluidState.class)
                        .getDeclaringClass() != FlowingFluid.class) {
                    return false;
                }
                for (Class<?> type = fluidType; type != null && type != FlowingFluid.class; type = type.getSuperclass()) {
                    try {
                        type.getDeclaredMethod("isSolidFace", BlockGetter.class, BlockPos.class, Direction.class);
                        return false;
                    } catch (NoSuchMethodException ignored) {
                        // The inherited CFR algorithm remains the dispatch target.
                    }
                }
                return true;
            } catch (NoSuchMethodException | SecurityException ignored) {
                return false;
            }
        }
    };
    private static final boolean FIRST_FRONT_CAUSALITY_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final int DETAILED_SAMPLES_PER_EXTRACTION_MODE = 12;
    private static final AtomicInteger FULL_SECTION_DETAILED_SAMPLES = new AtomicInteger();
    private static final AtomicInteger COMPILED_REGION_DETAILED_SAMPLES = new AtomicInteger();
    /*
     * Dense extraction owns these arrays only until SectionVoxelSnapshot freezes them into its
     * independent palette-backed payload. Reusing producer scratch is therefore safe across
     * async meshing: no snapshot ever retains an array from this arena.
     */
    private static final ThreadLocal<DenseExtractionScratch> DENSE_EXTRACTION_SCRATCH =
            ThreadLocal.withInitial(DenseExtractionScratch::new);
    private static final ThreadLocal<BoundaryScratchPool> BOUNDARY_CAPTURE_SCRATCH =
            ThreadLocal.withInitial(BoundaryScratchPool::new);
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
            snapshots.add(extractSection(clientRenderGetter(chunk), key, section));
        }

        return new ChunkSnapshot(new ChunkKey(pos.x(), pos.z()), chunk.getMinSectionY(), snapshots);
    }

    /**
     * Captures the exact immutable 3x3x3 region generation consumed by
     * Minecraft's section compiler. The region is backed by SectionCopy
     * objects, so the worker never races a mutable LevelChunkSection while
     * producing the renderer-owned payload.
     */
    public SectionVoxelSnapshot extractCompiledSection(BlockAndTintGetter region, SectionPos sectionPos) {
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(sectionPos, "sectionPos");
        SectionKey key = new SectionKey(sectionPos.x(), sectionPos.y(), sectionPos.z());
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        SectionBoundarySnapshot capturedBoundary = extractCompiledBoundary(region, key);
        return extractDenseSection(
                region,
                key,
                (x, y, z) -> region.getBlockState(blockPos.set(
                        (key.x() << 4) + x,
                        (key.y() << 4) + y,
                        (key.z() << 4) + z
                )),
                "compiledRegion",
                capturedBoundary
        );
    }

    /**
     * Captures only the source coordinates the RT mesher can read outside the
     * center section. The one-voxel shell owns topology/fluid facts; the
     * two-voxel shell owns AO/light facts. This is intentionally derived from
     * the same immutable BlockAndTintGetter source as the center payload, so no
     * later neighbor publication can change the input generation behind a CPU
     * build.
     */
    private static SectionBoundarySnapshot extractCompiledBoundary(
            BlockAndTintGetter region,
            SectionKey key
    ) {
        int geometrySamples = SectionBoundarySnapshot.geometrySampleCount();
        int lightSamples = SectionBoundarySnapshot.lightSampleCount();
        BoundaryScratchPool scratchPool = BOUNDARY_CAPTURE_SCRATCH.get();
        BoundaryCaptureScratch scratch = scratchPool.acquire();
        try {
            SectionBoundarySnapshot.Builder boundary = scratch.boundary;
            Map<BlockState, BlockMaterialFacts> materialFacts = scratch.materialFacts;
            Map<Fluid, Integer> fluidTypeFamilyIds = scratch.fluidTypeFamilyIds;
            BlockPos.MutableBlockPos blockPos = scratch.blockPos;

            for (int y = -2; y <= SectionVoxelSnapshot.SECTION_SIZE + 1; y++) {
                for (int z = -2; z <= SectionVoxelSnapshot.SECTION_SIZE + 1; z++) {
                    for (int x = -2; x <= SectionVoxelSnapshot.SECTION_SIZE + 1; x++) {
                        if (!SectionBoundarySnapshot.containsLightCoordinate(x, y, z)) {
                            continue;
                        }
                        blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                        BlockState state = region.getBlockState(blockPos);
                        if (state == null) {
                            throw new IllegalStateException("compiled region returned null boundary BlockState at "
                                    + key + " local=(" + x + ", " + y + ", " + z + ")");
                        }
                        BlockMaterialFacts facts = materialFacts.computeIfAbsent(
                                state,
                                ignored -> boundaryMaterialFacts(state)
                        );
                        byte materialFlags = packMaterialFlags(state, region, blockPos, facts);
                        int lightIndex = SectionBoundarySnapshot.lightSampleIndex(x, y, z);
                        boundary.setLightMaterialFlags(lightIndex, materialFlags);

                        if (!SectionBoundarySnapshot.containsGeometryCoordinate(x, y, z)) {
                            /*
                             * VanillaQuadLighting probes the second normal layer
                             * only to decide AO translucency. Supplying neutral
                             * light/shade here is exact for that consumer and avoids
                             * three world/light queries for 2,168 unused samples.
                             */
                            boundary.setShadeBrightness(lightIndex, (byte) 255);
                            continue;
                        }
                        boundary.setPackedMapColor(lightIndex, SectionVoxelSnapshot.packMapColorAndLight(
                                SectionVoxelSnapshot.NO_MAP_COLOR,
                                extractLight(region, LightLayer.SKY, blockPos),
                                extractLight(region, LightLayer.BLOCK, blockPos)
                        ));
                        boundary.setLightEmission(lightIndex, facts.lightEmission());
                        boundary.setShadeBrightness(lightIndex, packShadeBrightness(state, region, blockPos));
                        int geometryIndex = SectionBoundarySnapshot.geometrySampleIndex(x, y, z);
                        boundary.setBlockStateId(geometryIndex, facts.blockStateId());
                        boundary.setGeometryMaterialFlags(geometryIndex, materialFlags);
                        FluidState fluid = state.getFluidState();
                        if (fluid == null || fluid.isEmpty()) {
                            continue;
                        }
                        boundary.setFluidBlockStateId(geometryIndex, Block.getId(fluid.createLegacyBlock()));
                        boundary.setFluidTypeId(geometryIndex, fluidTypeFamilyIds.computeIfAbsent(
                                fluid.getType(), ChunkSectionExtractor::fluidTypeFamilyId
                        ));
                        boundary.setFluidAmount(geometryIndex, (byte) clampUnsignedByte(fluid.getAmount()));
                    }
                }
            }
            return boundary.build();
        } finally {
            scratchPool.release(scratch);
        }
    }

    private static BlockMaterialFacts boundaryMaterialFacts(BlockState state) {
        return new BlockMaterialFacts(
                Block.getId(state),
                SectionVoxelSnapshot.NO_MAP_COLOR,
                (byte) clampUnsignedByte(state.getLightEmission()),
                state.getRenderShape() != RenderShape.INVISIBLE,
                state.isAir(),
                legacyLiquidBlock(state),
                state.canOcclude(),
                isFluidHeightSolid(state),
                new BlockTintSource[0]
        );
    }

    /**
     * Reads one mutable chunk section without conflating an intentional air
     * result with a transiently unreadable section slot. The latter is not
     * Minecraft lifecycle evidence and must never retire a persistent RT slot.
     */
    public SectionExtraction extractSectionResult(LevelChunk chunk, int sectionY) {
        Objects.requireNonNull(chunk, "chunk");

        int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
        LevelChunkSection[] sections = chunk.getSections();
        if (sectionIndex < 0 || sectionIndex >= sections.length) {
            return SectionExtraction.outOfRange(sectionY, sectionIndex, sections.length);
        }

        LevelChunkSection section = sections[sectionIndex];
        if (section == null) {
            return SectionExtraction.nullSection(sectionY, sectionIndex, sections.length);
        }
        if (isSkippableAirSection(section)) {
            return SectionExtraction.air(sectionY, sectionIndex, sections.length);
        }

        ChunkPos pos = chunk.getPos();
        return SectionExtraction.snapshot(
                extractSection(clientRenderGetter(chunk), new SectionKey(pos.x(), sectionY, pos.z()), section),
                sectionIndex,
                sections.length
        );
    }

    /** Extracts only the requested section generation; the returned chunk snapshot is intentionally partial. */
    public ChunkSnapshot extractSections(LevelChunk chunk, Set<SectionKey> requestedSectionKeys) {
        Objects.requireNonNull(chunk, "chunk");
        Objects.requireNonNull(requestedSectionKeys, "requestedSectionKeys");
        ChunkPos pos = chunk.getPos();
        ChunkKey chunkKey = new ChunkKey(pos.x(), pos.z());
        List<SectionVoxelSnapshot> snapshots = new ArrayList<>(requestedSectionKeys.size());
        for (SectionKey key : requestedSectionKeys) {
            if (!key.chunkKey().equals(chunkKey)) {
                throw new IllegalArgumentException("requested section does not belong to chunk " + chunkKey + ": " + key);
            }
            SectionExtraction extraction = extractSectionResult(chunk, key.y());
            if (extraction.snapshot() != null) {
                snapshots.add(extraction.snapshot());
            }
        }
        return new ChunkSnapshot(chunkKey, chunk.getMinSectionY(), snapshots);
    }

    public enum SectionExtractionKind {
        SNAPSHOT,
        AIR,
        OUT_OF_RANGE,
        NULL_SECTION
    }

    /**
     * Immutable extraction proof consumed by the bridge's removal decision.
     * It retains slot-index facts so smoke can distinguish stale source access
     * from authoritative empty terrain.
     */
    public record SectionExtraction(
            SectionExtractionKind kind,
            SectionVoxelSnapshot snapshot,
            int sectionY,
            int sectionIndex,
            int sectionArrayLength
    ) {
        public SectionExtraction {
            Objects.requireNonNull(kind, "kind");
            if ((kind == SectionExtractionKind.SNAPSHOT) != (snapshot != null)) {
                throw new IllegalArgumentException("snapshot presence must match extraction kind");
            }
        }

        static SectionExtraction snapshot(SectionVoxelSnapshot snapshot, int sectionIndex, int sectionArrayLength) {
            return new SectionExtraction(SectionExtractionKind.SNAPSHOT, snapshot, snapshot.key().y(), sectionIndex, sectionArrayLength);
        }

        static SectionExtraction air(int sectionY, int sectionIndex, int sectionArrayLength) {
            return new SectionExtraction(SectionExtractionKind.AIR, null, sectionY, sectionIndex, sectionArrayLength);
        }

        static SectionExtraction outOfRange(int sectionY, int sectionIndex, int sectionArrayLength) {
            return new SectionExtraction(SectionExtractionKind.OUT_OF_RANGE, null, sectionY, sectionIndex, sectionArrayLength);
        }

        static SectionExtraction nullSection(int sectionY, int sectionIndex, int sectionArrayLength) {
            return new SectionExtraction(SectionExtractionKind.NULL_SECTION, null, sectionY, sectionIndex, sectionArrayLength);
        }

        public boolean authoritativeRemoval() {
            return kind == SectionExtractionKind.AIR;
        }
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

    private static BlockAndTintGetter clientRenderGetter(LevelChunk chunk) {
        Object level = Objects.requireNonNull(chunk, "chunk").getLevel();
        if (level instanceof BlockAndTintGetter getter) {
            return getter;
        }
        throw new IllegalStateException(
                "client chunk level does not implement BlockAndTintGetter: " + level.getClass().getName()
        );
    }

    private static SectionVoxelSnapshot extractSection(BlockAndTintGetter level, SectionKey key, LevelChunkSection section) {
        Objects.requireNonNull(level, "level");
        if (section == null) {
            throw new IllegalStateException("LevelChunk contains null section at " + key);
        }

        long extractionStartNanos = FIRST_FRONT_CAUSALITY_ENABLED ? System.nanoTime() : 0L;
        long stateAndMaterialNanos = 0L;
        long tintAndLightNanos = 0L;
        long fluidNanos = 0L;
        long vanillaSurfaceFactsNanos = 0L;
        section.acquire();
        try {
            boolean hasOnlyAir = section.hasOnlyAir();
            boolean hasFluid = section.hasFluid();
            SectionVoxelSnapshot singletonSnapshot = tryExtractSingletonPaletteSection(level, key, section, hasOnlyAir, hasFluid);
            if (singletonSnapshot != null) {
                recordExtractionCausality(
                        key,
                        extractionStartNanos,
                        0L,
                        0L,
                        0L,
                        0L,
                        "singletonPalette",
                        1,
                        null,
                        null,
                        0L,
                        0L,
                        0L,
                        0L
                );
                return singletonSnapshot;
            }

            return extractDenseSection(level, key, section::getBlockState, "fullSection");
        } finally {
            section.release();
        }
    }

    private static SectionVoxelSnapshot extractDenseSection(
            BlockAndTintGetter level,
            SectionKey key,
            LocalBlockStateSource blockStates,
            String mode
    ) {
        return extractDenseSection(level, key, blockStates, mode, null);
    }

    private static SectionVoxelSnapshot extractDenseSection(
            BlockAndTintGetter level,
            SectionKey key,
            LocalBlockStateSource blockStates,
            String mode,
            SectionBoundarySnapshot capturedBoundary
    ) {
            boolean detailedSample = claimDetailedSample(mode);
            long extractionStartNanos = detailedSample ? System.nanoTime() : 0L;
            long stateAndMaterialNanos = 0L;
            long tintAndLightNanos = 0L;
            long fluidNanos = 0L;
            long vanillaSurfaceFactsNanos = 0L;
            long setupStageStartNanos = detailedSample ? System.nanoTime() : 0L;
            DenseExtractionScratch scratch = DENSE_EXTRACTION_SCRATCH.get();
            scratch.reset();
            int[] blockStateIds = scratch.blockStateIds;
            int[] fluidBlockStateIds = scratch.fluidBlockStateIds;
            int[] fluidTypeIds = scratch.fluidTypeIds;
            byte[] fluidAmounts = scratch.fluidAmounts;
            byte[] fluidFlowX = scratch.fluidFlowX;
            byte[] fluidFlowZ = scratch.fluidFlowZ;
            int[] mapColors = scratch.mapColors;
            TintLayerCapture blockTintLayer0Colors = new TintLayerCapture();
            TintLayerCapture blockTintLayer1Colors = new TintLayerCapture();
            TintLayerCapture blockTintLayer2Colors = new TintLayerCapture();
            TintLayerCapture blockTintLayer3Colors = new TintLayerCapture();
            int[] fluidMapColors = scratch.fluidMapColors;
            byte[] lightEmissions = scratch.lightEmissions;
            byte[] materialFlags = scratch.materialFlags;
            byte[] shadeBrightnesses = scratch.shadeBrightnesses;
            BlockPos.MutableBlockPos blockPos = scratch.blockPos;
            Map<BlockState, BlockMaterialFacts> materialFacts = scratch.materialFacts;
            Map<Fluid, Integer> fluidTypeFamilyIds = scratch.fluidTypeFamilyIds;
            ExtractionCallFacts callFacts = detailedSample ? new ExtractionCallFacts() : null;
            long allocationNanos = detailedSample ? System.nanoTime() - setupStageStartNanos : 0L;
            setupStageStartNanos = detailedSample ? System.nanoTime() : 0L;
            BlockState[] capturedBlockStates = captureBlockStates(
                    blockStates,
                    key,
                    scratch.capturedBlockStates
            );
            long stateCaptureNanos = detailedSample ? System.nanoTime() - setupStageStartNanos : 0L;
            setupStageStartNanos = detailedSample ? System.nanoTime() : 0L;
            boolean[] lightingDependencies = buildLightingDependencyMask(
                    capturedBlockStates,
                    scratch.lightingDependencies,
                    scratch.lightingSources
            );
            SectionLightSnapshot sectionLight = SectionLightSnapshot.capture(level, key);
            long dependencyAndLightCaptureNanos = detailedSample
                    ? System.nanoTime() - setupStageStartNanos
                    : 0L;

            boolean hasOnlyAir = true;
            boolean hasFluid = false;
            for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
                for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                    for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                        int index = uncheckedLocalBlockIndex(x, y, z);
                        long stageStartNanos = detailedSample ? System.nanoTime() : 0L;
                        BlockState state = capturedBlockStates[index];
                        if (state == null) {
                            throw new IllegalStateException("LevelChunkSection returned null BlockState at " + key
                                    + " local=(" + x + ", " + y + ", " + z + ")");
                        }
                        hasOnlyAir &= state.isAir();
                        blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                        BlockMaterialFacts facts = materialFacts.get(state);
                        if (facts == null) {
                            facts = BlockMaterialFacts.from(state, level, blockPos);
                            materialFacts.put(state, facts);
                        }
                        if (callFacts != null) {
                            callFacts.observeVoxel(facts);
                        }
                        blockStateIds[index] = facts.blockStateId();
                        if (detailedSample) {
                            stateAndMaterialNanos += System.nanoTime() - stageStartNanos;
                            stageStartNanos = System.nanoTime();
                        }
                        int tintLayer0Color = extractBlockTintLayerColor(
                                state, level, blockPos, facts.tintSource(0), 0
                        );
                        if (callFacts != null) {
                            callFacts.observeTintCall(facts.tintSource(0), 0);
                        }
                        blockTintLayer0Colors.set(index, tintLayer0Color);
                        int skyLight = 0;
                        int blockLight = 0;
                        if (lightingDependencies[index]) {
                            skyLight = sectionLight.sky(x, y, z, level, blockPos);
                            blockLight = sectionLight.block(x, y, z, level, blockPos);
                            if (callFacts != null) {
                                callFacts.observeBlockLightPair(sectionLight.hasSkyLayer(), sectionLight.hasBlockLayer());
                            }
                        }
                        mapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(
                                tintLayer0Color != SectionVoxelSnapshot.NO_MAP_COLOR
                                        ? tintLayer0Color
                                        : facts.mapColorRgb(),
                                skyLight,
                                blockLight
                        );
                        blockTintLayer1Colors.set(index, extractBlockTintLayerColor(
                                state, level, blockPos, facts.tintSource(1), 1
                        ));
                        blockTintLayer2Colors.set(index, extractBlockTintLayerColor(
                                state, level, blockPos, facts.tintSource(2), 2
                        ));
                        blockTintLayer3Colors.set(index, extractBlockTintLayerColor(
                                state, level, blockPos, facts.tintSource(3), 3
                        ));
                        if (callFacts != null) {
                            callFacts.observeTintCall(facts.tintSource(1), 1);
                            callFacts.observeTintCall(facts.tintSource(2), 2);
                            callFacts.observeTintCall(facts.tintSource(3), 3);
                        }
                        if (detailedSample) {
                            tintAndLightNanos += System.nanoTime() - stageStartNanos;
                            stageStartNanos = System.nanoTime();
                        }
                        lightEmissions[index] = facts.lightEmission();

                        FluidState fluid = state.getFluidState();
                        if (fluid != null && !fluid.isEmpty()) {
                            hasFluid = true;
                            if (callFacts != null) {
                                callFacts.observeFluidVoxel();
                            }
                                int fluidAmount = fluid.getAmount();
                                fluidAmounts[index] = (byte) fluidAmount;
                                BlockState fluidBlockState = fluid.createLegacyBlock();
                                fluidBlockStateIds[index] = Block.getId(fluidBlockState);
                                fluidTypeIds[index] = fluidTypeFamilyIds.computeIfAbsent(fluid.getType(), ChunkSectionExtractor::fluidTypeFamilyId);
                                fluidMapColors[index] = extractFluidTintMapColorAndLight(
                                        fluid,
                                        state,
                                        fluidBlockState,
                                        level,
                                        blockPos
                                );
                                if (callFacts != null) {
                                    callFacts.observeFluidLightPair();
                                }
                                int packedFlow = packedFluidFlow(
                                        fluid,
                                        level,
                                        blockPos,
                                        scratch.fluidNeighborPos,
                                        scratch.fluidVerticalNeighborPos
                                );
                                fluidFlowX[index] = (byte) packedFlow;
                                fluidFlowZ[index] = (byte) (packedFlow >>> Byte.SIZE);
                        }
                        if (detailedSample) {
                            fluidNanos += System.nanoTime() - stageStartNanos;
                            stageStartNanos = System.nanoTime();
                        }
                        shadeBrightnesses[index] = packShadeBrightness(state, level, blockPos);
                        materialFlags[index] = packMaterialFlags(state, level, blockPos, facts);
                        if (callFacts != null) {
                            callFacts.observeSurfaceWorldQueries();
                        }
                        if (detailedSample) {
                            vanillaSurfaceFactsNanos += System.nanoTime() - stageStartNanos;
                        }
                    }
                }
            }

            long snapshotFreezeStartNanos = detailedSample ? System.nanoTime() : 0L;
            SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                    key,
                    blockStateIds,
                    fluidBlockStateIds,
                    fluidTypeIds,
                    fluidAmounts,
                    fluidFlowX,
                    fluidFlowZ,
                    mapColors,
                    blockTintLayer0Colors.values(),
                    blockTintLayer1Colors.values(),
                    blockTintLayer2Colors.values(),
                    blockTintLayer3Colors.values(),
                    fluidMapColors,
                    lightEmissions,
                    materialFlags,
                    shadeBrightnesses,
                    hasOnlyAir,
                    hasFluid,
                    capturedBoundary
            );
            long snapshotFreezeNanos = detailedSample
                    ? System.nanoTime() - snapshotFreezeStartNanos
                    : 0L;
            if (detailedSample) {
                recordExtractionCausality(
                    key,
                    extractionStartNanos,
                    stateAndMaterialNanos,
                    tintAndLightNanos,
                    fluidNanos,
                    vanillaSurfaceFactsNanos,
                    mode,
                    materialFacts.size(),
                    callFacts,
                    sectionLight,
                    allocationNanos,
                    stateCaptureNanos,
                    dependencyAndLightCaptureNanos,
                        snapshotFreezeNanos
                );
            }
            return snapshot;
    }

    private static boolean claimDetailedSample(String mode) {
        if (!FIRST_FRONT_CAUSALITY_ENABLED) {
            return false;
        }
        AtomicInteger counter = "compiledRegion".equals(mode)
                ? COMPILED_REGION_DETAILED_SAMPLES
                : FULL_SECTION_DETAILED_SAMPLES;
        while (true) {
            int current = counter.get();
            if (current >= DETAILED_SAMPLES_PER_EXTRACTION_MODE) {
                return false;
            }
            if (counter.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    /**
     * Thread-confined dense producer storage. Snapshot construction freezes every logical field
     * before this arena can be reused, which keeps the asynchronous section-build contract
     * immutable without creating a second young-generation-sized copy for each capture.
     */
    private static final class DenseExtractionScratch {
        private final int[] blockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final int[] fluidBlockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final int[] fluidTypeIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final byte[] fluidAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final byte[] fluidFlowX = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final byte[] fluidFlowZ = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final byte[] materialFlags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final byte[] shadeBrightnesses = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final BlockState[] capturedBlockStates = new BlockState[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final boolean[] lightingDependencies = new boolean[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final boolean[] lightingSources = new boolean[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        private final BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        private final BlockPos.MutableBlockPos fluidNeighborPos = new BlockPos.MutableBlockPos();
        private final BlockPos.MutableBlockPos fluidVerticalNeighborPos = new BlockPos.MutableBlockPos();
        private final IdentityHashMap<BlockState, BlockMaterialFacts> materialFacts = new IdentityHashMap<>();
        private final IdentityHashMap<Fluid, Integer> fluidTypeFamilyIds = new IdentityHashMap<>();

        private void reset() {
            /* Fluid fields are sparse; every other array is overwritten for each voxel. */
            java.util.Arrays.fill(fluidBlockStateIds, 0);
            java.util.Arrays.fill(fluidTypeIds, 0);
            java.util.Arrays.fill(fluidAmounts, (byte) 0);
            java.util.Arrays.fill(fluidFlowX, (byte) 0);
            java.util.Arrays.fill(fluidFlowZ, (byte) 0);
            java.util.Arrays.fill(fluidMapColors, 0);
            materialFacts.clear();
            fluidTypeFamilyIds.clear();
        }
    }

    /** One reusable worker boundary arena plus isolated fallback arenas for reentrant capture. */
    private static final class BoundaryScratchPool {
        private final BoundaryCaptureScratch primary = new BoundaryCaptureScratch();
        private boolean primaryInUse;

        private BoundaryCaptureScratch acquire() {
            if (primaryInUse) {
                return new BoundaryCaptureScratch();
            }
            primaryInUse = true;
            primary.reset();
            return primary;
        }

        private void release(BoundaryCaptureScratch scratch) {
            scratch.reset();
            if (scratch == primary) {
                primaryInUse = false;
            }
        }
    }

    private static final class BoundaryCaptureScratch {
        private final SectionBoundarySnapshot.Builder boundary = SectionBoundarySnapshot.builder();
        private final IdentityHashMap<BlockState, BlockMaterialFacts> materialFacts = new IdentityHashMap<>();
        private final IdentityHashMap<Fluid, Integer> fluidTypeFamilyIds = new IdentityHashMap<>();
        private final BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();

        private void reset() {
            boundary.reset();
            materialFacts.clear();
            fluidTypeFamilyIds.clear();
        }
    }

    @FunctionalInterface
    private interface LocalBlockStateSource {
        BlockState get(int x, int y, int z);
    }

    /**
     * Builds the exact conservative ownership domain for section light samples.
     * Vanilla AO can reach two blocks along the face normal and one block along
     * either tangent. A Chebyshev radius of two therefore contains every sample
     * used by the current mesher. Two complete boundary layers are retained as
     * well, because a face owned by an adjacent section may sample back into
     * this snapshot even when this section has no renderable voxel nearby.
     */
    static boolean[] buildLightingDependencyMask(BlockState[] blockStates) {
        return buildLightingDependencyMask(
                blockStates,
                new boolean[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new boolean[SectionVoxelSnapshot.BLOCKS_PER_SECTION]
        );
    }

    private static boolean[] buildLightingDependencyMask(
            BlockState[] blockStates,
            boolean[] dependencies,
            boolean[] sources
    ) {
        Objects.requireNonNull(blockStates, "blockStates");
        if (blockStates.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("lighting dependency source must contain exactly "
                    + SectionVoxelSnapshot.BLOCKS_PER_SECTION + " block states");
        }
        if (dependencies.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION
                || sources.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("lighting dependency scratch must contain one entry per voxel");
        }

        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    int index = uncheckedLocalBlockIndex(x, y, z);
                    if (isLightingBoundaryCoordinate(x)
                            || isLightingBoundaryCoordinate(y)
                            || isLightingBoundaryCoordinate(z)) {
                        dependencies[index] = true;
                    }
                    BlockState state = blockStates[index];
                    if (state == null) {
                        throw new IllegalStateException("lighting dependency source returned null BlockState"
                                + " at local=(" + x + ", " + y + ", " + z + ")");
                    }
                    FluidState fluid = state.getFluidState();
                    sources[index] = state.getRenderShape() != RenderShape.INVISIBLE
                            || (fluid != null && !fluid.isEmpty());
                }
            }
        }

        for (int sourceY = 0; sourceY < SectionVoxelSnapshot.SECTION_SIZE; sourceY++) {
            for (int sourceZ = 0; sourceZ < SectionVoxelSnapshot.SECTION_SIZE; sourceZ++) {
                for (int sourceX = 0; sourceX < SectionVoxelSnapshot.SECTION_SIZE; sourceX++) {
                    if (!sources[uncheckedLocalBlockIndex(sourceX, sourceY, sourceZ)]) {
                        continue;
                    }
                    for (int y = Math.max(0, sourceY - 2); y <= Math.min(15, sourceY + 2); y++) {
                        for (int z = Math.max(0, sourceZ - 2); z <= Math.min(15, sourceZ + 2); z++) {
                            for (int x = Math.max(0, sourceX - 2); x <= Math.min(15, sourceX + 2); x++) {
                                dependencies[uncheckedLocalBlockIndex(x, y, z)] = true;
                            }
                        }
                    }
                }
            }
        }
        return dependencies;
    }

    private static BlockState[] captureBlockStates(
            LocalBlockStateSource blockStates,
            SectionKey key,
            BlockState[] captured
    ) {
        if (captured.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("block-state capture scratch must contain one entry per voxel");
        }
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    BlockState state = blockStates.get(x, y, z);
                    if (state == null) {
                        throw new IllegalStateException("section returned null BlockState at " + key
                                + " local=(" + x + ", " + y + ", " + z + ")");
                    }
                    captured[uncheckedLocalBlockIndex(x, y, z)] = state;
                }
            }
        }
        return captured;
    }

    private static boolean isLightingBoundaryCoordinate(int coordinate) {
        return coordinate < 2 || coordinate >= SectionVoxelSnapshot.SECTION_SIZE - 2;
    }

    /** Caller is an internal 0..15 section loop; public coordinate APIs retain validation. */
    private static int uncheckedLocalBlockIndex(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    /**
     * Emits four aggregate phases per section only for the smoke recorder.
     *
     * <p>The production path does not take timestamps in the 4096-block loop. The
     * diagnostic path intentionally attributes every world-thread interaction before
     * optimizing it, so a later change cannot shift cost between tint, light, fluid
     * or surface rules and incorrectly look like a throughput improvement.</p>
     */
    private static void recordExtractionCausality(
            SectionKey key,
            long extractionStartNanos,
            long stateAndMaterialNanos,
            long tintAndLightNanos,
            long fluidNanos,
            long vanillaSurfaceFactsNanos,
            String mode,
            int uniqueBlockStates,
            ExtractionCallFacts callFacts,
            SectionLightSnapshot sectionLight,
            long allocationNanos,
            long stateCaptureNanos,
            long dependencyAndLightCaptureNanos,
            long snapshotFreezeNanos
    ) {
        if (!FIRST_FRONT_CAUSALITY_ENABLED) {
            return;
        }
        long totalNanos = Math.max(0L, System.nanoTime() - extractionStartNanos);
        RtFirstFrontCausalityRecorder.recordSectionKey(
                "bridgeExtractStateMaterial",
                key,
                "mode=" + mode + ", micros=" + stateAndMaterialNanos / 1_000L
        );
        RtFirstFrontCausalityRecorder.recordSectionKey(
                "bridgeExtractTintLight",
                key,
                "mode=" + mode + ", micros=" + tintAndLightNanos / 1_000L
        );
        RtFirstFrontCausalityRecorder.recordSectionKey(
                "bridgeExtractFluid",
                key,
                "mode=" + mode + ", micros=" + fluidNanos / 1_000L
        );
        RtFirstFrontCausalityRecorder.recordSectionKey(
                "bridgeExtractSurfaceFacts",
                key,
                "mode=" + mode + ", micros=" + vanillaSurfaceFactsNanos / 1_000L
                        + ", totalMicros=" + totalNanos / 1_000L
        );
        if (callFacts != null) {
            RtFirstFrontCausalityRecorder.recordSectionKey(
                    "bridgeExtractCallFacts",
                    key,
                    callFacts.describe(mode, uniqueBlockStates)
            );
        }
        if (sectionLight != null && callFacts != null) {
            RtFirstFrontCausalityRecorder.recordSectionKey(
                    "bridgeExtractLightLayers",
                    key,
                    sectionLight.describe(mode)
            );
        }
        RtFirstFrontCausalityRecorder.recordSectionKey(
                "bridgeExtractOverhead",
                key,
                "mode=" + mode
                        + ", allocationMicros=" + allocationNanos / 1_000L
                        + ", stateCaptureMicros=" + stateCaptureNanos / 1_000L
                        + ", dependencyAndLightCaptureMicros=" + dependencyAndLightCaptureNanos / 1_000L
                        + ", snapshotFreezeMicros=" + snapshotFreezeNanos / 1_000L
        );
    }

    private static SectionVoxelSnapshot tryExtractSingletonPaletteSection(
            BlockAndTintGetter level,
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
        TintLayerCapture blockTintLayer0Colors = new TintLayerCapture();
        TintLayerCapture blockTintLayer1Colors = new TintLayerCapture();
        TintLayerCapture blockTintLayer2Colors = new TintLayerCapture();
        TintLayerCapture blockTintLayer3Colors = new TintLayerCapture();
        fillSingletonBlockTintColors(
                state,
                level,
                key,
                mapColors,
                blockTintLayer0Colors,
                blockTintLayer1Colors,
                blockTintLayer2Colors,
                blockTintLayer3Colors
        );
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
                blockTintLayer0Colors.values(),
                blockTintLayer1Colors.values(),
                blockTintLayer2Colors.values(),
                blockTintLayer3Colors.values(),
                fluidMapColors,
                lightEmissions,
                materialFlags,
                shadeBrightnesses,
                hasOnlyAir,
                hasFluid
        );
    }

    private static int extractMapColor(BlockState state, BlockAndTintGetter level, BlockPos pos) {
        MapColor mapColor = state.getMapColor(level, pos);
        if (mapColor == null || mapColor == MapColor.NONE) {
            return SectionVoxelSnapshot.NO_MAP_COLOR;
        }
        return mapColor.col & 0x00FF_FFFF;
    }

    private static int extractTintOrMapColor(BlockState state, BlockAndTintGetter level, BlockPos pos) {
        int tint = extractBlockTintLayerColor(state, level, pos, 0);
        if (tint != SectionVoxelSnapshot.NO_MAP_COLOR) {
            return tint;
        }
        return extractMapColor(state, level, pos);
    }

    private static int extractFluidTintMapColorAndLight(
            FluidState fluidState,
            BlockState hostBlockState,
            BlockState fluidBlockState,
            BlockAndTintGetter level,
            BlockPos pos
    ) {
        return SectionVoxelSnapshot.packMapColorAndLight(
                extractFluidTintOrMapColor(fluidState, hostBlockState, fluidBlockState, level, pos),
                extractLight(level, LightLayer.SKY, pos),
                extractLight(level, LightLayer.BLOCK, pos)
        );
    }

    private static int extractFluidTintOrMapColor(
            FluidState fluidState,
            BlockState hostBlockState,
            BlockState fluidBlockState,
            BlockAndTintGetter level,
            BlockPos pos
    ) {
        int tint = extractFluidTintColor(fluidState, hostBlockState, level, pos);
        if (tint != SectionVoxelSnapshot.NO_MAP_COLOR) {
            return tint;
        }
        return extractTintOrMapColor(fluidBlockState, level, pos);
    }

    private static void fillSingletonBlockTintColors(
            BlockState state,
            BlockAndTintGetter level,
            SectionKey key,
            int[] mapColors,
            TintLayerCapture blockTintLayer0Colors,
            TintLayerCapture blockTintLayer1Colors,
            TintLayerCapture blockTintLayer2Colors,
            TintLayerCapture blockTintLayer3Colors
    ) {
        if (mapColors.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("singleton block tint targets must match section size");
        }
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        blockPos.set(key.x() << 4, key.y() << 4, key.z() << 4);
        BlockMaterialFacts facts = BlockMaterialFacts.from(state, level, blockPos);
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                    int index = uncheckedLocalBlockIndex(x, y, z);
                    int tintLayer0Color = extractBlockTintLayerColor(state, level, blockPos, facts.tintSource(0), 0);
                    blockTintLayer0Colors.set(index, tintLayer0Color);
                    mapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(
                            tintLayer0Color != SectionVoxelSnapshot.NO_MAP_COLOR
                                    ? tintLayer0Color
                                    : facts.mapColorRgb(),
                            extractLight(level, LightLayer.SKY, blockPos),
                            extractLight(level, LightLayer.BLOCK, blockPos)
                    );
                    blockTintLayer1Colors.set(
                            index, extractBlockTintLayerColor(state, level, blockPos, facts.tintSource(1), 1)
                    );
                    blockTintLayer2Colors.set(
                            index, extractBlockTintLayerColor(state, level, blockPos, facts.tintSource(2), 2)
                    );
                    blockTintLayer3Colors.set(
                            index, extractBlockTintLayerColor(state, level, blockPos, facts.tintSource(3), 3)
                    );
                }
            }
        }
    }

    private static void fillSingletonFluidTintMapColorAndLight(
            BlockState state,
            BlockAndTintGetter level,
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
                    target[uncheckedLocalBlockIndex(x, y, z)] =
                            extractFluidTintMapColorAndLight(fluid, state, fluidBlockState, level, blockPos);
                }
            }
        }
    }

    private static int extractLight(BlockAndTintGetter level, LightLayer layer, BlockPos pos) {
        try {
            return Math.max(0, Math.min(15, level.getBrightness(layer, pos)));
        } catch (RuntimeException | LinkageError ex) {
            return 0;
        }
    }

    private static void fillSingletonFluidFlow(
            BlockAndTintGetter level,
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
        BlockPos.MutableBlockPos neighborPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos verticalNeighborPos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                    int packedFlow = packedFluidFlow(fluid, level, blockPos, neighborPos, verticalNeighborPos);
                    int index = uncheckedLocalBlockIndex(x, y, z);
                    targetX[index] = (byte) packedFlow;
                    targetZ[index] = (byte) (packedFlow >>> Byte.SIZE);
                }
            }
        }
    }

    /**
     * Allocation-free translation of Minecraft 26.2's {@link FlowingFluid#getFlow} contract.
     *
     * <p>The snapshot owns only quantized X/Z components, so constructing the intermediate
     * {@link Vec3}, direction iterator, and neighbor positions for every fluid voxel has no
     * semantic value. This path is used only while the runtime dispatch target is exactly the
     * inherited vanilla implementation. A custom fluid that overrides either flow or solid-face
     * behavior stays on its virtual method and therefore keeps its mod-defined semantics.</p>
     */
    static int packedFluidFlow(
            FluidState fluidState,
            BlockAndTintGetter level,
            BlockPos position,
            BlockPos.MutableBlockPos neighborPos,
            BlockPos.MutableBlockPos verticalNeighborPos
    ) {
        Fluid fluidType = fluidState.getType();
        if (!(fluidType instanceof FlowingFluid)
                || !VANILLA_FLOW_IMPLEMENTATION.get(fluidType.getClass())) {
            Vec3 flow = fluidState.getFlow(level, position);
            return packFluidFlowComponents(flow == null ? 0.0D : flow.x, flow == null ? 0.0D : flow.z);
        }

        double flowX = 0.0D;
        double flowZ = 0.0D;
        float ownHeight = fluidState.getOwnHeight();
        for (Direction direction : HORIZONTAL_DIRECTIONS) {
            neighborPos.setWithOffset(position, direction);
            FluidState neighborFluid = level.getFluidState(neighborPos);
            if (!affectsVanillaFlow(fluidType, neighborFluid)) {
                continue;
            }

            float neighborHeight = neighborFluid.getOwnHeight();
            float heightDelta = 0.0F;
            if (neighborHeight == 0.0F) {
                if (!level.getBlockState(neighborPos).blocksMotion()) {
                    verticalNeighborPos.setWithOffset(neighborPos, Direction.DOWN);
                    FluidState belowNeighborFluid = level.getFluidState(verticalNeighborPos);
                    if (affectsVanillaFlow(fluidType, belowNeighborFluid)) {
                        neighborHeight = belowNeighborFluid.getOwnHeight();
                        if (neighborHeight > 0.0F) {
                            heightDelta = ownHeight - (neighborHeight - 0.8888889F);
                        }
                    }
                }
            } else if (neighborHeight > 0.0F) {
                heightDelta = ownHeight - neighborHeight;
            }
            if (heightDelta != 0.0F) {
                flowX += (double) ((float) direction.getStepX() * heightDelta);
                flowZ += (double) ((float) direction.getStepZ() * heightDelta);
            }
        }

        if (fluidState.getValue(FlowingFluid.FALLING)) {
            for (Direction direction : HORIZONTAL_DIRECTIONS) {
                neighborPos.setWithOffset(position, direction);
                verticalNeighborPos.setWithOffset(neighborPos, Direction.UP);
                if (isVanillaFlowSolidFace(fluidType, level, neighborPos, direction)
                        || isVanillaFlowSolidFace(fluidType, level, verticalNeighborPos, direction)) {
                    double horizontalLength = Math.sqrt(flowX * flowX + flowZ * flowZ);
                    if (horizontalLength < 1.0E-5F) {
                        flowX = 0.0D;
                        flowZ = 0.0D;
                    } else {
                        flowX /= horizontalLength;
                        flowZ /= horizontalLength;
                    }
                    double fallingLength = Math.sqrt(flowX * flowX + 36.0D + flowZ * flowZ);
                    flowX /= fallingLength;
                    flowZ /= fallingLength;
                    return packFluidFlowComponents(flowX, flowZ);
                }
            }
        }

        double horizontalLength = Math.sqrt(flowX * flowX + flowZ * flowZ);
        if (horizontalLength < 1.0E-5F) {
            return 0;
        }
        return packFluidFlowComponents(flowX / horizontalLength, flowZ / horizontalLength);
    }

    private static boolean affectsVanillaFlow(Fluid fluidType, FluidState neighborFluid) {
        return neighborFluid.isEmpty() || neighborFluid.getType().isSame(fluidType);
    }

    private static boolean isVanillaFlowSolidFace(
            Fluid fluidType,
            BlockAndTintGetter level,
            BlockPos position,
            Direction direction
    ) {
        BlockState state = level.getBlockState(position);
        if (level.getFluidState(position).getType().isSame(fluidType)) {
            return false;
        }
        if (direction == Direction.UP) {
            return true;
        }
        if (state.getBlock() instanceof IceBlock) {
            return false;
        }
        return state.isFaceSturdy(level, position, direction);
    }

    private static int packFluidFlowComponents(double flowX, double flowZ) {
        return Byte.toUnsignedInt(quantizeFluidFlow(flowX))
                | (Byte.toUnsignedInt(quantizeFluidFlow(flowZ)) << Byte.SIZE);
    }

    /** Shared snapshot/oracle quantization for a normalized Vanilla fluid-flow component. */
    public static byte quantizeFluidFlow(double component) {
        if (!Double.isFinite(component)) {
            return 0;
        }
        int signed = (int) Math.round(Math.max(-1.0D, Math.min(1.0D, component)) * Byte.MAX_VALUE);
        return (byte) Math.max(Byte.MIN_VALUE, Math.min(Byte.MAX_VALUE, signed));
    }

    /** Stable family identity that merges still/flowing registry entries for the same fluid. */
    public static int fluidTypeFamilyId(Fluid fluid) {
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
            BlockAndTintGetter level,
            SectionKey key,
            byte[] materialFlags,
            byte[] shadeBrightnesses
    ) {
        if (materialFlags.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION
                || shadeBrightnesses.length != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("singleton vanilla lighting targets must match section size");
        }
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        blockPos.set(key.x() << 4, key.y() << 4, key.z() << 4);
        BlockMaterialFacts facts = BlockMaterialFacts.from(state, level, blockPos);
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    blockPos.set((key.x() << 4) + x, (key.y() << 4) + y, (key.z() << 4) + z);
                    int index = uncheckedLocalBlockIndex(x, y, z);
                    materialFlags[index] = packMaterialFlags(state, level, blockPos, facts);
                    shadeBrightnesses[index] = packShadeBrightness(state, level, blockPos);
                }
            }
        }
    }

    private static int extractBlockTintLayerColor(BlockState state, BlockAndTintGetter level, BlockPos pos, int tintLayer) {
        if (tintLayer < 0) {
            return SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null) {
                return missingBlockTintLayerColor(tintLayer);
            }
            /*
             * Vanilla applies BakedQuad.MaterialInfo.tintIndex per quad. Capture the
             * common tint layers as renderer-owned RGB values here so the async mesh
             * path can select the right layer without reaching back into Minecraft.
             */
            BlockColors blockColors = minecraft.getBlockColors();
            BlockTintSource tintSource = blockColors == null ? null : blockColors.getTintSource(state, tintLayer);
            return extractBlockTintLayerColor(state, level, pos, tintSource, tintLayer);
        } catch (RuntimeException | LinkageError ex) {
            return missingBlockTintLayerColor(tintLayer);
        }
    }

    private static int extractBlockTintLayerColor(
            BlockState state,
            BlockAndTintGetter level,
            BlockPos pos,
            BlockTintSource tintSource,
            int tintLayer
    ) {
        if (tintSource == null) {
            return missingBlockTintLayerColor(tintLayer);
        }
        try {
            int color = tintSource.colorInWorld(state, level, pos);
            if (color == -1) {
                return missingBlockTintLayerColor(tintLayer);
            }
            return color & 0x00FF_FFFF;
        } catch (RuntimeException | LinkageError ex) {
            return missingBlockTintLayerColor(tintLayer);
        }
    }

    private static int missingBlockTintLayerColor(int tintLayer) {
        return tintLayer == 0
                ? SectionVoxelSnapshot.NO_MAP_COLOR
                : SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
    }

    private static int extractFluidTintColor(
            FluidState fluidState,
            BlockState hostBlockState,
            BlockAndTintGetter level,
            BlockPos pos
    ) {
        try {
            if (fluidState == null || fluidState.isEmpty()) {
                return SectionVoxelSnapshot.NO_MAP_COLOR;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null
                    || minecraft.getModelManager() == null
                    || minecraft.getModelManager().getFluidStateModelSet() == null) {
                return SectionVoxelSnapshot.NO_MAP_COLOR;
            }
            FluidModel model = minecraft.getModelManager().getFluidStateModelSet().get(fluidState);
            if (model == null || model.tintSource() == null) {
                return SectionVoxelSnapshot.NO_MAP_COLOR;
            }
            /*
             * Vanilla FluidRenderer does not ask the water block's terrain-particle
             * tint for surface quads. It samples the FluidModel tint source. Keeping
             * that distinction here prevents water, bubble columns, and modded
             * fluids from falling back to gray sprites or unrelated block map colors.
             */
            int color = model.tintSource().colorInWorld(hostBlockState, level, pos);
            if (color == -1) {
                return SectionVoxelSnapshot.NO_MAP_COLOR;
            }
            return color & 0x00FF_FFFF;
        } catch (RuntimeException | LinkageError ex) {
            return SectionVoxelSnapshot.NO_MAP_COLOR;
        }
    }

    private static byte packMaterialFlags(
            BlockState state,
            BlockAndTintGetter level,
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

    private static byte packShadeBrightness(BlockState state, BlockAndTintGetter level, BlockPos pos) {
        try {
            return (byte) Math.round(clamp01(state.getShadeBrightness(level, pos)) * 255.0F);
        } catch (RuntimeException | LinkageError ex) {
            return (byte) 255;
        }
    }

    private static boolean isVanillaAoTranslucent(BlockState state, BlockAndTintGetter level, BlockPos pos) {
        try {
            return !state.isViewBlocking(level, pos) || state.getLightDampening() == 0;
        } catch (RuntimeException | LinkageError ex) {
            return !state.canOcclude() || state.isAir() || legacyLiquidBlock(state);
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

    /**
     * Per-section evidence for calls that can cross back into ClientLevel.
     * This object exists only while the smoke causality recorder is enabled;
     * keeping it local avoids synchronization and leaves production extraction
     * with no diagnostic counters in its 4096-voxel loop.
     */
    private static final class ExtractionCallFacts {
        private int voxels;
        private int airVoxels;
        private int visibleVoxels;
        private int fluidVoxels;
        private int blockLightReads;
        private int blockLightLayerReads;
        private int blockLightFallbackWorldQueries;
        private int fluidLightReads;
        private int surfaceWorldQueries;
        private final int[] tintSourceVoxels = new int[4];
        private final int[] tintCalls = new int[4];

        private void observeVoxel(BlockMaterialFacts facts) {
            voxels++;
            if (facts.air()) {
                airVoxels++;
            }
            if (facts.renderShapeVisible()) {
                visibleVoxels++;
            }
            for (int layer = 0; layer < tintSourceVoxels.length; layer++) {
                if (facts.tintSource(layer) != null) {
                    tintSourceVoxels[layer]++;
                }
            }
        }

        private void observeTintCall(BlockTintSource source, int layer) {
            if (source != null && layer >= 0 && layer < tintCalls.length) {
                tintCalls[layer]++;
            }
        }

        private void observeBlockLightPair(boolean skyLayerPresent, boolean blockLayerPresent) {
            blockLightReads += 2;
            blockLightLayerReads += (skyLayerPresent ? 1 : 0) + (blockLayerPresent ? 1 : 0);
            blockLightFallbackWorldQueries += (skyLayerPresent ? 0 : 1) + (blockLayerPresent ? 0 : 1);
        }

        private void observeFluidLightPair() {
            fluidLightReads += 2;
        }

        private void observeFluidVoxel() {
            fluidVoxels++;
        }

        private void observeSurfaceWorldQueries() {
            // shade brightness plus vanilla AO translucency each query the region.
            surfaceWorldQueries += 2;
        }

        private String describe(String mode, int uniqueBlockStates) {
            return "mode=" + mode
                    + ", voxels=" + voxels
                    + ", uniqueBlockStates=" + uniqueBlockStates
                    + ", airVoxels=" + airVoxels
                    + ", visibleVoxels=" + visibleVoxels
                    + ", fluidVoxels=" + fluidVoxels
                    + ", blockLightReads=" + blockLightReads
                    + ", blockLightLayerReads=" + blockLightLayerReads
                    + ", blockLightFallbackWorldQueries=" + blockLightFallbackWorldQueries
                    + ", fluidLightReads=" + fluidLightReads
                    + ", tintSourceVoxels=" + java.util.Arrays.toString(tintSourceVoxels)
                    + ", tintCalls=" + java.util.Arrays.toString(tintCalls)
                    + ", surfaceWorldQueries=" + surfaceWorldQueries;
        }
    }

    /** Immutable section-local light staging with explicit world-query fallback. */
    private static final class SectionLightSnapshot {
        private final DataLayer sky;
        private final DataLayer block;

        private SectionLightSnapshot(DataLayer sky, DataLayer block) {
            this.sky = sky;
            this.block = block;
        }

        private static SectionLightSnapshot capture(BlockAndTintGetter level, SectionKey key) {
            try {
                SectionPos sectionPos = SectionPos.of(key.x(), key.y(), key.z());
                DataLayer sky = level.getLightEngine().getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos);
                DataLayer block = level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
                return new SectionLightSnapshot(
                        sky == null ? null : sky.copy(),
                        block == null ? null : block.copy()
                );
            } catch (RuntimeException | LinkageError ex) {
                return new SectionLightSnapshot(null, null);
            }
        }

        private int sky(int x, int y, int z, BlockAndTintGetter level, BlockPos pos) {
            return sky == null ? extractLight(level, LightLayer.SKY, pos) : sky.get(x, y, z);
        }

        private int block(int x, int y, int z, BlockAndTintGetter level, BlockPos pos) {
            return block == null ? extractLight(level, LightLayer.BLOCK, pos) : block.get(x, y, z);
        }

        private boolean hasSkyLayer() {
            return sky != null;
        }

        private boolean hasBlockLayer() {
            return block != null;
        }

        private String describe(String mode) {
            return "mode=" + mode
                    + ", skyLayer=" + (sky == null ? "missing" : "present")
                    + ", blockLayer=" + (block == null ? "missing" : "present");
        }
    }

    /**
     * Builds the snapshot's existing scalar-or-dense tint representation
     * without first allocating a dense array that the snapshot immediately
     * compresses again. Extraction visits every voxel in linear-index order;
     * enforcing that order prevents an unwritten slot from being mistaken for
     * the no-tint sentinel during the uniform-to-dense transition.
     */
    static final class TintLayerCapture {
        private int uniformColor = SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
        private int written;
        private int[] denseColors;

        void set(int index, int color) {
            if (index != written || index < 0 || index >= SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
                throw new IllegalArgumentException("tint capture indices must be written once in ascending order");
            }
            int normalizedColor = color == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR
                    ? color
                    : color & SectionVoxelSnapshot.MAP_COLOR_RGB_MASK;
            if (denseColors == null && written == 0) {
                uniformColor = normalizedColor;
            } else if (denseColors == null && normalizedColor != uniformColor) {
                denseColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
                java.util.Arrays.fill(denseColors, uniformColor);
            }
            if (denseColors != null) {
                denseColors[index] = normalizedColor;
            }
            written++;
        }

        int[] values() {
            if (written != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
                throw new IllegalStateException(
                        "incomplete tint capture: " + written + '/' + SectionVoxelSnapshot.BLOCKS_PER_SECTION
                );
            }
            return denseColors == null ? new int[]{uniformColor} : denseColors;
        }
    }

    private record BlockMaterialFacts(
            int blockStateId,
            int mapColorRgb,
            byte lightEmission,
            boolean renderShapeVisible,
            boolean air,
            boolean liquid,
            boolean occludesNeighbors,
            boolean fluidHeightSolid,
            BlockTintSource[] tintSources
    ) {
        private static BlockMaterialFacts from(BlockState state, BlockAndTintGetter level, BlockPos pos) {
            return new BlockMaterialFacts(
                    Block.getId(state),
                    extractMapColor(state, level, pos),
                    (byte) clampUnsignedByte(state.getLightEmission()),
                    state.getRenderShape() != RenderShape.INVISIBLE,
                    state.isAir(),
                    legacyLiquidBlock(state),
                    state.canOcclude(),
                    isFluidHeightSolid(state),
                    resolveTintSources(state)
            );
        }

        private BlockTintSource tintSource(int tintLayer) {
            return tintLayer >= 0 && tintLayer < tintSources.length ? tintSources[tintLayer] : null;
        }

        private static BlockTintSource[] resolveTintSources(BlockState state) {
            BlockTintSource[] sources = new BlockTintSource[4];
            try {
                Minecraft minecraft = Minecraft.getInstance();
                BlockColors blockColors = minecraft == null ? null : minecraft.getBlockColors();
                if (blockColors == null) {
                    return sources;
                }
                for (int tintLayer = 0; tintLayer < sources.length; tintLayer++) {
                    sources[tintLayer] = blockColors.getTintSource(state, tintLayer);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Missing tint services retain the same sentinel fallback as per-block lookup.
            }
            return sources;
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

    /**
     * Keeps the only remaining legacy fact on this extraction boundary.
     *
     * <p>{@code BlockState.liquid()} distinguishes a true liquid block from a
     * waterlogged model block. Replacing it with a non-empty FluidState would
     * make waterlogged foliage enter the terrain-fluid path, which violates
     * the separate block/fluid geometry contract.</p>
     */
    @SuppressWarnings("deprecation")
    private static boolean legacyLiquidBlock(BlockState state) {
        return state.liquid();
    }

    @SuppressWarnings("deprecation")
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
