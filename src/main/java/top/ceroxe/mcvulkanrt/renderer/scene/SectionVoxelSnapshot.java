package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Arrays;
import java.util.Objects;

/**
 * 一个 16x16x16 chunk section 的 renderer-owned 体素材料快照。
 *
 * <p>当前只保存 block state id 和 fluid amount。它不是最终 RT 几何格式，但已经是
 * Vulkan BLAS 构建前必须拥有的稳定输入：不引用 Minecraft 对象，不会被世界线程继续修改。</p>
 */
public record SectionVoxelSnapshot(
        SectionKey key,
        int[] blockStateIds,
        byte[] fluidAmounts,
        boolean hasOnlyAir,
        boolean hasFluid
) {
    public static final int SECTION_SIZE = 16;
    public static final int BLOCKS_PER_SECTION = SECTION_SIZE * SECTION_SIZE * SECTION_SIZE;

    public SectionVoxelSnapshot {
        key = Objects.requireNonNull(key, "key");
        blockStateIds = copyIntArray(blockStateIds, "blockStateIds");
        fluidAmounts = copyByteArray(fluidAmounts, "fluidAmounts");
    }

    public static int localBlockIndex(int x, int y, int z) {
        if ((x | y | z) < 0 || x >= SECTION_SIZE || y >= SECTION_SIZE || z >= SECTION_SIZE) {
            throw new IndexOutOfBoundsException("local block coordinate outside 16x16x16 section: ("
                    + x + ", " + y + ", " + z + ")");
        }
        return (y * SECTION_SIZE + z) * SECTION_SIZE + x;
    }

    public int blockStateIdAt(int x, int y, int z) {
        return blockStateIdAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int fluidAmountAt(int x, int y, int z) {
        return fluidAmountAtLinearIndex(localBlockIndex(x, y, z));
    }

    public int blockStateIdAtLinearIndex(int index) {
        checkLinearIndex(index);
        return blockStateIds[index];
    }

    public int fluidAmountAtLinearIndex(int index) {
        checkLinearIndex(index);
        return Byte.toUnsignedInt(fluidAmounts[index]);
    }

    @Override
    public int[] blockStateIds() {
        return Arrays.copyOf(blockStateIds, blockStateIds.length);
    }

    @Override
    public byte[] fluidAmounts() {
        return Arrays.copyOf(fluidAmounts, fluidAmounts.length);
    }

    private static int[] copyIntArray(int[] source, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException(name + " length must be " + BLOCKS_PER_SECTION + ", got " + source.length);
        }
        return Arrays.copyOf(source, source.length);
    }

    private static byte[] copyByteArray(byte[] source, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException(name + " length must be " + BLOCKS_PER_SECTION + ", got " + source.length);
        }
        return Arrays.copyOf(source, source.length);
    }

    private static void checkLinearIndex(int index) {
        if (index < 0 || index >= BLOCKS_PER_SECTION) {
            throw new IndexOutOfBoundsException("linear block index outside section: " + index);
        }
    }
}
