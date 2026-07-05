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
        byte[] fluidAmountPalette,
        int[] runPaletteIndices,
        int[] runLengths,
        boolean hasOnlyAir,
        boolean hasFluid
) {
    public SectionEncodedSnapshot {
        key = Objects.requireNonNull(key, "key");
        blockStatePalette = copyIntArray(blockStatePalette, "blockStatePalette");
        fluidAmountPalette = copyByteArray(fluidAmountPalette, "fluidAmountPalette", blockStatePalette.length);
        runPaletteIndices = copyIntArray(runPaletteIndices, "runPaletteIndices");
        runLengths = copyIntArray(runLengths, "runLengths");
        if (runPaletteIndices.length != runLengths.length) {
            throw new IllegalArgumentException("runPaletteIndices and runLengths must have the same length");
        }
        validateRuns(runPaletteIndices, runLengths, blockStatePalette.length);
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
                    snapshot.fluidAmountAtLinearIndex(index)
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
        byte[] fluidAmountPalette = new byte[palette.size()];
        for (Map.Entry<MaterialKey, Integer> entry : palette.entrySet()) {
            int paletteIndex = entry.getValue();
            blockStatePalette[paletteIndex] = entry.getKey().blockStateId();
            fluidAmountPalette[paletteIndex] = (byte) entry.getKey().fluidAmount();
        }

        return new SectionEncodedSnapshot(
                snapshot.key(),
                blockStatePalette,
                fluidAmountPalette,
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

    public int fluidAmountAt(int x, int y, int z) {
        int paletteIndex = paletteIndexAtLinearIndex(SectionVoxelSnapshot.localBlockIndex(x, y, z));
        return Byte.toUnsignedInt(fluidAmountPalette[paletteIndex]);
    }

    public int estimatedBytes() {
        return Integer.BYTES * blockStatePalette.length
                + fluidAmountPalette.length
                + Integer.BYTES * runPaletteIndices.length
                + Integer.BYTES * runLengths.length;
    }

    @Override
    public int[] blockStatePalette() {
        return Arrays.copyOf(blockStatePalette, blockStatePalette.length);
    }

    @Override
    public byte[] fluidAmountPalette() {
        return Arrays.copyOf(fluidAmountPalette, fluidAmountPalette.length);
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

    private static byte[] copyByteArray(byte[] source, String name, int expectedLength) {
        Objects.requireNonNull(source, name);
        if (source.length != expectedLength) {
            throw new IllegalArgumentException(name + " length must match blockStatePalette length");
        }
        return Arrays.copyOf(source, source.length);
    }

    private record MaterialKey(int blockStateId, int fluidAmount) {
        private MaterialKey {
            if (fluidAmount < 0 || fluidAmount > 255) {
                throw new IllegalArgumentException("fluidAmount must be unsigned byte compatible: " + fluidAmount);
            }
        }
    }
}
