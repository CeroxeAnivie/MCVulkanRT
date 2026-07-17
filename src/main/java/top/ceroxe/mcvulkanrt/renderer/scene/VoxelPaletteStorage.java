package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable palette-packed storage for renderer-owned voxel attributes.
 *
 * <p>Minecraft freezes section state before asynchronous compilation. The RT
 * scene must retain the same immutable generation, but retaining one dense
 * 4096-element array for every material attribute scales source residency with
 * attribute count rather than information content. This storage keeps uniform
 * arrays as one value and palette-packs non-uniform arrays only when the packed
 * representation is smaller. Lookups remain O(1), so worker meshing does not
 * trade heap pressure for an RLE scan on every voxel field access.</p>
 */
final class VoxelPaletteStorage {
    private static final int MAX_LOGICAL_LENGTH = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
    private static final int INT_MAGIC = 0x5650_4931;
    private static final int INT_HEADER_WORDS = 4;
    private static final byte BYTE_MAGIC_0 = (byte) 0xD7;
    private static final byte BYTE_MAGIC_1 = 0x51;
    private static final int BYTE_HEADER_BYTES = 7;
    private static final int HASH_CAPACITY = 1 << 13;
    private static final int HASH_MASK = HASH_CAPACITY - 1;
    private static final ThreadLocal<IntPaletteScratch> INT_SCRATCH =
            ThreadLocal.withInitial(IntPaletteScratch::new);

    private VoxelPaletteStorage() {
    }

    static int[] freezeInts(int[] source, int logicalLength, String name) {
        Objects.requireNonNull(source, name);
        validateLogicalLength(logicalLength);
        if (source.length == 1) {
            return Arrays.copyOf(source, 1);
        }
        if (source.length == logicalLength) {
            return compressInts(source, logicalLength);
        }
        if (!isPackedInts(source, logicalLength)) {
            throw new IllegalArgumentException(name + " length must be 1 or " + logicalLength
                    + ", got " + source.length);
        }
        return Arrays.copyOf(source, source.length);
    }

    static byte[] freezeBytes(byte[] source, int logicalLength, String name) {
        Objects.requireNonNull(source, name);
        validateLogicalLength(logicalLength);
        if (source.length == 1) {
            return Arrays.copyOf(source, 1);
        }
        if (source.length == logicalLength) {
            return compressBytes(source, logicalLength);
        }
        if (!isPackedBytes(source, logicalLength)) {
            throw new IllegalArgumentException(name + " length must be 1 or " + logicalLength
                    + ", got " + source.length);
        }
        return Arrays.copyOf(source, source.length);
    }

    static int intAt(int[] storage, int logicalLength, int index) {
        checkIndex(index, logicalLength);
        if (storage.length == 1) {
            return storage[0];
        }
        if (storage.length == logicalLength) {
            return storage[index];
        }
        requirePackedInts(storage, logicalLength);
        int paletteSize = storage[2];
        int bits = storage[3];
        int bitOffset = index * bits;
        int wordIndex = INT_HEADER_WORDS + paletteSize + (bitOffset >>> 5);
        int shift = bitOffset & 31;
        long packed = Integer.toUnsignedLong(storage[wordIndex]) >>> shift;
        if (shift + bits > Integer.SIZE) {
            packed |= Integer.toUnsignedLong(storage[wordIndex + 1]) << (Integer.SIZE - shift);
        }
        int paletteIndex = (int) (packed & bitMask(bits));
        if (paletteIndex >= paletteSize) {
            throw new IllegalStateException("packed voxel palette index is corrupt: " + paletteIndex);
        }
        return storage[INT_HEADER_WORDS + paletteIndex];
    }

    static byte byteAt(byte[] storage, int logicalLength, int index) {
        checkIndex(index, logicalLength);
        if (storage.length == 1) {
            return storage[0];
        }
        if (storage.length == logicalLength) {
            return storage[index];
        }
        requirePackedBytes(storage, logicalLength);
        int paletteSize = unsignedShort(storage, 4);
        int bits = Byte.toUnsignedInt(storage[6]);
        int bitOffset = index * bits;
        int byteIndex = BYTE_HEADER_BYTES + paletteSize + (bitOffset >>> 3);
        int shift = bitOffset & 7;
        int packed = Byte.toUnsignedInt(storage[byteIndex]) >>> shift;
        if (shift + bits > Byte.SIZE) {
            packed |= Byte.toUnsignedInt(storage[byteIndex + 1]) << (Byte.SIZE - shift);
        }
        int paletteIndex = packed & (int) bitMask(bits);
        if (paletteIndex >= paletteSize) {
            throw new IllegalStateException("packed byte palette index is corrupt: " + paletteIndex);
        }
        return storage[BYTE_HEADER_BYTES + paletteIndex];
    }

