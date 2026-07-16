package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Arrays;
import java.util.Objects;

/**
 * 一个 16x16x16 chunk section 的 renderer-owned 体素材料快照。
 *
 * <p>快照只保存 primitive material facts。它不是最终 RT 几何格式，但已经是
 * Vulkan BLAS 构建前必须拥有的稳定输入：不引用 Minecraft 对象，不会被世界线程继续修改。</p>
 */
public record SectionVoxelSnapshot(
        SectionKey key,
        int[] blockStateIds,
        int[] fluidBlockStateIds,
        int[] fluidTypeIds,
        byte[] fluidAmounts,
        byte[] fluidFlowX,
        byte[] fluidFlowZ,
        int[] mapColors,
        int[] blockTintLayer0Colors,
        int[] blockTintLayer1Colors,
        int[] blockTintLayer2Colors,
        int[] blockTintLayer3Colors,
        int[] fluidMapColors,
        byte[] lightEmissions,
        byte[] materialFlags,
        byte[] shadeBrightnesses,
        boolean hasOnlyAir,
        boolean hasFluid,
        SectionBoundarySnapshot capturedBoundary
) {
    public static final int SECTION_SIZE = 16;
    public static final int BLOCKS_PER_SECTION = SECTION_SIZE * SECTION_SIZE * SECTION_SIZE;
    public static final int NO_MAP_COLOR = 0;
    public static final int FLAG_RENDER_SHAPE_VISIBLE = 1;
    public static final int FLAG_AIR = 1 << 1;
    public static final int FLAG_LIQUID = 1 << 2;
    public static final int FLAG_OCCLUDES_NEIGHBORS = 1 << 3;
    public static final int FLAG_VANILLA_OCCLUSION_KNOWN = 1 << 4;
    public static final int FLAG_VANILLA_LIGHT_KNOWN = 1 << 5;
    public static final int FLAG_VANILLA_AO_TRANSLUCENT = 1 << 6;
    public static final int FLAG_FLUID_HEIGHT_SOLID = 1 << 7;
    public static final int MAP_COLOR_RGB_MASK = 0x00FF_FFFF;
    public static final int PACKED_LIGHT_SHIFT = 24;
    public static final int PACKED_LIGHT_MASK = 0xFF00_0000;
    public static final int NO_BLOCK_TINT_LAYER_COLOR = -1;
    public static final int CAPTURED_BLOCK_TINT_LAYER_COUNT = 4;

    public SectionVoxelSnapshot {
        key = Objects.requireNonNull(key, "key");
        blockStateIds = copyIntArray(blockStateIds, "blockStateIds");
        fluidBlockStateIds = copyIntArray(fluidBlockStateIds, "fluidBlockStateIds");
        fluidTypeIds = copyIntArray(fluidTypeIds, "fluidTypeIds");
        fluidAmounts = copyByteArray(fluidAmounts, "fluidAmounts");
        fluidFlowX = copyByteArray(fluidFlowX, "fluidFlowX");
        fluidFlowZ = copyByteArray(fluidFlowZ, "fluidFlowZ");
        mapColors = copyIntArray(mapColors, "mapColors");
        blockTintLayer0Colors = copyBlockTintLayerArray(blockTintLayer0Colors, "blockTintLayer0Colors");
        blockTintLayer1Colors = copyBlockTintLayerArray(blockTintLayer1Colors, "blockTintLayer1Colors");
        blockTintLayer2Colors = copyBlockTintLayerArray(blockTintLayer2Colors, "blockTintLayer2Colors");
        blockTintLayer3Colors = copyBlockTintLayerArray(blockTintLayer3Colors, "blockTintLayer3Colors");
        fluidMapColors = copyIntArray(fluidMapColors, "fluidMapColors");
        lightEmissions = copyByteArray(lightEmissions, "lightEmissions");
        materialFlags = copyByteArray(materialFlags, "materialFlags");
        shadeBrightnesses = copyByteArray(shadeBrightnesses, "shadeBrightnesses");
    }

    public SectionVoxelSnapshot(
            SectionKey key,
            int[] blockStateIds,
            int[] fluidBlockStateIds,
            int[] fluidTypeIds,
            byte[] fluidAmounts,
            byte[] fluidFlowX,
            byte[] fluidFlowZ,
            int[] mapColors,
            int[] blockTintLayer0Colors,
            int[] blockTintLayer1Colors,
            int[] blockTintLayer2Colors,
            int[] blockTintLayer3Colors,
            int[] fluidMapColors,
            byte[] lightEmissions,
            byte[] materialFlags,
            byte[] shadeBrightnesses,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        this(
                key,
                blockStateIds,
                fluidBlockStateIds,
                fluidTypeIds,
                fluidAmounts,
                fluidFlowX,
                fluidFlowZ,
                mapColors,
                blockTintLayer0Colors,
                blockTintLayer1Colors,
                blockTintLayer2Colors,
                blockTintLayer3Colors,
                fluidMapColors,
                lightEmissions,
                materialFlags,
                shadeBrightnesses,
                hasOnlyAir,
                hasFluid,
                null
        );
    }

    public SectionVoxelSnapshot(
            SectionKey key,
            int[] blockStateIds,
            int[] fluidBlockStateIds,
            byte[] fluidAmounts,
            int[] mapColors,
            int[] fluidMapColors,
            byte[] lightEmissions,
            byte[] materialFlags,
            byte[] shadeBrightnesses,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        this(
                key,
                blockStateIds,
                fluidBlockStateIds,
                defaultFluidTypeIds(fluidBlockStateIds, fluidAmounts),
                fluidAmounts,
                defaultFluidFlow(),
                defaultFluidFlow(),
                mapColors,
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                fluidMapColors,
                lightEmissions,
                materialFlags,
                shadeBrightnesses,
                hasOnlyAir,
                hasFluid
        );
    }

    public SectionVoxelSnapshot(
            SectionKey key,
            int[] blockStateIds,
            int[] fluidBlockStateIds,
            int[] fluidTypeIds,
            byte[] fluidAmounts,
            int[] mapColors,
            int[] fluidMapColors,
            byte[] lightEmissions,
            byte[] materialFlags,
            byte[] shadeBrightnesses,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        this(
                key,
                blockStateIds,
                fluidBlockStateIds,
                fluidTypeIds,
                fluidAmounts,
                defaultFluidFlow(),
                defaultFluidFlow(),
                mapColors,
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                fluidMapColors,
                lightEmissions,
                materialFlags,
                shadeBrightnesses,
                hasOnlyAir,
                hasFluid
        );
    }

    public SectionVoxelSnapshot(
            SectionKey key,
            int[] blockStateIds,
            int[] fluidBlockStateIds,
            byte[] fluidAmounts,
            int[] mapColors,
            byte[] lightEmissions,
            byte[] materialFlags,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        this(
                key,
                blockStateIds,
                fluidBlockStateIds,
                defaultFluidTypeIds(fluidBlockStateIds, fluidAmounts),
                fluidAmounts,
                defaultFluidFlow(),
                defaultFluidFlow(),
                mapColors,
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultFluidMapColors(mapColors, fluidAmounts),
                lightEmissions,
                materialFlags,
                defaultShadeBrightnesses(blockStateIds, fluidAmounts),
                hasOnlyAir,
                hasFluid
        );
    }

    public SectionVoxelSnapshot(
            SectionKey key,
            int[] blockStateIds,
            byte[] fluidAmounts,
            int[] mapColors,
            byte[] lightEmissions,
            byte[] materialFlags,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        this(
                key,
                blockStateIds,
                defaultFluidBlockStateIds(blockStateIds, fluidAmounts),
                defaultFluidTypeIds(defaultFluidBlockStateIds(blockStateIds, fluidAmounts), fluidAmounts),
                fluidAmounts,
                defaultFluidFlow(),
                defaultFluidFlow(),
                mapColors,
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultFluidMapColors(mapColors, fluidAmounts),
                lightEmissions,
                materialFlags,
                defaultShadeBrightnesses(blockStateIds, fluidAmounts),
                hasOnlyAir,
                hasFluid
        );
    }

    public SectionVoxelSnapshot(
            SectionKey key,
            int[] blockStateIds,
            byte[] fluidAmounts,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        this(
                key,
                blockStateIds,
                defaultFluidBlockStateIds(blockStateIds, fluidAmounts),
                defaultFluidTypeIds(defaultFluidBlockStateIds(blockStateIds, fluidAmounts), fluidAmounts),
                fluidAmounts,
                defaultFluidFlow(),
                defaultFluidFlow(),
                defaultMapColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultBlockTintLayerColors(),
                defaultMapColors(),
                defaultLightEmissions(),
                defaultMaterialFlags(blockStateIds, fluidAmounts),
                defaultShadeBrightnesses(blockStateIds, fluidAmounts),
                hasOnlyAir,
                hasFluid
        );
    }

    public static int localBlockIndex(int x, int y, int z) {
        if ((x | y | z) < 0 || x >= SECTION_SIZE || y >= SECTION_SIZE || z >= SECTION_SIZE) {
            throw new IndexOutOfBoundsException("local block coordinate outside 16x16x16 section: ("
                    + x + ", " + y + ", " + z + ")");
        }
        return (y * SECTION_SIZE + z) * SECTION_SIZE + x;
    }

    /**
     * Counts the primitive-array payload retained by this immutable snapshot.
     * JVM object and array headers are intentionally excluded because their size
     * depends on the selected VM layout; the returned value is exact for voxel data.
     */
    public long primitivePayloadBytes() {
        long integerElements = (long) blockStateIds.length
                + fluidBlockStateIds.length
                + fluidTypeIds.length
                + mapColors.length
                + blockTintLayer0Colors.length
                + blockTintLayer1Colors.length
                + blockTintLayer2Colors.length
                + blockTintLayer3Colors.length
                + fluidMapColors.length;
        long byteElements = (long) fluidAmounts.length
                + fluidFlowX.length
                + fluidFlowZ.length
                + lightEmissions.length
                + materialFlags.length
                + shadeBrightnesses.length;
        return integerElements * Integer.BYTES
                + byteElements
                + (capturedBoundary == null ? 0L : capturedBoundary.estimatedRetainedBytes());
    }

    public static int packMapColorAndLight(int mapColor, int skyLight, int blockLight) {
        return (mapColor & MAP_COLOR_RGB_MASK)
                | (clampLightNibble(skyLight) << 28)
                | (clampLightNibble(blockLight) << PACKED_LIGHT_SHIFT);
    }

    public static int mapColorRgb(int packedMapColorAndLight) {
        return packedMapColorAndLight & MAP_COLOR_RGB_MASK;
    }

    public static int packedLight(int packedMapColorAndLight) {
        return (packedMapColorAndLight >>> PACKED_LIGHT_SHIFT) & 0xFF;
    }

    public static int replaceMapColorRgb(int packedMapColorAndLight, int mapColorRgb) {
        return (packedMapColorAndLight & PACKED_LIGHT_MASK)
                | (mapColorRgb & MAP_COLOR_RGB_MASK);
    }

    public static int packMapColorWithPackedLight(int mapColorRgb, int packedLight) {
        return (mapColorRgb & MAP_COLOR_RGB_MASK)
                | ((packedLight & 0xFF) << PACKED_LIGHT_SHIFT);
    }

    public int blockStateIdAt(int x, int y, int z) {
        return blockStateIdAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int fluidAmountAt(int x, int y, int z) {
        return fluidAmountAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int fluidBlockStateIdAt(int x, int y, int z) {
        return fluidBlockStateIdAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int fluidTypeIdAt(int x, int y, int z) {
        return fluidTypeIdAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int fluidFlowXAt(int x, int y, int z) {
        return fluidFlowXAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int fluidFlowZAt(int x, int y, int z) {
        return fluidFlowZAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int mapColorAt(int x, int y, int z) {
        return mapColorAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int fluidMapColorAt(int x, int y, int z) {
        return fluidMapColorAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int blockTintLayerColorAt(int x, int y, int z, int tintLayer) {
        return blockTintLayerColorAtLinearIndex(localBlockIndex(x, y, z), tintLayer);
    }

    public int lightEmissionAt(int x, int y, int z) {
        return lightEmissionAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int materialFlagsAt(int x, int y, int z) {
        return materialFlagsAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int shadeBrightnessAt(int x, int y, int z) {
        return shadeBrightnessAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int blockStateIdAtLinearIndex(int index) {
        checkLinearIndex(index);
        return intValueAt(blockStateIds, index);
    }

    public int fluidAmountAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(byteValueAt(fluidAmounts, index));
    }

    public int fluidBlockStateIdAtLinearIndex(int index) {
        checkLinearIndex(index);
        return intValueAt(fluidBlockStateIds, index);
    }

    public int fluidTypeIdAtLinearIndex(int index) {
        checkLinearIndex(index);
        return intValueAt(fluidTypeIds, index);
    }

    public int fluidFlowXAtLinearIndex(int index) {
        checkLinearIndex(index);
        return byteValueAt(fluidFlowX, index);
    }

    public int fluidFlowZAtLinearIndex(int index) {
        checkLinearIndex(index);
        return byteValueAt(fluidFlowZ, index);
    }

    public int mapColorAtLinearIndex(int index) {
        checkLinearIndex(index);
        return intValueAt(mapColors, index);
    }

    public int fluidMapColorAtLinearIndex(int index) {
        checkLinearIndex(index);
        return intValueAt(fluidMapColors, index);
    }

    public int blockTintLayerColorAtLinearIndex(int index, int tintLayer) {
        checkLinearIndex(index);
        return switch (tintLayer) {
            case 0 -> intValueAt(blockTintLayer0Colors, index);
            case 1 -> intValueAt(blockTintLayer1Colors, index);
            case 2 -> intValueAt(blockTintLayer2Colors, index);
            case 3 -> intValueAt(blockTintLayer3Colors, index);
            default -> NO_BLOCK_TINT_LAYER_COLOR;
        };
    }

    public int lightEmissionAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(byteValueAt(lightEmissions, index));
    }

    public int materialFlagsAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(byteValueAt(materialFlags, index));
    }

    public int shadeBrightnessAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(byteValueAt(shadeBrightnesses, index));
    }

    public boolean visibleRenderShapeAtLinearIndex(int index) {
        return (materialFlagsAtLinearIndex(index) & FLAG_RENDER_SHAPE_VISIBLE) != 0;
    }

    public boolean hasSameVoxelContent(SectionVoxelSnapshot other) {
        return hasSameCenterVoxelContent(other) && sameCapturedBoundary(other);
    }

    /** Exact center payload equality, deliberately excluding the compiled-region halo. */
    public boolean hasSameCenterVoxelContent(SectionVoxelSnapshot other) {
        if (other == null) {
            return false;
        }
        return hasOnlyAir == other.hasOnlyAir
                && hasFluid == other.hasFluid
                && logicalIntArrayEquals(blockStateIds, other.blockStateIds)
                && logicalIntArrayEquals(fluidBlockStateIds, other.fluidBlockStateIds)
                && logicalIntArrayEquals(fluidTypeIds, other.fluidTypeIds)
                && logicalByteArrayEquals(fluidAmounts, other.fluidAmounts)
                && logicalByteArrayEquals(fluidFlowX, other.fluidFlowX)
                && logicalByteArrayEquals(fluidFlowZ, other.fluidFlowZ)
                && logicalIntArrayEquals(mapColors, other.mapColors)
                && logicalIntArrayEquals(blockTintLayer0Colors, other.blockTintLayer0Colors)
                && logicalIntArrayEquals(blockTintLayer1Colors, other.blockTintLayer1Colors)
                && logicalIntArrayEquals(blockTintLayer2Colors, other.blockTintLayer2Colors)
                && logicalIntArrayEquals(blockTintLayer3Colors, other.blockTintLayer3Colors)
                && logicalIntArrayEquals(fluidMapColors, other.fluidMapColors)
                && logicalByteArrayEquals(lightEmissions, other.lightEmissions)
                && logicalByteArrayEquals(materialFlags, other.materialFlags)
                && logicalByteArrayEquals(shadeBrightnesses, other.shadeBrightnesses);
    }

    public boolean hasSameGeometryContent(SectionVoxelSnapshot other) {
        return hasSameCenterGeometryContent(other) && sameCapturedBoundary(other);
    }

    private boolean hasSameCenterGeometryContent(SectionVoxelSnapshot other) {
        if (other == null) {
            return false;
        }
        return hasOnlyAir == other.hasOnlyAir
                && hasFluid == other.hasFluid
                && logicalIntArrayEquals(blockStateIds, other.blockStateIds)
                && logicalIntArrayEquals(fluidBlockStateIds, other.fluidBlockStateIds)
                && logicalIntArrayEquals(fluidTypeIds, other.fluidTypeIds)
                && logicalByteArrayEquals(fluidAmounts, other.fluidAmounts)
                && logicalByteArrayEquals(fluidFlowX, other.fluidFlowX)
                && logicalByteArrayEquals(fluidFlowZ, other.fluidFlowZ)
                && logicalByteArrayEquals(materialFlags, other.materialFlags);
    }

    public SectionVoxelSnapshot withCapturedBoundary(SectionBoundarySnapshot boundary) {
        if (capturedBoundary == boundary) {
            return this;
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
                blockTintLayer0Colors,
                blockTintLayer1Colors,
                blockTintLayer2Colors,
                blockTintLayer3Colors,
                fluidMapColors,
                lightEmissions,
                materialFlags,
                shadeBrightnesses,
                hasOnlyAir,
                hasFluid,
                boundary
        );
    }

    private boolean sameCapturedBoundary(SectionVoxelSnapshot other) {
        if (other == null) {
            return false;
        }
        if (capturedBoundary == null || other.capturedBoundary == null) {
            return capturedBoundary == other.capturedBoundary;
        }
        return capturedBoundary.hasSameContent(other.capturedBoundary);
    }

    public long estimatedRetainedBytes() {
        return Integer.BYTES * (long) (
                blockStateIds.length
                        + fluidBlockStateIds.length
                        + fluidTypeIds.length
                        + mapColors.length
                        + blockTintLayer0Colors.length
                        + blockTintLayer1Colors.length
                        + blockTintLayer2Colors.length
                        + blockTintLayer3Colors.length
                        + fluidMapColors.length
        ) + fluidAmounts.length
                + fluidFlowX.length
                + fluidFlowZ.length
                + lightEmissions.length
                + materialFlags.length
                + shadeBrightnesses.length
                + (capturedBoundary == null ? 0L : capturedBoundary.estimatedRetainedBytes());
    }

    @Override
    public int[] blockStateIds() {
        return expandedIntArray(blockStateIds);
    }

    @Override
    public int[] fluidBlockStateIds() {
        return expandedIntArray(fluidBlockStateIds);
    }

    @Override
    public int[] fluidTypeIds() {
        return expandedIntArray(fluidTypeIds);
    }

    @Override
    public byte[] fluidAmounts() {
        return expandedByteArray(fluidAmounts);
    }

    @Override
    public byte[] fluidFlowX() {
        return expandedByteArray(fluidFlowX);
    }

    @Override
    public byte[] fluidFlowZ() {
        return expandedByteArray(fluidFlowZ);
    }

    @Override
    public int[] mapColors() {
        return expandedIntArray(mapColors);
    }

    @Override
    public int[] blockTintLayer0Colors() {
        return expandedIntArray(blockTintLayer0Colors);
    }

    @Override
    public int[] blockTintLayer1Colors() {
        return expandedIntArray(blockTintLayer1Colors);
    }

    @Override
    public int[] blockTintLayer2Colors() {
        return expandedIntArray(blockTintLayer2Colors);
    }

    @Override
    public int[] blockTintLayer3Colors() {
        return expandedIntArray(blockTintLayer3Colors);
    }

    @Override
    public int[] fluidMapColors() {
        return expandedIntArray(fluidMapColors);
    }

    @Override
    public byte[] lightEmissions() {
        return expandedByteArray(lightEmissions);
    }

    @Override
    public byte[] materialFlags() {
        return expandedByteArray(materialFlags);
    }

    @Override
    public byte[] shadeBrightnesses() {
        return expandedByteArray(shadeBrightnesses);
    }

    private static int[] copyIntArray(int[] source, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != 1 && source.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException(name + " length must be 1 or " + BLOCKS_PER_SECTION
                    + ", got " + source.length);
        }
        return source.length == 1 ? Arrays.copyOf(source, 1) : compressedCopy(source);
    }

    private static int[] copyBlockTintLayerArray(int[] source, String name) {
        int[] copy = copyIntArray(source, name);
        for (int index = 0; index < copy.length; index++) {
            int color = copy[index];
            if (color != NO_BLOCK_TINT_LAYER_COLOR) {
                copy[index] = color & MAP_COLOR_RGB_MASK;
            }
        }
        return copy;
    }

    private static byte[] copyByteArray(byte[] source, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != 1 && source.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException(name + " length must be 1 or " + BLOCKS_PER_SECTION
                    + ", got " + source.length);
        }
        return source.length == 1 ? Arrays.copyOf(source, 1) : compressedCopy(source);
    }

    private static int[] compressedCopy(int[] source) {
        int first = source[0];
        for (int index = 1; index < source.length; index++) {
            if (source[index] != first) {
                return Arrays.copyOf(source, source.length);
            }
        }
        return new int[]{first};
    }

    private static byte[] compressedCopy(byte[] source) {
        byte first = source[0];
        for (int index = 1; index < source.length; index++) {
            if (source[index] != first) {
                return Arrays.copyOf(source, source.length);
            }
        }
        return new byte[]{first};
    }

    private static int intValueAt(int[] values, int index) {
        return values.length == 1 ? values[0] : values[index];
    }

    private static byte byteValueAt(byte[] values, int index) {
        return values.length == 1 ? values[0] : values[index];
    }

    private static int[] expandedIntArray(int[] values) {
        if (values.length != 1) {
            return Arrays.copyOf(values, values.length);
        }
        int[] expanded = new int[BLOCKS_PER_SECTION];
        Arrays.fill(expanded, values[0]);
        return expanded;
    }

    private static byte[] expandedByteArray(byte[] values) {
        if (values.length != 1) {
            return Arrays.copyOf(values, values.length);
        }
        byte[] expanded = new byte[BLOCKS_PER_SECTION];
        Arrays.fill(expanded, values[0]);
        return expanded;
    }

    private static boolean logicalIntArrayEquals(int[] left, int[] right) {
        if (left.length == 1 && right.length == 1) {
            return left[0] == right[0];
        }
        for (int index = 0; index < BLOCKS_PER_SECTION; index++) {
            if (intValueAt(left, index) != intValueAt(right, index)) {
                return false;
            }
        }
        return true;
    }

    private static boolean logicalByteArrayEquals(byte[] left, byte[] right) {
        if (left.length == 1 && right.length == 1) {
            return left[0] == right[0];
        }
        for (int index = 0; index < BLOCKS_PER_SECTION; index++) {
            if (byteValueAt(left, index) != byteValueAt(right, index)) {
                return false;
            }
        }
        return true;
    }

    private static int[] defaultMapColors() {
        return new int[BLOCKS_PER_SECTION];
    }

    public static int[] defaultBlockTintLayerColors() {
        int[] colors = new int[BLOCKS_PER_SECTION];
        Arrays.fill(colors, NO_BLOCK_TINT_LAYER_COLOR);
        return colors;
    }

    private static byte[] defaultFluidFlow() {
        return new byte[BLOCKS_PER_SECTION];
    }

    private static int[] defaultFluidMapColors(int[] mapColors, byte[] fluidAmounts) {
        Objects.requireNonNull(mapColors, "mapColors");
        Objects.requireNonNull(fluidAmounts, "fluidAmounts");
        if (mapColors.length != BLOCKS_PER_SECTION || fluidAmounts.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("legacy fluid map color defaults require full section arrays");
        }
        int[] fluidMapColors = new int[BLOCKS_PER_SECTION];
        for (int index = 0; index < BLOCKS_PER_SECTION; index++) {
            if (Byte.toUnsignedInt(fluidAmounts[index]) > 0) {
                fluidMapColors[index] = mapColors[index];
            }
        }
        return fluidMapColors;
    }

    private static byte[] defaultLightEmissions() {
        return new byte[BLOCKS_PER_SECTION];
    }

    private static byte[] defaultShadeBrightnesses(int[] blockStateIds, byte[] fluidAmounts) {
        Objects.requireNonNull(blockStateIds, "blockStateIds");
        Objects.requireNonNull(fluidAmounts, "fluidAmounts");
        if (blockStateIds.length != BLOCKS_PER_SECTION || fluidAmounts.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("legacy shade defaults require full section arrays");
        }
        byte[] shadeBrightnesses = new byte[BLOCKS_PER_SECTION];
        Arrays.fill(shadeBrightnesses, (byte) 255);
        return shadeBrightnesses;
    }

    private static int[] defaultFluidBlockStateIds(int[] blockStateIds, byte[] fluidAmounts) {
        Objects.requireNonNull(blockStateIds, "blockStateIds");
        Objects.requireNonNull(fluidAmounts, "fluidAmounts");
        if (blockStateIds.length != BLOCKS_PER_SECTION || fluidAmounts.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("legacy fluid defaults require full section arrays");
        }
        int[] fluidBlockStateIds = new int[BLOCKS_PER_SECTION];
        for (int index = 0; index < BLOCKS_PER_SECTION; index++) {
            if (Byte.toUnsignedInt(fluidAmounts[index]) > 0) {
                fluidBlockStateIds[index] = blockStateIds[index];
            }
        }
        return fluidBlockStateIds;
    }

    private static int[] defaultFluidTypeIds(int[] fluidBlockStateIds, byte[] fluidAmounts) {
        Objects.requireNonNull(fluidBlockStateIds, "fluidBlockStateIds");
        Objects.requireNonNull(fluidAmounts, "fluidAmounts");
        if (fluidBlockStateIds.length != BLOCKS_PER_SECTION || fluidAmounts.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("legacy fluid type defaults require full section arrays");
        }
        int[] fluidTypeIds = new int[BLOCKS_PER_SECTION];
        for (int index = 0; index < BLOCKS_PER_SECTION; index++) {
            if (Byte.toUnsignedInt(fluidAmounts[index]) > 0) {
                fluidTypeIds[index] = fluidBlockStateIds[index];
            }
        }
        return fluidTypeIds;
    }

    private static byte[] defaultMaterialFlags(int[] blockStateIds, byte[] fluidAmounts) {
        Objects.requireNonNull(blockStateIds, "blockStateIds");
        Objects.requireNonNull(fluidAmounts, "fluidAmounts");
        if (blockStateIds.length != BLOCKS_PER_SECTION || fluidAmounts.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("legacy material defaults require full section arrays");
        }
        byte[] flags = new byte[BLOCKS_PER_SECTION];
        for (int index = 0; index < BLOCKS_PER_SECTION; index++) {
            int fluidAmount = Byte.toUnsignedInt(fluidAmounts[index]);
            if (blockStateIds[index] != 0) {
                int materialFlags = FLAG_RENDER_SHAPE_VISIBLE | FLAG_OCCLUDES_NEIGHBORS | FLAG_FLUID_HEIGHT_SOLID;
                if (fluidAmount > 0) {
                    materialFlags |= FLAG_LIQUID;
                }
                if ((materialFlags & FLAG_OCCLUDES_NEIGHBORS) == 0 || (materialFlags & FLAG_LIQUID) != 0) {
                    materialFlags |= FLAG_VANILLA_AO_TRANSLUCENT;
                }
                flags[index] = (byte) materialFlags;
            } else if (fluidAmount > 0) {
                flags[index] = (byte) (FLAG_LIQUID | FLAG_VANILLA_AO_TRANSLUCENT);
            } else {
                flags[index] = (byte) (FLAG_AIR | FLAG_VANILLA_AO_TRANSLUCENT);
            }
        }
        return flags;
    }

    private static int clampLightNibble(int value) {
        return Math.max(0, Math.min(15, value));
    }

    private static void checkLinearIndex(int index) {
        if (index < 0 || index >= BLOCKS_PER_SECTION) {
            throw new IndexOutOfBoundsException("linear block index outside section: " + index);
        }
    }
}
