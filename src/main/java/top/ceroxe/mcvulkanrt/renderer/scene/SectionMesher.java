package top.ceroxe.mcvulkanrt.renderer.scene;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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

    private final VoxelMaterialClassifier classifier;

    public SectionMesher() {
        this(VoxelMaterialClassifier.DEFAULT_CONSERVATIVE);
    }

    public SectionMesher(VoxelMaterialClassifier classifier) {
        this.classifier = Objects.requireNonNull(classifier, "classifier");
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
        return buildFromAccessors(
                section.key(),
                section.paletteSize(),
                section.runCount(),
                section::blockStateIdAt,
                section::fluidBlockStateIdAt,
                section::fluidAmountAt,
                section::mapColorAt,
                section::lightEmissionAt,
                section::materialFlagsAt,
                normalizeNeighbors(section.key(), neighborSections)
        );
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
        return buildFromAccessors(
                section.key(),
                sourcePaletteSize,
                sourceRunCount,
                section::blockStateIdAt,
                section::fluidBlockStateIdAt,
                section::fluidAmountAt,
                section::mapColorAt,
                section::lightEmissionAt,
                section::materialFlagsAt,
                normalizeNeighbors(section.key(), neighborSections)
        );
    }

    private SectionGeometrySnapshot buildFromAccessors(
            SectionKey key,
            int sourcePaletteSize,
            int sourceRunCount,
            VoxelIntAccessor blockStates,
            VoxelIntAccessor fluidBlockStates,
            VoxelIntAccessor fluidAmounts,
            VoxelIntAccessor mapColors,
            VoxelIntAccessor lightEmissions,
            VoxelIntAccessor materialFlags,
            Map<FaceDirection, SectionVoxelSnapshot> neighborSections
    ) {
        boolean[] blockRenderable = new boolean[BLOCKS_PER_SECTION];
        boolean[] fluidRenderable = new boolean[BLOCKS_PER_SECTION];
        int[] blockStateValues = new int[BLOCKS_PER_SECTION];
        int[] fluidBlockStateValues = new int[BLOCKS_PER_SECTION];
        int[] fluidValues = new int[BLOCKS_PER_SECTION];
        int[] mapColorValues = new int[BLOCKS_PER_SECTION];
        int[] lightEmissionValues = new int[BLOCKS_PER_SECTION];
        int[] materialFlagValues = new int[BLOCKS_PER_SECTION];
        int renderableFaceSources = 0;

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
                    int fluidAmount = fluidAmounts.at(x, y, z);
                    int flags = materialFlags.at(x, y, z);
                    blockStateValues[index] = blockStateId;
                    fluidBlockStateValues[index] = fluidBlockStateId;
                    fluidValues[index] = fluidAmount;
                    mapColorValues[index] = mapColors.at(x, y, z);
                    lightEmissionValues[index] = lightEmissions.at(x, y, z);
                    materialFlagValues[index] = flags;
                    boolean pureFluidBlock = isPureFluidBlock(blockStateId, fluidBlockStateId, fluidAmount, flags);
                    boolean voxelBlockRenderable = !pureFluidBlock
                            && classifier.isRenderable(blockStateId, 0, flags)
                            && (flags & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) != 0;
                    boolean voxelFluidRenderable = fluidAmount > 0 && fluidBlockStateId != 0;
                    blockRenderable[index] = voxelBlockRenderable;
                    fluidRenderable[index] = voxelFluidRenderable;
                    if (voxelBlockRenderable) {
                        renderableFaceSources++;
                    }
                    if (voxelFluidRenderable) {
                        renderableFaceSources++;
                    }
                }
            }
        }

        List<SectionFace> faces = new ArrayList<>(Math.min(renderableFaceSources * FACE_DIRECTIONS.length, 4096));
        for (int y = 0; y < SECTION_SIZE; y++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                for (int x = 0; x < SECTION_SIZE; x++) {
                    int index = linearIndex(x, y, z);
                    int blockStateId = blockStateValues[index];
                    int fluidAmount = fluidValues[index];
                    int flags = materialFlagValues[index];
                    if (blockRenderable[index]) {
                        for (FaceDirection direction : FACE_DIRECTIONS) {
                            if (shouldRenderBlockFace(
                                    blockStateId,
                                    flags,
                                    blockStateValues,
                                    materialFlagValues,
                                    neighborSections,
                                    direction,
                                    x,
                                    y,
                                    z
                            )) {
                                faces.add(new SectionFace(
                                        x,
                                        y,
                                        z,
                                        direction,
                                        blockStateId,
                                        0,
                                        mapColorValues[index],
                                        lightEmissionValues[index],
                                        flags & ~SectionVoxelSnapshot.FLAG_LIQUID
                                ));
                            }
                        }
                    }

                    if (fluidRenderable[index]) {
                        int fluidBlockStateId = fluidBlockStateValues[index];
                        int fluidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                                | SectionVoxelSnapshot.FLAG_LIQUID
                                | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;
                        for (FaceDirection direction : FACE_DIRECTIONS) {
                            if (shouldRenderFluidFace(
                                    fluidBlockStateId,
                                    fluidAmount,
                                    blockStateValues,
                                    fluidBlockStateValues,
                                    fluidValues,
                                    materialFlagValues,
                                    neighborSections,
                                    direction,
                                    x,
                                    y,
                                    z
                            )) {
                                faces.add(new SectionFace(
                                        x,
                                        y,
                                        z,
                                        direction,
                                        fluidBlockStateId,
                                        fluidAmount,
                                        mapColorValues[index],
                                        lightEmissionValues[index],
                                        fluidFlags
                                ));
                            }
                        }
                    }
                }
            }
        }

        return new SectionGeometrySnapshot(key, faces, sourcePaletteSize, sourceRunCount);
    }

    private boolean shouldRenderBlockFace(
            int currentBlockStateId,
            int currentMaterialFlags,
            int[] blockStateValues,
            int[] materialFlagValues,
            Map<FaceDirection, SectionVoxelSnapshot> neighborSections,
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

        SectionVoxelSnapshot neighborSection = neighborSections.get(direction);
        if (neighborSection == null) {
            return true;
        }
        int wrappedX = wrapToSection(neighborX);
        int wrappedY = wrapToSection(neighborY);
        int wrappedZ = wrapToSection(neighborZ);
        return shouldRenderFaceAgainstNeighbor(
                currentBlockStateId,
                currentMaterialFlags,
                neighborSection.blockStateIdAt(wrappedX, wrappedY, wrappedZ),
                neighborSection.materialFlagsAt(wrappedX, wrappedY, wrappedZ),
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
            int currentFluidBlockStateId,
            int currentFluidAmount,
            int[] blockStateValues,
            int[] fluidBlockStateValues,
            int[] fluidValues,
            int[] materialFlagValues,
            Map<FaceDirection, SectionVoxelSnapshot> neighborSections,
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
                    currentFluidBlockStateId,
                    currentFluidAmount,
                    blockStateValues[neighborIndex],
                    fluidBlockStateValues[neighborIndex],
                    fluidValues[neighborIndex],
                    materialFlagValues[neighborIndex]
            );
        }

        SectionVoxelSnapshot neighborSection = neighborSections.get(direction);
        if (neighborSection == null) {
            return true;
        }
        int wrappedX = wrapToSection(neighborX);
        int wrappedY = wrapToSection(neighborY);
        int wrappedZ = wrapToSection(neighborZ);
        return shouldRenderFluidFaceAgainstNeighbor(
                currentFluidBlockStateId,
                currentFluidAmount,
                neighborSection.blockStateIdAt(wrappedX, wrappedY, wrappedZ),
                neighborSection.fluidBlockStateIdAt(wrappedX, wrappedY, wrappedZ),
                neighborSection.fluidAmountAt(wrappedX, wrappedY, wrappedZ),
                neighborSection.materialFlagsAt(wrappedX, wrappedY, wrappedZ)
        );
    }

    private static boolean shouldRenderFluidFaceAgainstNeighbor(
            int currentFluidBlockStateId,
            int currentFluidAmount,
            int neighborBlockStateId,
            int neighborFluidBlockStateId,
            int neighborFluidAmount,
            int neighborMaterialFlags
    ) {
        if (isSameFluidVolume(currentFluidBlockStateId, currentFluidAmount, neighborFluidBlockStateId, neighborFluidAmount)) {
            return false;
        }
        if ((neighborMaterialFlags & SectionVoxelSnapshot.FLAG_AIR) != 0) {
            return true;
        }
        if ((neighborMaterialFlags & SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS) != 0) {
            return false;
        }
        return neighborBlockStateId == 0 || (neighborMaterialFlags & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) == 0;
    }

    private static boolean isSameFluidVolume(
            int currentFluidBlockStateId,
            int currentFluidAmount,
            int neighborFluidBlockStateId,
            int neighborFluidAmount
    ) {
        return currentFluidAmount > 0
                && neighborFluidAmount > 0
                && currentFluidBlockStateId != 0
                && currentFluidBlockStateId == neighborFluidBlockStateId;
    }

    private static Boolean vanillaShouldRenderFace(
            int currentBlockStateId,
            int neighborBlockStateId,
            FaceDirection direction
    ) {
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

    private static Map<FaceDirection, SectionVoxelSnapshot> normalizeNeighbors(
            SectionKey key,
            Map<FaceDirection, SectionVoxelSnapshot> neighborSections
    ) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(neighborSections, "neighborSections");
        if (neighborSections.isEmpty()) {
            return Map.of();
        }

        EnumMap<FaceDirection, SectionVoxelSnapshot> normalized = new EnumMap<>(FaceDirection.class);
        for (Map.Entry<FaceDirection, SectionVoxelSnapshot> entry : neighborSections.entrySet()) {
            FaceDirection direction = Objects.requireNonNull(entry.getKey(), "neighbor direction");
            SectionVoxelSnapshot snapshot = Objects.requireNonNull(entry.getValue(), "neighbor snapshot");
            SectionKey expectedKey = neighborKey(key, direction);
            if (!snapshot.key().equals(expectedKey)) {
                throw new IllegalArgumentException(
                        "neighbor snapshot key mismatch for "
                                + direction
                                + ": expected "
                                + expectedKey
                                + ", got "
                                + snapshot.key()
                );
            }
            normalized.put(direction, snapshot);
        }
        return Map.copyOf(normalized);
    }

    private static boolean insideSection(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < SECTION_SIZE && y < SECTION_SIZE && z < SECTION_SIZE;
    }

    private static int wrapToSection(int coordinate) {
        if (coordinate < 0) {
            return SECTION_SIZE - 1;
        }
        if (coordinate >= SECTION_SIZE) {
            return 0;
        }
        return coordinate;
    }

    private static SectionKey neighborKey(SectionKey key, FaceDirection direction) {
        return new SectionKey(
                key.x() + direction.stepX(),
                key.y() + direction.stepY(),
                key.z() + direction.stepZ()
        );
    }

    private static int linearIndex(int x, int y, int z) {
        return (y * SECTION_SIZE + z) * SECTION_SIZE + x;
    }

    @FunctionalInterface
    private interface VoxelIntAccessor {
        int at(int x, int y, int z);
    }
}
