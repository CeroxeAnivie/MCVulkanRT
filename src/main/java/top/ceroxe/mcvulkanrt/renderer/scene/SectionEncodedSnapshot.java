package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 面向 renderer backend 的 section 材料编码。
 *
 * <p>第一版使用 palette + RLE：palette 去重 block state / fluid 材料，RLE 保留
 * linear voxel order 中的连续材料 run。它还不是最终 meshlet 格式，但已经把原始
 * 4096 voxel 数组压成后端更容易批处理和 profile 的稳定结构。</p>
 */
public record SectionEncodedSnapshot(
        SectionKey key,
        int[] blockStatePalette,
        int[] fluidBlockStatePalette,
        byte[] fluidAmountPalette,
        int[] mapColorPalette,
        byte[] lightEmissionPalette,
        byte[] materialFlagPalette,
        byte[] shadeBrightnessPalette,
        int[] runPaletteIndices,
        int[] runLengths,
        boolean hasOnlyAir,
        boolean hasFluid
) {
    public SectionEncodedSnapshot {
        key = Objects.requireNonNull(key, "key");
        blockStatePalette = copyIntArray(blockStatePalette, "blockStatePalette");
        fluidBlockStatePalette = copyIntArray(fluidBlockStatePalette, "fluidBlockStatePalette", blockStatePalette.length);
        fluidAmountPalette = copyByteArray(fluidAmountPalette, "fluidAmountPalette", blockStatePalette.length);
        mapColorPalette = copyIntArray(mapColorPalette, "mapColorPalette", blockStatePalette.length);
        lightEmissionPalette = copyByteArray(lightEmissionPalette, "lightEmissionPalette", blockStatePalette.length);
        materialFlagPalette = copyByteArray(materialFlagPalette, "materialFlagPalette", blockStatePalette.length);
        shadeBrightnessPalette = copyByteArray(shadeBrightnessPalette, "shadeBrightnessPalette", blockStatePalette.length);
        runPaletteIndices = copyIntArray(runPaletteIndices, "runPaletteIndices");
        runLengths = copyIntArray(runLengths, "runLengths");
        if (runPaletteIndices.length != runLengths.length) {
            throw new IllegalArgumentException("runPaletteIndices and runLengths must have the same length");
        }
        validateRuns(runPaletteIndices, runLengths, blockStatePalette.length);
    }

    public SectionEncodedSnapshot(
            SectionKey key,
            int[] blockStatePalette,
            byte[] fluidAmountPalette,
            int[] runPaletteIndices,
            int[] runLengths,
            boolean hasOnlyAir,
            boolean hasFluid
    ) {
        this(
                key,
                blockStatePalette,
                defaultFluidBlockStatePalette(blockStatePalette, fluidAmountPalette),
                fluidAmountPalette,
                new int[blockStatePalette.length],
                new byte[blockStatePalette.length],
                defaultMaterialFlags(blockStatePalette, fluidAmountPalette),
                defaultShadeBrightnessPalette(blockStatePalette.length),
                runPaletteIndices,
                runLengths,
                hasOnlyAir,
                hasFluid
        );
    }

    public static SectionEncodedSnapshot encode(SectionVoxelSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");

        Map<MaterialKey, Integer> palette = new LinkedHashMap<>();
        int[] tempRunPaletteIndices = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] tempRunLengths = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int runCount = 0;
        int activePaletteIndex = -1;

        for (int index = 0; index < SectionVoxelSnapshot.BLOCKS_PER_SECTION; index++) {
            MaterialKey material = new MaterialKey(
                    snapshot.blockStateIdAtLinearIndex(index),
                    snapshot.fluidBlockStateIdAtLinearIndex(index),
                    snapshot.fluidAmountAtLinearIndex(index),
                    snapshot.mapColorAtLinearIndex(index),
                    snapshot.lightEmissionAtLinearIndex(index),
                    snapshot.materialFlagsAtLinearIndex(index),
                    snapshot.shadeBrightnessAtLinearIndex(index)
            );
            Integer paletteIndex = palette.get(material);
            if (paletteIndex == null) {
                paletteIndex = palette.size();
                palette.put(material, paletteIndex);
            }

            if (paletteIndex == activePaletteIndex) {
                tempRunLengths[runCount - 1]++;
            } else {
                tempRunPaletteIndices[runCount] = paletteIndex;
                tempRunLengths[runCount] = 1;
                activePaletteIndex = paletteIndex;
                runCount++;
            }
        }

        int[] blockStatePalette = new int[palette.size()];
        int[] fluidBlockStatePalette = new int[palette.size()];
        byte[] fluidAmountPalette = new byte[palette.size()];
        int[] mapColorPalette = new int[palette.size()];
        byte[] lightEmissionPalette = new byte[palette.size()];
        byte[] materialFlagPalette = new byte[palette.size()];
        byte[] shadeBrightnessPalette = new byte[palette.size()];
        for (Map.Entry<MaterialKey, Integer> entry : palette.entrySet()) {
            int paletteIndex = entry.getValue();
            blockStatePalette[paletteIndex] = entry.getKey().blockStateId();
            fluidBlockStatePalette[paletteIndex] = entry.getKey().fluidBlockStateId();
            fluidAmountPalette[paletteIndex] = (byte) entry.getKey().fluidAmount();
            mapColorPalette[paletteIndex] = entry.getKey().mapColor();
            lightEmissionPalette[paletteIndex] = (byte) entry.getKey().lightEmission();
            materialFlagPalette[paletteIndex] = (byte) entry.getKey().materialFlags();
            shadeBrightnessPalette[paletteIndex] = (byte) entry.getKey().shadeBrightness();
        }

        return new SectionEncodedSnapshot(
                snapshot.key(),
                blockStatePalette,
                fluidBlockStatePalette,
                fluidAmountPalette,
                mapColorPalette,
                lightEmissionPalette,
                materialFlagPalette,
                shadeBrightnessPalette,
                Arrays.copyOf(tempRunPaletteIndices, runCount),
                Arrays.copyOf(tempRunLengths, runCount),
                snapshot.hasOnlyAir(),
                snapshot.hasFluid()
        );
    }

    public int paletteSize() {
        return blockStatePalette.length;
    }

    public int runCount() {
        return runLengths.length;
    }

    public int blockStateIdAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return blockStatePalette[paletteIndex];
    }

    public int fluidBlockStateIdAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return fluidBlockStatePalette[paletteIndex];
    }

    public int fluidAmountAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return Byte.toUnsignedInt(fluidAmountPalette[paletteIndex]);
    }

    public int mapColorAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return mapColorPalette[paletteIndex];
    }

    public int lightEmissionAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return Byte.toUnsignedInt(lightEmissionPalette[paletteIndex]);
    }

    public int materialFlagsAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return Byte.toUnsignedInt(materialFlagPalette[paletteIndex]);
    }

    public int shadeBrightnessAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return Byte.toUnsignedInt(shadeBrightnessPalette[paletteIndex]);
    }

    public int estimatedBytes() {
        return Integer.BYTES * blockStatePalette.length
                + Integer.BYTES * fluidBlockStatePalette.length
                + fluidAmountPalette.length
                + Integer.BYTES * mapColorPalette.length
                + lightEmissionPalette.length
                + materialFlagPalette.length
                + shadeBrightnessPalette.length
                + Integer.BYTES * runPaletteIndices.length
                + Integer.BYTES * runLengths.length;
    }

    @Override
    public int[] blockStatePalette() {
        return Arrays.copyOf(blockStatePalette, blockStatePalette.length);
    }

    @Override
    public int[] fluidBlockStatePalette() {
        return Arrays.copyOf(fluidBlockStatePalette, fluidBlockStatePalette.length);
    }

    @Override
    public byte[] fluidAmountPalette() {
        return Arrays.copyOf(fluidAmountPalette, fluidAmountPalette.length);
    }

    @Override
    public int[] mapColorPalette() {
        return Arrays.copyOf(mapColorPalette, mapColorPalette.length);
    }

    @Override
    public byte[] lightEmissionPalette() {
        return Arrays.copyOf(lightEmissionPalette, lightEmissionPalette.length);
    }

    @Override
    public byte[] materialFlagPalette() {
        return Arrays.copyOf(materialFlagPalette, materialFlagPalette.length);
    }

    @Override
    public byte[] shadeBrightnessPalette() {
        return Arrays.copyOf(shadeBrightnessPalette, shadeBrightnessPalette.length);
    }

    @Override
    public int[] runPaletteIndices() {
        return Arrays.copyOf(runPaletteIndices, runPaletteIndices.length);
    }

    @Override
    public int[] runLengths() {
        return Arrays.copyOf(runLengths, runLengths.length);
    }

    private int paletteIndexAtLinearIndex(int targetIndex) {
        int cursor = 0;
        for (int run = 0; run < runLengths.length; run++) {
            int nextCursor = cursor + runLengths[run];
            if (targetIndex < nextCursor) {
                return runPaletteIndices[run];
            }
            cursor = nextCursor;
        }
        throw new IndexOutOfBoundsException("linear index outside encoded section: " + targetIndex);
    }

    private static void validateRuns(int[] runPaletteIndices, int[] runLengths, int paletteSize) {
        int totalLength = 0;
        for (int run = 0; run < runLengths.length; run++) {
            if (runLengths[run] <= 0) {
                throw new IllegalArgumentException("run length must be positive at run " + run);
            }
            if (runPaletteIndices[run] < 0 || runPaletteIndices[run] >= paletteSize) {
                throw new IllegalArgumentException("run palette index outside palette at run " + run);
            }
            totalLength += runLengths[run];
        }
        if (totalLength != SectionVoxelSnapshot.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("encoded run length total must be "
                    + SectionVoxelSnapshot.BLOCKS_PER_SECTION + ", got " + totalLength);
        }
    }

    private static int[] copyIntArray(int[] source, String name) {
        Objects.requireNonNull(source, name);
        return Arrays.copyOf(source, source.length);
    }

    private static int[] copyIntArray(int[] source, String name, int expectedLength) {
        Objects.requireNonNull(source, name);
        if (source.length != expectedLength) {
            throw new IllegalArgumentException(name + " length must match blockStatePalette length");
        }
        return Arrays.copyOf(source, source.length);
    }

    private static byte[] copyByteArray(byte[] source, String name, int expectedLength) {
        Objects.requireNonNull(source, name);
        if (source.length != expectedLength) {
            throw new IllegalArgumentException(name + " length must match blockStatePalette length");
        }
        return Arrays.copyOf(source, source.length);
    }

    private static byte[] defaultMaterialFlags(int[] blockStatePalette, byte[] fluidAmountPalette) {
        Objects.requireNonNull(blockStatePalette, "blockStatePalette");
        Objects.requireNonNull(fluidAmountPalette, "fluidAmountPalette");
        if (blockStatePalette.length != fluidAmountPalette.length) {
            throw new IllegalArgumentException("legacy palette arrays must have matching lengths");
        }
        byte[] flags = new byte[blockStatePalette.length];
        for (int index = 0; index < flags.length; index++) {
            if (blockStatePalette[index] != 0 || Byte.toUnsignedInt(fluidAmountPalette[index]) > 0) {
                flags[index] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
            } else {
                flags[index] = SectionVoxelSnapshot.FLAG_AIR;
            }
        }
        return flags;
    }

    private static byte[] defaultShadeBrightnessPalette(int paletteSize) {
        byte[] shadeBrightnessPalette = new byte[paletteSize];
        Arrays.fill(shadeBrightnessPalette, (byte) 255);
        return shadeBrightnessPalette;
    }

    private static int[] defaultFluidBlockStatePalette(int[] blockStatePalette, byte[] fluidAmountPalette) {
        Objects.requireNonNull(blockStatePalette, "blockStatePalette");
        Objects.requireNonNull(fluidAmountPalette, "fluidAmountPalette");
        if (blockStatePalette.length != fluidAmountPalette.length) {
            throw new IllegalArgumentException("legacy palette arrays must have matching lengths");
        }
        int[] fluidBlockStatePalette = new int[blockStatePalette.length];
        for (int index = 0; index < fluidBlockStatePalette.length; index++) {
            if (Byte.toUnsignedInt(fluidAmountPalette[index]) > 0) {
                fluidBlockStatePalette[index] = blockStatePalette[index];
            }
        }
        return fluidBlockStatePalette;
    }

    private record MaterialKey(
            int blockStateId,
            int fluidBlockStateId,
            int fluidAmount,
            int mapColor,
            int lightEmission,
            int materialFlags,
            int shadeBrightness
    ) {
        private MaterialKey {
            if (fluidAmount < 0 || fluidAmount > 255) {
                throw new IllegalArgumentException("fluidAmount must be unsigned byte compatible: " + fluidAmount);
            }
            if (lightEmission < 0 || lightEmission > 255) {
                throw new IllegalArgumentException("lightEmission must be unsigned byte compatible: " + lightEmission);
            }
            if (materialFlags < 0 || materialFlags > 255) {
                throw new IllegalArgumentException("materialFlags must be unsigned byte compatible: " + materialFlags);
            }
            if (shadeBrightness < 0 || shadeBrightness > 255) {
                throw new IllegalArgumentException("shadeBrightness must be unsigned byte compatible: " + shadeBrightness);
            }
        }
    }
}
