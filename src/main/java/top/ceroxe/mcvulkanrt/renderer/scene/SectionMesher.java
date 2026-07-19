package top.ceroxe.mcvulkanrt.renderer.scene;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntPredicate;

/**
 * 从 material facts 生成 section face proxy。
 *
 * <p>边界剔除必须和 section 内部剔除走同一条 material 判定路径。否则每个 16x16x16
 * section 都会把与相邻 section 接触的面误当成外表面，直接放大 face/material/BLAS/TLAS
 * 工作量，并把本该不可见的贴图面暴露到 RT 画面里。</p>
 */
public final class SectionMesher {
    private static final FaceDirection[] FACE_DIRECTIONS = FaceDirection.values();
    private static final int BLOCKS_PER_SECTION = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
    private static final int SECTION_SIZE = SectionVoxelSnapshot.SECTION_SIZE;
    private static final float VANILLA_MAX_FLUID_HEIGHT = 0.8888889F;
    private static final ThreadLocal<BuildScratch> BUILD_SCRATCH =
            ThreadLocal.withInitial(BuildScratch::new);
    private static volatile boolean minecraftFluidOcclusionShapesEnabled;

    private final VoxelMaterialClassifier classifier;
    private final PositionedModelResolver modelResolver;
    private final PositionedBakedModelResolver bakedModelResolver;
    private final FluidOcclusionShapeResolver fluidOcclusionShapeResolver;

    public SectionMesher() {
        this(VoxelMaterialClassifier.DEFAULT_CONSERVATIVE);
    }

    public SectionMesher(VoxelMaterialClassifier classifier) {
        this(
                classifier,
                RtTextureCatalog::resolveModelQuads,
                null,
                SectionMesher::minecraftFluidOcclusionShape
        );
    }

    SectionMesher(VoxelMaterialClassifier classifier, IntPredicate bakedModelResolver) {
        this(classifier, bakedModelResolver, SectionMesher::minecraftFluidOcclusionShape);
    }

    SectionMesher(
            VoxelMaterialClassifier classifier,
            IntPredicate bakedModelResolver,
            FluidOcclusionShapeResolver fluidOcclusionShapeResolver
    ) {
        this(
                classifier,
                null,
                (blockStateId, ignoredX, ignoredY, ignoredZ) ->
                        Objects.requireNonNull(bakedModelResolver, "bakedModelResolver").test(blockStateId),
                fluidOcclusionShapeResolver
        );
    }

    private SectionMesher(
            VoxelMaterialClassifier classifier,
            PositionedModelResolver modelResolver,
            PositionedBakedModelResolver bakedModelResolver,
            FluidOcclusionShapeResolver fluidOcclusionShapeResolver
    ) {
        this.classifier = Objects.requireNonNull(classifier, "classifier");
        if ((modelResolver == null) == (bakedModelResolver == null)) {
            throw new IllegalArgumentException("exactly one model resolver must be supplied");
        }
        this.modelResolver = modelResolver;
        this.bakedModelResolver = bakedModelResolver;
        this.fluidOcclusionShapeResolver = Objects.requireNonNull(
                fluidOcclusionShapeResolver,
                "fluidOcclusionShapeResolver"
        );
    }

    public static void enableMinecraftFluidOcclusionShapes() {
        minecraftFluidOcclusionShapesEnabled = true;
    }

    public SectionGeometrySnapshot build(SectionEncodedSnapshot section) {
        Objects.requireNonNull(section, "section");
        return build(section, Map.of());
    }

    public SectionGeometrySnapshot build(
            SectionEncodedSnapshot section,
            Map<FaceDirection, SectionVoxelSnapshot> neighborSections
    ) {
        Objects.requireNonNull(section, "section");
        return build(section, SectionNeighborhood.fromFaceNeighbors(section.key(), neighborSections));
    }

    public SectionGeometrySnapshot build(
            SectionEncodedSnapshot section,
            SectionNeighborhood neighborhood
    ) {
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(neighborhood, "neighborhood");
        return stageFromAccessors(
                section.key(),
                section::blockStateIdAt,
                section::fluidBlockStateIdAt,
                section::fluidTypeIdAt,
                section::fluidAmountAt,
                section::fluidFlowXAt,
                section::fluidFlowZAt,
                section::mapColorAt,
                section::blockTintLayerColorAt,
                section::fluidMapColorAt,
                section::lightEmissionAt,
                section::materialFlagsAt,
                section::shadeBrightnessAt,
                neighborhood
        ).toSnapshot(section.paletteSize(), section.runCount());
    }

    public SectionGeometrySnapshot build(
            SectionVoxelSnapshot section,
            int sourcePaletteSize,
            int sourceRunCount
    ) {
        return build(section, sourcePaletteSize, sourceRunCount, Map.of());
    }

    public SectionGeometrySnapshot build(
            SectionVoxelSnapshot section,
            int sourcePaletteSize,
            int sourceRunCount,
            Map<FaceDirection, SectionVoxelSnapshot> neighborSections
    ) {
        Objects.requireNonNull(section, "section");
        return build(
                section,
                sourcePaletteSize,
                sourceRunCount,
                SectionNeighborhood.fromFaceNeighbors(section.key(), neighborSections)
        );
    }

    public SectionGeometrySnapshot build(
            SectionVoxelSnapshot section,
            int sourcePaletteSize,
            int sourceRunCount,
            SectionNeighborhood neighborhood
    ) {
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(neighborhood, "neighborhood");
        return stageFromAccessors(
                section.key(),
                section::blockStateIdAt,
                section::fluidBlockStateIdAt,
                section::fluidTypeIdAt,
                section::fluidAmountAt,
                section::fluidFlowXAt,
                section::fluidFlowZAt,
                section::mapColorAt,
                section::blockTintLayerColorAt,
                section::fluidMapColorAt,
                section::lightEmissionAt,
                section::materialFlagsAt,
                section::shadeBrightnessAt,
                neighborhood
        ).toSnapshot(sourcePaletteSize, sourceRunCount);
    }

    /**
     * Produces the worker-private face representation consumed immediately by {@link SectionMeshBuilder}.
     * Snapshot materialization deliberately stays outside this path so production does not allocate one
     * immutable object per extracted face.
     */
    SectionFaceStaging stage(
            SectionVoxelSnapshot section,
            SectionNeighborhood neighborhood
    ) {
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(neighborhood, "neighborhood");
        return stageFromAccessors(
                section.key(),
                section::blockStateIdAt,
                section::fluidBlockStateIdAt,
                section::fluidTypeIdAt,
                section::fluidAmountAt,
                section::fluidFlowXAt,
                section::fluidFlowZAt,
                section::mapColorAt,
                section::blockTintLayerColorAt,
                section::fluidMapColorAt,
                section::lightEmissionAt,
                section::materialFlagsAt,
                section::shadeBrightnessAt,
                neighborhood
        );
    }