    static int[] expandInts(int[] storage, int logicalLength) {
        int[] expanded = new int[logicalLength];
        if (storage.length == 1) {
            Arrays.fill(expanded, storage[0]);
            return expanded;
        }
        if (storage.length == logicalLength) {
            return Arrays.copyOf(storage, storage.length);
        }
        for (int index = 0; index < logicalLength; index++) {
            expanded[index] = intAt(storage, logicalLength, index);
        }
        return expanded;
    }

    static byte[] expandBytes(byte[] storage, int logicalLength) {
        byte[] expanded = new byte[logicalLength];
        if (storage.length == 1) {
            Arrays.fill(expanded, storage[0]);
            return expanded;
        }
        if (storage.length == logicalLength) {
            return Arrays.copyOf(storage, storage.length);
        }
        for (int index = 0; index < logicalLength; index++) {
            expanded[index] = byteAt(storage, logicalLength, index);
        }
        return expanded;
    }

    static boolean logicalIntsEqual(int[] left, int[] right, int logicalLength) {
        if (left == right) {
            return true;
        }
        if (left.length == 1 && right.length == 1) {
            return left[0] == right[0];
        }
        for (int index = 0; index < logicalLength; index++) {
            if (intAt(left, logicalLength, index) != intAt(right, logicalLength, index)) {
                return false;
            }
        }
        return true;
    }

    static boolean logicalBytesEqual(byte[] left, byte[] right, int logicalLength) {
        if (left == right) {
            return true;
        }
        if (left.length == 1 && right.length == 1) {
            return left[0] == right[0];
        }
        for (int index = 0; index < logicalLength; index++) {
            if (byteAt(left, logicalLength, index) != byteAt(right, logicalLength, index)) {
                return false;
            }
        }
        return true;
    }

    private static int[] compressInts(int[] source, int logicalLength) {
        IntPaletteScratch scratch = INT_SCRATCH.get();
        int generation = scratch.nextGeneration();
        int paletteSize = 0;
        for (int value : source) {
            int slot = scratch.findSlot(value, generation);
            if (scratch.stamps[slot] == generation) {
                continue;
            }
            scratch.stamps[slot] = generation;
            scratch.keys[slot] = value;
            scratch.indices[slot] = paletteSize;
            scratch.palette[paletteSize++] = value;
        }
        if (paletteSize == 1) {
            return new int[]{scratch.palette[0]};
        }
        int bits = bitsForPalette(paletteSize);
        int packedWords = Math.toIntExact(((long) logicalLength * bits + 31L) >>> 5);
        int packedLength = INT_HEADER_WORDS + paletteSize + packedWords;
        if (packedLength >= logicalLength) {
            return Arrays.copyOf(source, source.length);
        }
        int[] packed = new int[packedLength];
        packed[0] = INT_MAGIC;
        packed[1] = logicalLength;
        packed[2] = paletteSize;
        packed[3] = bits;
        System.arraycopy(scratch.palette, 0, packed, INT_HEADER_WORDS, paletteSize);
        int payloadOffset = INT_HEADER_WORDS + paletteSize;
        for (int index = 0; index < source.length; index++) {
            int paletteIndex = scratch.indexOf(source[index], generation);
            writePackedInt(packed, payloadOffset, index * bits, bits, paletteIndex);
        }
        return packed;
    }

    private static byte[] compressBytes(byte[] source, int logicalLength) {
        byte first = source[0];
        boolean uniform = true;
        for (int index = 1; index < source.length; index++) {
            if (source[index] != first) {
                uniform = false;
                break;
            }
        }
        if (uniform) {
            return new byte[]{first};
        }
        int[] indicesByValue = new int[256];
        Arrays.fill(indicesByValue, -1);
        byte[] palette = new byte[256];
        int paletteSize = 0;
        for (byte value : source) {
            int unsigned = Byte.toUnsignedInt(value);
            if (indicesByValue[unsigned] >= 0) {
                continue;
            }
            indicesByValue[unsigned] = paletteSize;
            palette[paletteSize++] = value;
        }
        if (paletteSize == 1) {
            return new byte[]{palette[0]};
        }
        int bits = bitsForPalette(paletteSize);
        int payloadBytes = Math.toIntExact(((long) logicalLength * bits + 7L) >>> 3);
        int packedLength = BYTE_HEADER_BYTES + paletteSize + payloadBytes;
        if (packedLength >= logicalLength) {
            return Arrays.copyOf(source, source.length);
        }
        byte[] packed = new byte[packedLength];
        packed[0] = BYTE_MAGIC_0;
        packed[1] = BYTE_MAGIC_1;
        writeUnsignedShort(packed, 2, logicalLength);
        writeUnsignedShort(packed, 4, paletteSize);
        packed[6] = (byte) bits;
        System.arraycopy(palette, 0, packed, BYTE_HEADER_BYTES, paletteSize);
        int payloadOffset = BYTE_HEADER_BYTES + paletteSize;
        for (int index = 0; index < source.length; index++) {
            int paletteIndex = indicesByValue[Byte.toUnsignedInt(source[index])];
            writePackedByte(packed, payloadOffset, index * bits, paletteIndex);
        }
        return packed;
    }

