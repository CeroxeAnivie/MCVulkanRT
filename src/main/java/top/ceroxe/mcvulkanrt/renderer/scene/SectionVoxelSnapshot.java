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
        boolean hasFluid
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
        return blockStateIds[index];
    }

    public int fluidAmountAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(fluidAmounts[index]);
    }

    public int fluidBlockStateIdAtLinearIndex(int index) {
        checkLinearIndex(index);
        return fluidBlockStateIds[index];
    }

    public int fluidTypeIdAtLinearIndex(int index) {
        checkLinearIndex(index);
        return fluidTypeIds[index];
    }

    public int fluidFlowXAtLinearIndex(int index) {
        checkLinearIndex(index);
        return fluidFlowX[index];
    }

    public int fluidFlowZAtLinearIndex(int index) {
        checkLinearIndex(index);
        return fluidFlowZ[index];
    }

    public int mapColorAtLinearIndex(int index) {
        checkLinearIndex(index);
        return mapColors[index];
    }

    public int fluidMapColorAtLinearIndex(int index) {
        checkLinearIndex(index);
        return fluidMapColors[index];
    }

    public int blockTintLayerColorAtLinearIndex(int index, int tintLayer) {
        checkLinearIndex(index);
        return switch (tintLayer) {
            case 0 -> blockTintLayer0Colors[index];
            case 1 -> blockTintLayer1Colors[index];
            case 2 -> blockTintLayer2Colors[index];
            case 3 -> blockTintLayer3Colors[index];
            default -> NO_BLOCK_TINT_LAYER_COLOR;
        };
    }

    public int lightEmissionAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(lightEmissions[index]);
    }

    public int materialFlagsAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(materialFlags[index]);
    }

    public int shadeBrightnessAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(shadeBrightnesses[index]);
    }

    public boolean visibleRenderShapeAtLinearIndex(int index) {
        return (materialFlagsAtLinearIndex(index) & FLAG_RENDER_SHAPE_VISIBLE) != 0;
    }

    public boolean hasSameVoxelContent(SectionVoxelSnapshot other) {
        if (other == null) {
            return false;
        }
        return hasOnlyAir == other.hasOnlyAir
                && hasFluid == other.hasFluid
                && Arrays.equals(blockStateIds, other.blockStateIds)
                && Arrays.equals(fluidBlockStateIds, other.fluidBlockStateIds)
                && Arrays.equals(fluidTypeIds, other.fluidTypeIds)
                && Arrays.equals(fluidAmounts, other.fluidAmounts)
                && Arrays.equals(fluidFlowX, other.fluidFlowX)
                && Arrays.equals(fluidFlowZ, other.fluidFlowZ)
                && Arrays.equals(mapColors, other.mapColors)
                && Arrays.equals(blockTintLayer0Colors, other.blockTintLayer0Colors)
                && Arrays.equals(blockTintLayer1Colors, other.blockTintLayer1Colors)
                && Arrays.equals(blockTintLayer2Colors, other.blockTintLayer2Colors)
                && Arrays.equals(blockTintLayer3Colors, other.blockTintLayer3Colors)
                && Arrays.equals(fluidMapColors, other.fluidMapColors)
                && Arrays.equals(lightEmissions, other.lightEmissions)
                && Arrays.equals(materialFlags, other.materialFlags)
                && Arrays.equals(shadeBrightnesses, other.shadeBrightnesses);
    }

    public boolean hasSameGeometryContent(SectionVoxelSnapshot other) {
        if (other == null) {
            return false;
        }
        return hasOnlyAir == other.hasOnlyAir
                && hasFluid == other.hasFluid
                && Arrays.equals(blockStateIds, other.blockStateIds)
                && Arrays.equals(fluidBlockStateIds, other.fluidBlockStateIds)
                && Arrays.equals(fluidTypeIds, other.fluidTypeIds)
                && Arrays.equals(fluidAmounts, other.fluidAmounts)
                && Arrays.equals(fluidFlowX, other.fluidFlowX)
                && Arrays.equals(fluidFlowZ, other.fluidFlowZ)
                && Arrays.equals(materialFlags, other.materialFlags);
    }

    @Override
    public int[] blockStateIds() {
        return Arrays.copyOf(blockStateIds, blockStateIds.length);
    }

    @Override
    public int[] fluidBlockStateIds() {
        return Arrays.copyOf(fluidBlockStateIds, fluidBlockStateIds.length);
    }

    @Override
    public int[] fluidTypeIds() {
        return Arrays.copyOf(fluidTypeIds, fluidTypeIds.length);
    }

    @Override
    public byte[] fluidAmounts() {
        return Arrays.copyOf(fluidAmounts, fluidAmounts.length);
    }

    @Override
    public byte[] fluidFlowX() {
        return Arrays.copyOf(fluidFlowX, fluidFlowX.length);
    }

    @Override
    public byte[] fluidFlowZ() {
        return Arrays.copyOf(fluidFlowZ, fluidFlowZ.length);
    }

    @Override
    public int[] mapColors() {
        return Arrays.copyOf(mapColors, mapColors.length);
    }

    @Override
    public int[] blockTintLayer0Colors() {
        return Arrays.copyOf(blockTintLayer0Colors, blockTintLayer0Colors.length);
    }

    @Override
    public int[] blockTintLayer1Colors() {
        return Arrays.copyOf(blockTintLayer1Colors, blockTintLayer1Colors.length);
    }

    @Override
    public int[] blockTintLayer2Colors() {
        return Arrays.copyOf(blockTintLayer2Colors, blockTintLayer2Colors.length);
    }

    @Override
    public int[] blockTintLayer3Colors() {
        return Arrays.copyOf(blockTintLayer3Colors, blockTintLayer3Colors.length);
    }

    @Override
    public int[] fluidMapColors() {
        return Arrays.copyOf(fluidMapColors, fluidMapColors.length);
    }

    @Override
    public byte[] lightEmissions() {
        return Arrays.copyOf(lightEmissions, lightEmissions.length);
    }

    @Override
    public byte[] materialFlags() {
        return Arrays.copyOf(materialFlags, materialFlags.length);
    }

    @Override
    public byte[] shadeBrightnesses() {
        return Arrays.copyOf(shadeBrightnesses, shadeBrightnesses.length);
    }

    private static int[] copyIntArray(int[] source, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException(name + " length must be " + BLOCKS_PER_SECTION + ", got " + source.length);
        }
        return Arrays.copyOf(source, source.length);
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
        if (source.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException(name + " length must be " + BLOCKS_PER_SECTION + ", got " + source.length);
        }
        return Arrays.copyOf(source, source.length);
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