    private SectionFaceStaging stageFromAccessors(
            SectionKey key,
            VoxelIntAccessor blockStates,
            VoxelIntAccessor fluidBlockStates,
            VoxelIntAccessor fluidTypes,
            VoxelIntAccessor fluidAmounts,
            VoxelIntAccessor fluidFlowXs,
            VoxelIntAccessor fluidFlowZs,
            VoxelIntAccessor mapColors,
            VoxelTintLayerAccessor blockTintLayerColors,
            VoxelIntAccessor fluidMapColors,
            VoxelIntAccessor lightEmissions,
            VoxelIntAccessor materialFlags,
            VoxelIntAccessor shadeBrightnesses,
            SectionNeighborhood neighborhood
    ) {
        boolean phaseRecording = SectionMesherFlightRecorder.enabled();
        long totalStartNanos = phaseRecording ? System.nanoTime() : 0L;
        long totalStartCpuNanos = phaseRecording ? SectionMesherFlightRecorder.currentThreadCpuNanos() : 0L;
        /*
         * One worker builds one section at a time, yet the old path allocated
         * sixteen 4096-element classification arrays for every section. At a
         * 32-chunk radius this generated enough short-lived arrays to force
         * repeated old collections before the first RT front converged. Keep
         * the arena thread-confined and overwrite every slot below; immutable
         * SectionFace/SectionGeometrySnapshot ownership remains unchanged.
         */
        BuildScratch scratch = BUILD_SCRATCH.get();
        boolean[] blockRenderable = scratch.blockRenderable;
        boolean[] fluidRenderable = scratch.fluidRenderable;
        int[] blockStateValues = scratch.blockStateValues;
        int[] fluidBlockStateValues = scratch.fluidBlockStateValues;
        int[] fluidTypeValues = scratch.fluidTypeValues;
        int[] fluidValues = scratch.fluidValues;
        int[] fluidFlowXValues = scratch.fluidFlowXValues;
        int[] fluidFlowZValues = scratch.fluidFlowZValues;
        int[] mapColorValues = scratch.mapColorValues;
        int[] blockTintLayer0Values = scratch.blockTintLayer0Values;
        int[] blockTintLayer1Values = scratch.blockTintLayer1Values;
        int[] blockTintLayer2Values = scratch.blockTintLayer2Values;
        int[] blockTintLayer3Values = scratch.blockTintLayer3Values;
        int[] fluidMapColorValues = scratch.fluidMapColorValues;
        int[] lightEmissionValues = scratch.lightEmissionValues;
        int[] materialFlagValues = scratch.materialFlagValues;
        int[] shadeBrightnessValues = scratch.shadeBrightnessValues;
        scratch.lightSampler.configure(
                mapColorValues,
                lightEmissionValues,
                materialFlagValues,
                shadeBrightnessValues,
                neighborhood
        );
        int renderableFaceSources = 0;
        int blockFaceSources = 0;
        int fluidFaceSources = 0;

        /*
         * Classification is the hot section-build path. Cache the per-block material
         * decision once so the six neighbor probes do not repeatedly chase palette/RLE
         * runs or re-run conservative material rules for the same voxel.
         */
        for (int y = 0; y < SECTION_SIZE; y++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                for (int x = 0; x < SECTION_SIZE; x++) {
                    int index = linearIndex(x, y, z);
                    int blockStateId = blockStates.at(x, y, z);
                    int fluidBlockStateId = fluidBlockStates.at(x, y, z);
                    int fluidTypeId = fluidTypes.at(x, y, z);
                    int fluidAmount = fluidAmounts.at(x, y, z);
                    int flags = materialFlags.at(x, y, z);
                    blockStateValues[index] = blockStateId;
                    fluidBlockStateValues[index] = fluidBlockStateId;
                    fluidTypeValues[index] = fluidTypeId;
                    fluidValues[index] = fluidAmount;
                    fluidFlowXValues[index] = fluidFlowXs.at(x, y, z);
                    fluidFlowZValues[index] = fluidFlowZs.at(x, y, z);
                    mapColorValues[index] = mapColors.at(x, y, z);
                    blockTintLayer0Values[index] = blockTintLayerColors.at(x, y, z, 0);
                    blockTintLayer1Values[index] = blockTintLayerColors.at(x, y, z, 1);
                    blockTintLayer2Values[index] = blockTintLayerColors.at(x, y, z, 2);
                    blockTintLayer3Values[index] = blockTintLayerColors.at(x, y, z, 3);
                    lightEmissionValues[index] = lightEmissions.at(x, y, z);
                    materialFlagValues[index] = flags;
                    fluidMapColorValues[index] = fluidMapColors.at(x, y, z);
                    shadeBrightnessValues[index] = shadeBrightnesses.at(x, y, z);
                    boolean pureFluidBlock = isPureFluidBlock(blockStateId, fluidBlockStateId, fluidAmount, flags);
                    boolean voxelBlockRenderable = !pureFluidBlock
                            && classifier.isRenderable(blockStateId, 0, flags)
                            && (flags & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) != 0;
                    boolean voxelFluidRenderable = fluidAmount > 0 && fluidBlockStateId != 0;
                    blockRenderable[index] = voxelBlockRenderable;
                    fluidRenderable[index] = voxelFluidRenderable;
                    if (voxelBlockRenderable) {
                        renderableFaceSources++;
                        blockFaceSources++;
                    }
                    if (voxelFluidRenderable) {
                        renderableFaceSources++;
                        fluidFaceSources++;
                    }
                }
            }
        }
        long classificationNanos = phaseRecording ? System.nanoTime() - totalStartNanos : 0L;
        long classificationCpuNanos = phaseRecording
                ? SectionMesherFlightRecorder.currentThreadCpuNanos() - totalStartCpuNanos
                : 0L;
        long surfaceEmissionStartNanos = phaseRecording ? System.nanoTime() : 0L;
        long surfaceEmissionStartCpuNanos = phaseRecording
                ? SectionMesherFlightRecorder.currentThreadCpuNanos()
                : 0L;