    private static void writePackedInt(int[] target, int payloadOffset, int bitOffset, int bits, int value) {
        int word = payloadOffset + (bitOffset >>> 5);
        int shift = bitOffset & 31;
        target[word] |= value << shift;
        if (shift + bits > Integer.SIZE) {
            target[word + 1] |= value >>> (Integer.SIZE - shift);
        }
    }

    private static void writePackedByte(byte[] target, int payloadOffset, int bitOffset, int value) {
        int index = payloadOffset + (bitOffset >>> 3);
        int shift = bitOffset & 7;
        target[index] = (byte) (target[index] | value << shift);
        if (shift != 0 && (value >>> (Byte.SIZE - shift)) != 0) {
            target[index + 1] = (byte) (target[index + 1] | value >>> (Byte.SIZE - shift));
        }
    }

    private static boolean isPackedInts(int[] storage, int logicalLength) {
        if (storage.length < INT_HEADER_WORDS || storage[0] != INT_MAGIC || storage[1] != logicalLength) {
            return false;
        }
        int paletteSize = storage[2];
        int bits = storage[3];
        if (paletteSize < 2 || paletteSize > logicalLength || bits != bitsForPalette(paletteSize)) {
            return false;
        }
        long expected = (long) INT_HEADER_WORDS + paletteSize + (((long) logicalLength * bits + 31L) >>> 5);
        return expected == storage.length && storage.length < logicalLength;
    }

    private static boolean isPackedBytes(byte[] storage, int logicalLength) {
        if (storage.length < BYTE_HEADER_BYTES || storage[0] != BYTE_MAGIC_0 || storage[1] != BYTE_MAGIC_1
                || unsignedShort(storage, 2) != logicalLength) {
            return false;
        }
        int paletteSize = unsignedShort(storage, 4);
        int bits = Byte.toUnsignedInt(storage[6]);
        if (paletteSize < 2 || paletteSize > 256 || bits != bitsForPalette(paletteSize)) {
            return false;
        }
        long expected = (long) BYTE_HEADER_BYTES + paletteSize + (((long) logicalLength * bits + 7L) >>> 3);
        return expected == storage.length && storage.length < logicalLength;
    }

    private static void requirePackedInts(int[] storage, int logicalLength) {
        if (storage.length < INT_HEADER_WORDS || storage[0] != INT_MAGIC || storage[1] != logicalLength) {
            throw new IllegalStateException("invalid packed integer voxel storage");
        }
    }

    private static void requirePackedBytes(byte[] storage, int logicalLength) {
        if (storage.length < BYTE_HEADER_BYTES || storage[0] != BYTE_MAGIC_0 || storage[1] != BYTE_MAGIC_1
                || unsignedShort(storage, 2) != logicalLength) {
            throw new IllegalStateException("invalid packed byte voxel storage");
        }
    }

    private static int bitsForPalette(int paletteSize) {
        return Math.max(1, Integer.SIZE - Integer.numberOfLeadingZeros(paletteSize - 1));
    }

    private static long bitMask(int bits) {
        return (1L << bits) - 1L;
    }

    private static void writeUnsignedShort(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >>> 8);
        target[offset + 1] = (byte) value;
    }

    private static int unsignedShort(byte[] source, int offset) {
        return Byte.toUnsignedInt(source[offset]) << 8 | Byte.toUnsignedInt(source[offset + 1]);
    }

    private static void validateLogicalLength(int logicalLength) {
        if (logicalLength <= 1 || logicalLength > MAX_LOGICAL_LENGTH) {
            throw new IllegalArgumentException("voxel storage logical length outside supported range: "
                    + logicalLength);
        }
    }

    private static void checkIndex(int index, int logicalLength) {
        if (index < 0 || index >= logicalLength) {
            throw new IndexOutOfBoundsException("voxel storage index outside logical length: " + index);
        }
    }

    private static int mix(int value) {
        value ^= value >>> 16;
        value *= 0x7feb352d;
        value ^= value >>> 15;
        value *= 0x846ca68b;
        return value ^ value >>> 16;
    }

    private static final class IntPaletteScratch {
        private final int[] keys = new int[HASH_CAPACITY];
        private final int[] indices = new int[HASH_CAPACITY];
        private final int[] stamps = new int[HASH_CAPACITY];
        private final int[] palette = new int[MAX_LOGICAL_LENGTH];
        private int generation;

        private int nextGeneration() {
            generation++;
            if (generation == 0) {
                Arrays.fill(stamps, 0);
                generation = 1;
            }
            return generation;
        }

        private int findSlot(int value, int activeGeneration) {
            int slot = mix(value) & HASH_MASK;
            while (stamps[slot] == activeGeneration && keys[slot] != value) {
                slot = (slot + 1) & HASH_MASK;
            }
            return slot;
        }

        private int indexOf(int value, int activeGeneration) {
            int slot = findSlot(value, activeGeneration);
            if (stamps[slot] != activeGeneration) {
                throw new IllegalStateException("voxel palette lost a value during packing");
            }
            return indices[slot];
        }
    }
}