        SectionFaceStaging faces = scratch.faceStaging;
        faces.reset(key, Math.min(renderableFaceSources * FACE_DIRECTIONS.length, 4096));
        int modelFactCount = 0;
        for (int y = 0; y < SECTION_SIZE; y++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                for (int x = 0; x < SECTION_SIZE; x++) {
                    int index = linearIndex(x, y, z);
                    int blockStateId = blockStateValues[index];
                    int fluidAmount = fluidValues[index];
                    int flags = materialFlagValues[index];
                    if (blockRenderable[index]) {
                        int blockFaceStart = faces.faceCount();
                        RtTextureCatalog.ModelQuads resolvedModel = modelResolver == null
                                ? null
                                : Objects.requireNonNull(
                                        modelResolver.resolve(
                                                blockStateId,
                                                (key.x() << 4) + x,
                                                (key.y() << 4) + y,
                                                (key.z() << 4) + z
                                        ),
                                        "resolved model"
                                );
                        boolean bakedModelBlock = resolvedModel == null
                                ? isBakedModelBlock(blockStateId, key, x, y, z)
                                : resolvedModel.usesBakedGeometry();
                        for (FaceDirection direction : FACE_DIRECTIONS) {
                            boolean faceVisible = shouldRenderBlockFace(
                                    blockStateId,
                                    flags,
                                    blockStateValues,
                                    materialFlagValues,
                                    neighborhood,
                                    direction,
                                    x,
                                    y,
                                    z
                            );
                            if (faceVisible || bakedModelBlock) {
                                int faceMapColor = mapColorWithExteriorLight(
                                        mapColorValues[index],
                                        mapColorValues,
                                        neighborhood,
                                        direction,
                                        x,
                                        y,
                                        z
                                );
                                int[] vertexLighting = scratch.vertexLighting;
                                vanillaVertexLighting(
                                        scratch.lightSampler,
                                        direction,
                                        x,
                                        y,
                                        z,
                                        true,
                                        vertexLighting
                                );
                                repairVertexLightingFloorInPlace(vertexLighting, faceMapColor);
                                faces.append(
                                        x,
                                        y,
                                        z,
                                        direction,
                                        blockStateId,
                                        0,
                                        faceMapColor,
                                        blockTintLayer0Values[index],
                                        blockTintLayer1Values[index],
                                        blockTintLayer2Values[index],
                                        blockTintLayer3Values[index],
                                        lightEmissionValues[index],
                                        flags & ~SectionVoxelSnapshot.FLAG_LIQUID,
                                        faceVisible,
                                        vertexLighting[0],
                                        vertexLighting[1],
                                        vertexLighting[2],
                                        vertexLighting[3],
                                        SectionFace.FLUID_HEIGHT_SCALE,
                                        SectionFace.FLUID_HEIGHT_SCALE,
                                        SectionFace.FLUID_HEIGHT_SCALE,
                                        SectionFace.FLUID_HEIGHT_SCALE,
                                        0,
                                        0,
                                        false,
                                        SectionFace.UNKNOWN_FLUID_TYPE_ID
                                );
                            }
                        }
                        if (resolvedModel != null && faces.faceCount() > blockFaceStart) {
                            scratch.modelBlockIndices[modelFactCount] = index;
                            scratch.models[modelFactCount] = resolvedModel;
                            modelFactCount++;
                        }
                    }

                    if (fluidRenderable[index]) {
                        int[] fluidCornerHeights = scratch.fluidCornerHeights;
                        fluidCornerHeights(
                                fluidValues,
                                fluidBlockStateValues,
                                fluidTypeValues,
                                blockStateValues,
                                materialFlagValues,
                                neighborhood,
                                fluidBlockStateValues[index],
                                fluidTypeValues[index],
                                x,
                                y,
                                z,
                                fluidCornerHeights
                        );
                        int fluidBlockStateId = fluidBlockStateValues[index];
                        int fluidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                                | SectionVoxelSnapshot.FLAG_LIQUID
                                | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN
                                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
                        for (FaceDirection direction : FACE_DIRECTIONS) {
                            int[] fluidHeights = scratch.fluidFaceHeights;
                            fluidFaceHeights(direction, fluidCornerHeights, fluidHeights);
                            if (shouldRenderFluidFace(
                                    blockStateValues[index],
                                    fluidBlockStateId,
                                    fluidTypeValues[index],
                                    fluidAmount,
                                    fluidHeights,
                                    blockStateValues,
                                    fluidBlockStateValues,
                                    fluidTypeValues,
                                    fluidValues,
                                    materialFlagValues,
                                    neighborhood,
                                    fluidOcclusionShapeResolver,
                                    direction,
                                    x,
                                    y,
                                    z
                            )) {
                                int sourceFluidMapColor = fluidMapColorValues[index] != SectionVoxelSnapshot.NO_MAP_COLOR
                                        ? fluidMapColorValues[index]
                                        : mapColorValues[index];
                                int faceMapColor = fluidFaceMapColorWithLight(
                                        sourceFluidMapColor,
                                        mapColorValues,
                                        neighborhood,
                                        x,
                                        y,
                                        z
                                );
                                int packedVertexLighting = VanillaQuadLighting.packFlatVertex(faceMapColor, direction);
                                faces.append(
                                        x,
                                        y,
                                        z,
                                        direction,
                                        fluidBlockStateId,
                                        fluidAmount,
                                        faceMapColor,
                                        SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                                        SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                                        SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                                        SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                                        lightEmissionValues[index],
                                        fluidFlags,
                                        true,
                                        packedVertexLighting,
                                        packedVertexLighting,
                                        packedVertexLighting,
                                        packedVertexLighting,
                                        fluidHeights[0],
                                        fluidHeights[1],
                                        fluidHeights[2],
                                        fluidHeights[3],
                                        fluidFlowXValues[index],
                                        fluidFlowZValues[index],
                                        shouldUseFluidSideOverlay(
                                                blockStateValues,
                                                neighborhood,
                                                direction,
                                                x,
                                                y,
                                                z
                                        ),
                                        fluidTypeValues[index]
                                );
                            }
                        }
                    }
                }
            }
        }

        SectionModelFacts modelFacts = modelResolver == null
                ? SectionModelFacts.unavailable()
                : SectionModelFacts.complete(
                        scratch.modelBlockIndices,
                        scratch.models,
                        modelFactCount
                );
        faces.setModelFacts(modelFacts);
        if (phaseRecording) {
            SectionMesherFlightRecorder.record(
                    key,
                    faces.faceCount(),
                    blockFaceSources,
                    fluidFaceSources,
                    classificationNanos,
                    classificationCpuNanos,
                    System.nanoTime() - surfaceEmissionStartNanos,
                    SectionMesherFlightRecorder.currentThreadCpuNanos() - surfaceEmissionStartCpuNanos,
                    System.nanoTime() - totalStartNanos
            );
        }
        return faces;
    }

    /** Thread-confined mutable staging; no reference escapes a build call. */
    private static final class BuildScratch {
        private final boolean[] blockRenderable = new boolean[BLOCKS_PER_SECTION];
        private final boolean[] fluidRenderable = new boolean[BLOCKS_PER_SECTION];
        private final int[] blockStateValues = new int[BLOCKS_PER_SECTION];
        private final int[] fluidBlockStateValues = new int[BLOCKS_PER_SECTION];
        private final int[] fluidTypeValues = new int[BLOCKS_PER_SECTION];
        private final int[] fluidValues = new int[BLOCKS_PER_SECTION];
        private final int[] fluidFlowXValues = new int[BLOCKS_PER_SECTION];
        private final int[] fluidFlowZValues = new int[BLOCKS_PER_SECTION];
        private final int[] mapColorValues = new int[BLOCKS_PER_SECTION];
        private final int[] blockTintLayer0Values = new int[BLOCKS_PER_SECTION];
        private final int[] blockTintLayer1Values = new int[BLOCKS_PER_SECTION];
        private final int[] blockTintLayer2Values = new int[BLOCKS_PER_SECTION];
        private final int[] blockTintLayer3Values = new int[BLOCKS_PER_SECTION];
        private final int[] fluidMapColorValues = new int[BLOCKS_PER_SECTION];
        private final int[] lightEmissionValues = new int[BLOCKS_PER_SECTION];
        private final int[] materialFlagValues = new int[BLOCKS_PER_SECTION];
        private final int[] shadeBrightnessValues = new int[BLOCKS_PER_SECTION];
        private final int[] modelBlockIndices = new int[BLOCKS_PER_SECTION];
        private final RtTextureCatalog.ModelQuads[] models =
                new RtTextureCatalog.ModelQuads[BLOCKS_PER_SECTION];
        private final SectionFaceStaging faceStaging = new SectionFaceStaging();
        private final SectionLightSampler lightSampler = new SectionLightSampler();
        private final int[] vertexLighting = new int[VanillaQuadLighting.VERTICES_PER_QUAD];
        private final int[] fluidCornerHeights = new int[4];
        private final int[] fluidFaceHeights = new int[4];
    }

    private static final class SectionLightSampler implements VanillaQuadLighting.PackedLightSampler {
        private int[] packedMapColors;
        private int[] lightEmissions;
        private int[] materialFlags;
        private int[] shadeBrightnesses;
        private SectionNeighborhood neighborhood;

        private void configure(
                int[] packedMapColors,
                int[] lightEmissions,
                int[] materialFlags,
                int[] shadeBrightnesses,
                SectionNeighborhood neighborhood
        ) {
            this.packedMapColors = Objects.requireNonNull(packedMapColors, "packedMapColors");
            this.lightEmissions = Objects.requireNonNull(lightEmissions, "lightEmissions");
            this.materialFlags = Objects.requireNonNull(materialFlags, "materialFlags");
            this.shadeBrightnesses = Objects.requireNonNull(shadeBrightnesses, "shadeBrightnesses");
            this.neighborhood = Objects.requireNonNull(neighborhood, "neighborhood");
        }

        @Override
        public long sample(int x, int y, int z) {
            if (insideSection(x, y, z)) {
                int index = linearIndex(x, y, z);
                return VanillaQuadLighting.packLightSample(
                        SectionVoxelSnapshot.packedLight(packedMapColors[index]),
                        lightEmissions[index],
                        shadeBrightnesses[index],
                        materialFlags[index]
                );
            }
            if (!neighborhood.hasLightSampleAtLocalCoordinate(x, y, z)) {
                return 0L;
            }
            return VanillaQuadLighting.packLightSample(
                    SectionVoxelSnapshot.packedLight(neighborhood.packedMapColorAtLocalCoordinate(x, y, z)),
                    neighborhood.lightEmissionAtLocalCoordinate(x, y, z),
                    neighborhood.shadeBrightnessAtLocalCoordinate(x, y, z),
                    neighborhood.lightMaterialFlagsAtLocalCoordinate(x, y, z)
            );
        }
    }

    private boolean isBakedModelBlock(
            int blockStateId,
            SectionKey sectionKey,
            int localX,
            int localY,
            int localZ
    ) {
        if (blockStateId == 0) {
            return false;
        }
        return bakedModelResolver.test(
                blockStateId,
                (sectionKey.x() << 4) + localX,
                (sectionKey.y() << 4) + localY,
                (sectionKey.z() << 4) + localZ
        );
    }

    @FunctionalInterface
    private interface PositionedModelResolver {
        RtTextureCatalog.ModelQuads resolve(int blockStateId, int worldX, int worldY, int worldZ);
    }

    @FunctionalInterface
    private interface PositionedBakedModelResolver {
        boolean test(int blockStateId, int worldX, int worldY, int worldZ);
    }

    private boolean shouldRenderBlockFace(
            int currentBlockStateId,
            int currentMaterialFlags,
            int[] blockStateValues,
            int[] materialFlagValues,
            SectionNeighborhood neighborhood,
            FaceDirection direction,
            int x,
            int y,
            int z
    ) {
        int neighborX = x + direction.stepX();
        int neighborY = y + direction.stepY();
        int neighborZ = z + direction.stepZ();
        if (insideSection(neighborX, neighborY, neighborZ)) {
            int neighborIndex = linearIndex(neighborX, neighborY, neighborZ);
            return shouldRenderFaceAgainstNeighbor(
                    currentBlockStateId,
                    currentMaterialFlags,
                    blockStateValues[neighborIndex],
                    materialFlagValues[neighborIndex],
                    direction
            );
        }

        if (!neighborhood.hasGeometrySampleAtLocalCoordinate(neighborX, neighborY, neighborZ)) {
            return true;
        }
        return shouldRenderFaceAgainstNeighbor(
                currentBlockStateId,
                currentMaterialFlags,
                neighborhood.blockStateIdAtLocalCoordinate(neighborX, neighborY, neighborZ),
                neighborhood.geometryMaterialFlagsAtLocalCoordinate(neighborX, neighborY, neighborZ),
                direction
        );
    }

    private static boolean shouldRenderFaceAgainstNeighbor(
            int currentBlockStateId,
            int currentMaterialFlags,
            int neighborBlockStateId,
            int neighborMaterialFlags,
            FaceDirection direction
    ) {
        if ((neighborMaterialFlags & SectionVoxelSnapshot.FLAG_AIR) != 0) {
            return true;
        }

        if (((currentMaterialFlags | neighborMaterialFlags) & SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN) != 0) {
            Boolean vanillaDecision = vanillaShouldRenderFace(currentBlockStateId, neighborBlockStateId, direction);
            if (vanillaDecision != null) {
                return vanillaDecision;
            }
        }

        if ((neighborMaterialFlags & SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS) == 0) {
            return true;
        }
        return false;
    }

    private static boolean isPureFluidBlock(
            int blockStateId,
            int fluidBlockStateId,
            int fluidAmount,
            int materialFlags
    ) {
        return fluidAmount > 0
                && fluidBlockStateId != 0
                && blockStateId == fluidBlockStateId
                && (materialFlags & SectionVoxelSnapshot.FLAG_LIQUID) != 0;
    }

    private boolean shouldRenderFluidFace(
            int currentBlockStateId,
            int currentFluidBlockStateId,
            int currentFluidTypeId,
            int currentFluidAmount,
            int[] currentFaceFluidHeights,
            int[] blockStateValues,
            int[] fluidBlockStateValues,
            int[] fluidTypeValues,
            int[] fluidValues,
            int[] materialFlagValues,
            SectionNeighborhood neighborhood,
            FluidOcclusionShapeResolver fluidOcclusionShapeResolver,
            FaceDirection direction,
            int x,
            int y,
            int z
    ) {
        int neighborX = x + direction.stepX();
        int neighborY = y + direction.stepY();
        int neighborZ = z + direction.stepZ();
        if (insideSection(neighborX, neighborY, neighborZ)) {
            int neighborIndex = linearIndex(neighborX, neighborY, neighborZ);
            return shouldRenderFluidFaceAgainstNeighbor(
                    currentBlockStateId,
                    currentFluidBlockStateId,
                    currentFluidTypeId,
                    currentFluidAmount,
                    currentFaceFluidHeights,
                    blockStateValues[neighborIndex],
                    fluidBlockStateValues[neighborIndex],
                    fluidTypeValues[neighborIndex],
                    fluidValues[neighborIndex],
                    materialFlagValues[neighborIndex],
                    fluidOcclusionShapeResolver,
                    direction
            );
        }

        if (!neighborhood.hasGeometrySampleAtLocalCoordinate(neighborX, neighborY, neighborZ)) {
            return true;
        }
        return shouldRenderFluidFaceAgainstNeighbor(
                currentBlockStateId,
                currentFluidBlockStateId,
                currentFluidTypeId,
                currentFluidAmount,
                currentFaceFluidHeights,
                neighborhood.blockStateIdAtLocalCoordinate(neighborX, neighborY, neighborZ),
                neighborhood.fluidBlockStateIdAtLocalCoordinate(neighborX, neighborY, neighborZ),
                neighborhood.fluidTypeIdAtLocalCoordinate(neighborX, neighborY, neighborZ),
                neighborhood.fluidAmountAtLocalCoordinate(neighborX, neighborY, neighborZ),
                neighborhood.geometryMaterialFlagsAtLocalCoordinate(neighborX, neighborY, neighborZ),
                fluidOcclusionShapeResolver,
                direction
        );
    }

    private static boolean shouldRenderFluidFaceAgainstNeighbor(
            int currentBlockStateId,
            int currentFluidBlockStateId,
            int currentFluidTypeId,
            int currentFluidAmount,
            int[] currentFaceFluidHeights,
            int neighborBlockStateId,
            int neighborFluidBlockStateId,
            int neighborFluidTypeId,
            int neighborFluidAmount,
            int neighborMaterialFlags,
            FluidOcclusionShapeResolver fluidOcclusionShapeResolver,
            FaceDirection direction
    ) {
        if (isSameFluidVolume(
                currentFluidBlockStateId,
                currentFluidTypeId,
                currentFluidAmount,
                neighborFluidBlockStateId,
                neighborFluidTypeId,
                neighborFluidAmount
        )) {
            return false;
        }
        if (direction != FaceDirection.POSITIVE_Y) {
            Boolean selfOccluded = vanillaFluidFaceOccludedBySelf(
                    currentBlockStateId,
                    direction,
                    fluidOcclusionShapeResolver
            );
            if (Boolean.TRUE.equals(selfOccluded)) {
                return false;
            }
        }
        Boolean neighborOccluded = vanillaFluidFaceOccludedByNeighbor(
                neighborBlockStateId,
                direction,
                fluidOcclusionHeight(direction, currentFaceFluidHeights),
                fluidOcclusionShapeResolver
        );
        if (neighborOccluded != null) {
            return !neighborOccluded;
        }
        if ((neighborMaterialFlags & SectionVoxelSnapshot.FLAG_AIR) != 0) {
            return true;
        }
        if ((neighborMaterialFlags & SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS) != 0) {
            return false;
        }
        return neighborBlockStateId == 0 || (neighborMaterialFlags & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) == 0;
    }

    private static Boolean vanillaFluidFaceOccludedBySelf(
            int blockStateId,
            FaceDirection direction,
            FluidOcclusionShapeResolver fluidOcclusionShapeResolver
    ) {
        return vanillaFluidFaceOccludedByState(blockStateId, opposite(direction), 1.0F, fluidOcclusionShapeResolver);
    }

    private static Boolean vanillaFluidFaceOccludedByNeighbor(
            int blockStateId,
            FaceDirection direction,
            float height,
            FluidOcclusionShapeResolver fluidOcclusionShapeResolver
    ) {
        return vanillaFluidFaceOccludedByState(blockStateId, direction, height, fluidOcclusionShapeResolver);
    }

    private static Boolean vanillaFluidFaceOccludedByState(
            int blockStateId,
            FaceDirection direction,
            float height,
            FluidOcclusionShapeResolver fluidOcclusionShapeResolver
    ) {
        try {
            VoxelShape occluder = fluidOcclusionShapeResolver.faceOcclusionShape(
                    blockStateId,
                    toMinecraftDirection(direction).getOpposite()
            );
            if (occluder == null) {
                return null;
            }
            Direction minecraftDirection = toMinecraftDirection(direction);
            if (occluder == Shapes.empty()) {
                return false;
            }
            if (occluder == Shapes.block()) {
                return minecraftDirection != Direction.UP || height == 1.0F;
            }
            VoxelShape fluidShape = Shapes.box(0.0D, 0.0D, 0.0D, 1.0D, height, 1.0D);
            return Shapes.blockOccludes(fluidShape, occluder, minecraftDirection);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static VoxelShape minecraftFluidOcclusionShape(int blockStateId, Direction faceDirection) {
        if (!minecraftFluidOcclusionShapesEnabled) {
            return null;
        }
        try {
            BlockState state = Block.stateById(blockStateId);
            return state == null ? null : state.getFaceOcclusionShape(faceDirection);
        } catch (RuntimeException | LinkageError ex) {
            minecraftFluidOcclusionShapesEnabled = false;
            return null;
        }
    }

    private static float fluidOcclusionHeight(FaceDirection direction, int[] faceHeights) {
        if (faceHeights == null || faceHeights.length != 4) {
            return VANILLA_MAX_FLUID_HEIGHT;
        }
        return switch (direction) {
            case NEGATIVE_Y -> VANILLA_MAX_FLUID_HEIGHT;
            case POSITIVE_Y -> packedFluidHeight(Math.min(
                    Math.min(faceHeights[0], faceHeights[1]),
                    Math.min(faceHeights[2], faceHeights[3])
            ));
            case NEGATIVE_X, POSITIVE_X, NEGATIVE_Z, POSITIVE_Z ->
                    packedFluidHeight(Math.max(faceHeights[2], faceHeights[3]));
        };
    }

    private static float packedFluidHeight(int packedHeight) {
        return Math.max(0.0F, Math.min(1.0F, packedHeight / (float) SectionFace.FLUID_HEIGHT_SCALE));
    }

    private static boolean isSameFluidVolume(
            int currentFluidBlockStateId,
            int currentFluidTypeId,
            int currentFluidAmount,
            int neighborFluidBlockStateId,
            int neighborFluidTypeId,
            int neighborFluidAmount
    ) {
        return currentFluidAmount > 0
                && neighborFluidAmount > 0
                && ((currentFluidTypeId > 0 && currentFluidTypeId == neighborFluidTypeId)
                || (currentFluidTypeId == 0
                && currentFluidBlockStateId != 0
                && currentFluidBlockStateId == neighborFluidBlockStateId));
    }

    private static void fluidCornerHeights(
            int[] fluidAmounts,
            int[] fluidBlockStates,
            int[] fluidTypes,
            int[] blockStates,
            int[] materialFlags,
            SectionNeighborhood neighborhood,
            int fluidBlockStateId,
            int fluidTypeId,
            int x,
            int y,
            int z,
            int[] out
    ) {
        if (out == null || out.length < 4) {
            throw new IllegalArgumentException("fluid corner height output must contain four entries");
        }
        out[0] = fluidCornerHeight(fluidAmounts, fluidBlockStates, fluidTypes, blockStates, materialFlags, neighborhood, fluidBlockStateId, fluidTypeId, x, y, z, -1, -1);
        out[1] = fluidCornerHeight(fluidAmounts, fluidBlockStates, fluidTypes, blockStates, materialFlags, neighborhood, fluidBlockStateId, fluidTypeId, x, y, z, 1, -1);
        out[2] = fluidCornerHeight(fluidAmounts, fluidBlockStates, fluidTypes, blockStates, materialFlags, neighborhood, fluidBlockStateId, fluidTypeId, x, y, z, 1, 1);
        out[3] = fluidCornerHeight(fluidAmounts, fluidBlockStates, fluidTypes, blockStates, materialFlags, neighborhood, fluidBlockStateId, fluidTypeId, x, y, z, -1, 1);
    }

    private static void fluidFaceHeights(FaceDirection direction, int[] cornerHeights, int[] out) {
        if (cornerHeights == null || cornerHeights.length != 4) {
            throw new IllegalArgumentException("fluid corner height table must contain four entries");
        }
        if (out == null || out.length < 4) {
            throw new IllegalArgumentException("fluid face height output must contain four entries");
        }
        int x0z0 = cornerHeights[0];
        int x1z0 = cornerHeights[1];
        int x1z1 = cornerHeights[2];
        int x0z1 = cornerHeights[3];
        switch (direction) {
            case NEGATIVE_X -> set4(out, 0, 0, x0z1, x0z0);
            case POSITIVE_X -> set4(out, 0, 0, x1z0, x1z1);
            case NEGATIVE_Y -> set4(out, 0, 0, 0, 0);
            case POSITIVE_Y -> set4(out, x0z1, x1z1, x1z0, x0z0);
            case NEGATIVE_Z -> set4(out, 0, 0, x0z0, x1z0);
            case POSITIVE_Z -> set4(out, 0, 0, x1z1, x0z1);
        }
    }

    private static void set4(int[] out, int a, int b, int c, int d) {
        out[0] = a;
        out[1] = b;
        out[2] = c;
        out[3] = d;
    }

    private static int fluidCornerHeight(
            int[] fluidAmounts,
            int[] fluidBlockStates,
            int[] fluidTypes,
            int[] blockStates,
            int[] materialFlags,
            SectionNeighborhood neighborhood,
            int fluidBlockStateId,
            int fluidTypeId,
            int x,
            int y,
            int z,
            int xSign,
            int zSign
    ) {
        float centerHeight = fluidSampleHeight(fluidAmounts, fluidBlockStates, fluidTypes, blockStates, materialFlags, neighborhood, fluidBlockStateId, fluidTypeId, x, y, z);
        float xSideHeight = fluidSampleHeight(
                fluidAmounts,
                fluidBlockStates,
                fluidTypes,
                blockStates,
                materialFlags,
                neighborhood,
                fluidBlockStateId,
                fluidTypeId,
                x + xSign,
                y,
                z
        );
        float zSideHeight = fluidSampleHeight(
                fluidAmounts,
                fluidBlockStates,
                fluidTypes,
                blockStates,
                materialFlags,
                neighborhood,
                fluidBlockStateId,
                fluidTypeId,
                x,
                y,
                z + zSign
        );
        if (xSideHeight >= 1.0F || zSideHeight >= 1.0F) {
            return SectionFace.FLUID_HEIGHT_SCALE;
        }

        float[] weightedHeight = new float[2];
        if (xSideHeight > 0.0F || zSideHeight > 0.0F) {
            float diagonalHeight = fluidSampleHeight(
                    fluidAmounts,
                    fluidBlockStates,
                    fluidTypes,
                    blockStates,
                    materialFlags,
                    neighborhood,
                    fluidBlockStateId,
                    fluidTypeId,
                    x + xSign,
                    y,
                    z + zSign
            );
            if (diagonalHeight >= 1.0F) {
                return SectionFace.FLUID_HEIGHT_SCALE;
            }
            addWeightedFluidHeight(weightedHeight, diagonalHeight);
        }
        addWeightedFluidHeight(weightedHeight, centerHeight);
        addWeightedFluidHeight(weightedHeight, xSideHeight);
        addWeightedFluidHeight(weightedHeight, zSideHeight);
        if (weightedHeight[1] <= 0.0F) {
            return 0;
        }
        return Math.round((weightedHeight[0] / weightedHeight[1]) * SectionFace.FLUID_HEIGHT_SCALE);
    }

    private static void addWeightedFluidHeight(float[] weightedHeight, float height) {
        if (height < 0.0F) {
            return;
        }
        if (height >= 0.8F) {
            weightedHeight[0] += height * 10.0F;
            weightedHeight[1] += 10.0F;
            return;
        }
        weightedHeight[0] += height;
        weightedHeight[1] += 1.0F;
    }

    private static float fluidSampleHeight(
            int[] fluidAmounts,
            int[] fluidBlockStates,
            int[] fluidTypes,
            int[] blockStates,
            int[] materialFlags,
            SectionNeighborhood neighborhood,
            int fluidBlockStateId,
            int fluidTypeId,
            int x,
            int y,
            int z
    ) {
        if (sameFluidAmountAt(fluidAmounts, fluidBlockStates, fluidTypes, neighborhood, fluidBlockStateId, fluidTypeId, x, y + 1, z) > 0) {
            return 1.0F;
        }
        int amount = sameFluidAmountAt(fluidAmounts, fluidBlockStates, fluidTypes, neighborhood, fluidBlockStateId, fluidTypeId, x, y, z);
        if (amount > 0) {
            return Math.max(0.0F, Math.min(1.0F, amount / 9.0F));
        }
        int sampleFlags = materialFlagsAt(blockStates, materialFlags, neighborhood, x, y, z);
        if (sampleFlags < 0) {
            return -1.0F;
        }
        return isSolidForFluidHeight(sampleFlags) ? -1.0F : 0.0F;
    }

    private static int sameFluidAmountAt(
            int[] fluidAmounts,
            int[] fluidBlockStates,
            int[] fluidTypes,
            SectionNeighborhood neighborhood,
            int fluidBlockStateId,
            int fluidTypeId,
            int x,
            int y,
            int z
    ) {
        if (insideSection(x, y, z)) {
            int index = linearIndex(x, y, z);
            return sameFluidType(fluidBlockStates[index], fluidTypes[index], fluidBlockStateId, fluidTypeId)
                    ? fluidAmounts[index]
                    : 0;
        }
        if (!neighborhood.hasGeometrySampleAtLocalCoordinate(x, y, z)) {
            return 0;
        }
        return sameFluidType(
                neighborhood.fluidBlockStateIdAtLocalCoordinate(x, y, z),
                neighborhood.fluidTypeIdAtLocalCoordinate(x, y, z),
                fluidBlockStateId,
                fluidTypeId
        )
                ? neighborhood.fluidAmountAtLocalCoordinate(x, y, z)
                : 0;
    }

    private static int materialFlagsAt(
            int[] blockStates,
            int[] materialFlags,
            SectionNeighborhood neighborhood,
            int x,
            int y,
            int z
    ) {
        if (insideSection(x, y, z)) {
            int index = linearIndex(x, y, z);
            if (blockStates[index] == 0
                    || (materialFlags[index] & SectionVoxelSnapshot.FLAG_AIR) != 0) {
                return SectionVoxelSnapshot.FLAG_AIR | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;
            }
            return materialFlags[index];
        }
        if (!neighborhood.hasGeometrySampleAtLocalCoordinate(x, y, z)) {
            return -1;
        }
        return neighborhood.geometryMaterialFlagsAtLocalCoordinate(x, y, z);
    }

    private static boolean isSolidForFluidHeight(int materialFlags) {
        if ((materialFlags & SectionVoxelSnapshot.FLAG_AIR) != 0) {
            return false;
        }
        return (materialFlags & SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID) != 0;
    }

    private static boolean sameFluidType(
            int sampleFluidBlockStateId,
            int sampleFluidTypeId,
            int targetFluidBlockStateId,
            int targetFluidTypeId
    ) {
        if (targetFluidTypeId > 0) {
            return sampleFluidTypeId == targetFluidTypeId;
        }
        return targetFluidBlockStateId != 0 && sampleFluidBlockStateId == targetFluidBlockStateId;
    }

    private static void vanillaVertexLighting(
            SectionLightSampler sampler,
            FaceDirection direction,
            int x,
            int y,
            int z,
            boolean applyDirectionalShade,
            int[] out
    ) {
        VanillaQuadLighting.fullCubeFacePacked(direction, x, y, z, sampler, applyDirectionalShade, out);
    }

    private static int mapColorWithExteriorLight(
            int sourcePackedMapColor,
            int[] sectionPackedMapColors,
            SectionNeighborhood neighborhood,
            FaceDirection direction,
            int x,
            int y,
            int z
    ) {
        int exteriorPackedLight = exteriorPackedLight(
                sourcePackedMapColor,
                sectionPackedMapColors,
                neighborhood,
                direction,
                x,
                y,
                z
        );
        return (sourcePackedMapColor & SectionVoxelSnapshot.MAP_COLOR_RGB_MASK)
                | (exteriorPackedLight << SectionVoxelSnapshot.PACKED_LIGHT_SHIFT);
    }

    private static int fluidFaceMapColorWithLight(
            int sourcePackedMapColor,
            int[] sectionPackedMapColors,
            SectionNeighborhood neighborhood,
            int x,
            int y,
            int z
    ) {
        int fluidPackedLight = fluidPackedLight(sourcePackedMapColor, sectionPackedMapColors, neighborhood, x, y, z);
        return (sourcePackedMapColor & SectionVoxelSnapshot.MAP_COLOR_RGB_MASK)
                | (fluidPackedLight << SectionVoxelSnapshot.PACKED_LIGHT_SHIFT);
    }

    private static int fluidPackedLight(
            int sourcePackedMapColor,
            int[] sectionPackedMapColors,
            SectionNeighborhood neighborhood,
            int x,
            int y,
            int z
    ) {
        /*
         * Vanilla FluidRenderer does not run block-model AO for liquid quads.
         * It samples LightCoordsUtil.max(pos, pos.above()) once and writes the
         * same packed light to every fluid vertex. Keeping that separate from
         * the block AO path prevents water/lava from inheriting stale exposed
         * block-corner shadows during digging or flowing updates.
         */
        int selfPackedLight = samplePackedLight(sectionPackedMapColors, neighborhood, x, y, z);
        int abovePackedLight = samplePackedLight(sectionPackedMapColors, neighborhood, x, y + 1, z);
        int fallback = SectionVoxelSnapshot.packedLight(sourcePackedMapColor);
        if (selfPackedLight < 0) {
            selfPackedLight = fallback;
        }
        if (abovePackedLight < 0) {
            abovePackedLight = fallback;
        }
        return maxPackedLight(selfPackedLight, abovePackedLight);
    }

    private static int exteriorPackedLight(
            int sourcePackedMapColor,
            int[] sectionPackedMapColors,
            SectionNeighborhood neighborhood,
            FaceDirection direction,
            int x,
            int y,
            int z
    ) {
        int neighborX = x + direction.stepX();
        int neighborY = y + direction.stepY();
        int neighborZ = z + direction.stepZ();
        int directPackedLight = samplePackedLight(sectionPackedMapColors, neighborhood, neighborX, neighborY, neighborZ);
        if (directPackedLight < 0) {
            /*
             * Missing neighbor sections are still a streaming boundary, not a
             * license to invent full daylight. Preserve the source packed light
             * until SceneDatabase can provide the real adjacent air/terrain
             * section, while fixing the common in-section case that made exposed
             * solid faces sample their own black interior light.
             */
            return SectionVoxelSnapshot.packedLight(sourcePackedMapColor);
        }

        /*
         * Minecraft's ModelBlockRenderer does not let one stale exterior voxel
         * decide a whole face: flat lighting samples the face-adjacent position,
         * while AO also consults the four side/corner positions around that face.
         * Block mutations can momentarily expose an air voxel whose section
         * snapshot still carries 0/0 light; taking the channel-wise maximum over
         * the same exterior plane keeps newly dug faces readable without
         * fabricating light across unloaded section boundaries.
         */
        int bestPackedLight = directPackedLight;
        for (FaceDirection sideDirection : FACE_DIRECTIONS) {
            if (!isPerpendicular(direction, sideDirection)) {
                continue;
            }
            int sidePackedLight = samplePackedLight(
                    sectionPackedMapColors,
                    neighborhood,
                    neighborX + sideDirection.stepX(),
                    neighborY + sideDirection.stepY(),
                    neighborZ + sideDirection.stepZ()
            );
            if (sidePackedLight >= 0) {
                bestPackedLight = maxPackedLight(bestPackedLight, sidePackedLight);
            }
        }
        return bestPackedLight;
    }

    private static int samplePackedLight(
            int[] sectionPackedMapColors,
            SectionNeighborhood neighborhood,
            int x,
            int y,
            int z
    ) {
        if (insideSection(x, y, z)) {
            return SectionVoxelSnapshot.packedLight(sectionPackedMapColors[linearIndex(x, y, z)]);
        }

        if (!neighborhood.hasLightSampleAtLocalCoordinate(x, y, z)) {
            return -1;
        }
        return SectionVoxelSnapshot.packedLight(neighborhood.packedMapColorAtLocalCoordinate(x, y, z));
    }

    private static boolean isPerpendicular(FaceDirection faceDirection, FaceDirection candidate) {
        int dot = faceDirection.stepX() * candidate.stepX()
                + faceDirection.stepY() * candidate.stepY()
                + faceDirection.stepZ() * candidate.stepZ();
        return dot == 0;
    }

    private static int maxPackedLight(int first, int second) {
        int sky = Math.max((first >>> 4) & 0x0F, (second >>> 4) & 0x0F);
        int block = Math.max(first & 0x0F, second & 0x0F);
        return (sky << 4) | block;
    }

    private static void repairVertexLightingFloorInPlace(int[] vertexLighting, int faceMapColor) {
        int packedLight = SectionVoxelSnapshot.packedLight(faceMapColor);
        int blockFloor = (packedLight & 0x0F) * 16;
        int skyFloor = ((packedLight >>> 4) & 0x0F) * 16;
        if ((blockFloor | skyFloor) == 0) {
            return;
        }
        for (int index = 0; index < vertexLighting.length; index++) {
            int packedVertex = vertexLighting[index];
            vertexLighting[index] = VanillaQuadLighting.packVertex(
                    Math.max(VanillaQuadLighting.smoothBlock(packedVertex), blockFloor),
                    Math.max(VanillaQuadLighting.smoothSky(packedVertex), skyFloor),
                    VanillaQuadLighting.shadeByte(packedVertex) / 255.0F
            );
        }
    }

    private static Boolean vanillaShouldRenderFace(
            int currentBlockStateId,
            int neighborBlockStateId,
            FaceDirection direction
    ) {
        if (!minecraftFluidOcclusionShapesEnabled) {
            return null;
        }
        try {
            BlockState current = Block.stateById(currentBlockStateId);
            BlockState neighbor = Block.stateById(neighborBlockStateId);
            if (current == null || neighbor == null) {
                return null;
            }
            return Block.shouldRenderFace(current, neighbor, toMinecraftDirection(direction));
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static boolean shouldUseFluidSideOverlay(
            int[] blockStateValues,
            SectionNeighborhood neighborhood,
            FaceDirection direction,
            int x,
            int y,
            int z
    ) {
        if (direction == FaceDirection.POSITIVE_Y || direction == FaceDirection.NEGATIVE_Y) {
            return false;
        }
        if (!minecraftFluidOcclusionShapesEnabled) {
            return false;
        }
        int neighborX = x + direction.stepX();
        int neighborY = y + direction.stepY();
        int neighborZ = z + direction.stepZ();
        int neighborBlockStateId;
        if (insideSection(neighborX, neighborY, neighborZ)) {
            neighborBlockStateId = blockStateValues[linearIndex(neighborX, neighborY, neighborZ)];
        } else {
            if (!neighborhood.hasGeometrySampleAtLocalCoordinate(neighborX, neighborY, neighborZ)) {
                return false;
            }
            neighborBlockStateId = neighborhood.blockStateIdAtLocalCoordinate(neighborX, neighborY, neighborZ);
        }
        try {
            BlockState neighborState = Block.stateById(neighborBlockStateId);
            if (neighborState == null) {
                return false;
            }
            Block neighborBlock = neighborState.getBlock();
            return neighborBlock instanceof HalfTransparentBlock || neighborBlock instanceof LeavesBlock;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static Direction toMinecraftDirection(FaceDirection direction) {
        return switch (direction) {
            case NEGATIVE_X -> Direction.WEST;
            case POSITIVE_X -> Direction.EAST;
            case NEGATIVE_Y -> Direction.DOWN;
            case POSITIVE_Y -> Direction.UP;
            case NEGATIVE_Z -> Direction.NORTH;
            case POSITIVE_Z -> Direction.SOUTH;
        };
    }

    private static FaceDirection opposite(FaceDirection direction) {
        return switch (direction) {
            case NEGATIVE_X -> FaceDirection.POSITIVE_X;
            case POSITIVE_X -> FaceDirection.NEGATIVE_X;
            case NEGATIVE_Y -> FaceDirection.POSITIVE_Y;
            case POSITIVE_Y -> FaceDirection.NEGATIVE_Y;
            case NEGATIVE_Z -> FaceDirection.POSITIVE_Z;
            case POSITIVE_Z -> FaceDirection.NEGATIVE_Z;
        };
    }

    private static boolean insideSection(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < SECTION_SIZE && y < SECTION_SIZE && z < SECTION_SIZE;
    }

    private static int linearIndex(int x, int y, int z) {
        return (y * SECTION_SIZE + z) * SECTION_SIZE + x;
    }

    @FunctionalInterface
    private interface VoxelIntAccessor {
        int at(int x, int y, int z);
    }

    @FunctionalInterface
    private interface VoxelTintLayerAccessor {
        int at(int x, int y, int z, int tintLayer);
    }

    @FunctionalInterface
    interface FluidOcclusionShapeResolver {
        VoxelShape faceOcclusionShape(int blockStateId, Direction faceDirection);
    }
}
