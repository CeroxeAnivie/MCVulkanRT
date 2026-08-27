package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;

/** Bounded linked-program ABI facts required by a platform-neutral backend. */
public record SemanticShaderInterface(String[] uniformNames, int[] uniformLocations,
        int[] uniformTypes, int[] uniformArraySizes, int[] uniformBlockIndices, int[] uniformOffsets,
        int[] uniformArrayStrides, int[] uniformMatrixStrides, int[] uniformRowMajor, int[] uniformElementSizes,
        String[] attributeNames,
        int[] attributeLocations, int[] attributeTypes, String[] stageInputNames,
        int[] stageInputLocations, int[] stageInputTypes, int[] stageInputInterpolation,
        String[] stageOutputNames, int[] stageOutputLocations, int[] stageOutputTypes,
        int[] stageOutputInterpolation, int pushConstantBytes, boolean pushConstantKnown,
        long fingerprint, String[] uniformBlockNames, int[] uniformBlockSizes) {

    /** Compatibility constructor for host fixtures that only model legacy attributes. */
    public SemanticShaderInterface(String[] uniformNames, int[] uniformLocations, int[] uniformTypes,
            int[] uniformOffsets, int[] uniformArrayStrides, int[] uniformMatrixStrides,
            int[] uniformRowMajor, String[] attributeNames, int[] attributeLocations,
            int[] attributeTypes, long fingerprint) {
        this(uniformNames, uniformLocations, uniformTypes, fill(uniformNames, 1), fill(uniformNames, -1),
                uniformOffsets, uniformArrayStrides, uniformMatrixStrides, uniformRowMajor, fill(uniformNames, -1),
                attributeNames, attributeLocations, attributeTypes,
                attributeNames, attributeLocations, attributeTypes, fill(attributeNames, 0),
                new String[0], new int[0], new int[0], new int[0], 0, true, fingerprint,
                new String[0], new int[0]);
    }

    public SemanticShaderInterface {
        uniformNames = strings(uniformNames);
        uniformLocations = ints(uniformLocations);
        uniformTypes = ints(uniformTypes);
        uniformArraySizes = ints(uniformArraySizes);
        uniformBlockIndices = ints(uniformBlockIndices);
        uniformOffsets = ints(uniformOffsets);
        uniformArrayStrides = ints(uniformArrayStrides);
        uniformMatrixStrides = ints(uniformMatrixStrides);
        uniformRowMajor = ints(uniformRowMajor);
        uniformElementSizes = ints(uniformElementSizes);
        attributeNames = strings(attributeNames);
        attributeLocations = ints(attributeLocations);
        attributeTypes = ints(attributeTypes);
        stageInputNames = strings(stageInputNames);
        stageInputLocations = ints(stageInputLocations);
        stageInputTypes = ints(stageInputTypes);
        stageInputInterpolation = ints(stageInputInterpolation);
        stageOutputNames = strings(stageOutputNames);
        stageOutputLocations = ints(stageOutputLocations);
        stageOutputTypes = ints(stageOutputTypes);
        stageOutputInterpolation = ints(stageOutputInterpolation);
        uniformBlockNames = strings(uniformBlockNames);
        uniformBlockSizes = ints(uniformBlockSizes);
        if (uniformLocations.length != uniformNames.length || uniformTypes.length != uniformNames.length
                || uniformArraySizes.length != uniformNames.length
                || uniformBlockIndices.length != uniformNames.length
                || uniformOffsets.length != uniformNames.length || uniformArrayStrides.length != uniformNames.length
                || uniformMatrixStrides.length != uniformNames.length || uniformRowMajor.length != uniformNames.length
                || uniformElementSizes.length != uniformNames.length
                || attributeLocations.length != attributeNames.length || attributeTypes.length != attributeNames.length
                || stageInputLocations.length != stageInputNames.length || stageInputTypes.length != stageInputNames.length
                || stageInputInterpolation.length != stageInputNames.length
                || stageOutputLocations.length != stageOutputNames.length || stageOutputTypes.length != stageOutputNames.length
                || stageOutputInterpolation.length != stageOutputNames.length
                || uniformBlockNames.length != uniformBlockSizes.length
                || pushConstantBytes < 0 || !pushConstantKnown || fingerprint == 0L) {
            throw new IllegalArgumentException("linked shader ABI arrays are inconsistent");
        }
    }

    @Override public String[] uniformNames() { return uniformNames.clone(); }
    @Override public int[] uniformLocations() { return uniformLocations.clone(); }
    @Override public int[] uniformTypes() { return uniformTypes.clone(); }
    @Override public int[] uniformArraySizes() { return uniformArraySizes.clone(); }
    @Override public int[] uniformBlockIndices() { return uniformBlockIndices.clone(); }
    @Override public int[] uniformOffsets() { return uniformOffsets.clone(); }
    @Override public int[] uniformArrayStrides() { return uniformArrayStrides.clone(); }
    @Override public int[] uniformMatrixStrides() { return uniformMatrixStrides.clone(); }
    @Override public int[] uniformRowMajor() { return uniformRowMajor.clone(); }
    @Override public int[] uniformElementSizes() { return uniformElementSizes.clone(); }
    @Override public String[] attributeNames() { return attributeNames.clone(); }
    @Override public int[] attributeLocations() { return attributeLocations.clone(); }
    @Override public int[] attributeTypes() { return attributeTypes.clone(); }
    @Override public String[] stageInputNames() { return stageInputNames.clone(); }
    @Override public int[] stageInputLocations() { return stageInputLocations.clone(); }
    @Override public int[] stageInputTypes() { return stageInputTypes.clone(); }
    @Override public int[] stageInputInterpolation() { return stageInputInterpolation.clone(); }
    @Override public String[] stageOutputNames() { return stageOutputNames.clone(); }
    @Override public int[] stageOutputLocations() { return stageOutputLocations.clone(); }
    @Override public int[] stageOutputTypes() { return stageOutputTypes.clone(); }
    @Override public int[] stageOutputInterpolation() { return stageOutputInterpolation.clone(); }
    @Override public String[] uniformBlockNames() { return uniformBlockNames.clone(); }
    @Override public int[] uniformBlockSizes() { return uniformBlockSizes.clone(); }

    public boolean complete() {
        if (uniformNames.length == 0 && uniformLocations.length != 0) return false;
        for (String name : uniformNames) if (name == null || name.isBlank()) return false;
        for (String name : attributeNames) if (name == null || name.isBlank()) return false;
        for (String name : stageInputNames) if (name == null || name.isBlank()) return false;
        for (String name : stageOutputNames) if (name == null || name.isBlank()) return false;
        for (String name : uniformBlockNames) if (name == null || name.isBlank()) return false;
        for (int value : uniformTypes) if (value <= 0) return false;
        for (int value : attributeTypes) if (value <= 0) return false;
        for (int value : stageInputTypes) if (value <= 0) return false;
        for (int value : stageOutputTypes) if (value <= 0) return false;
        for (int value : uniformBlockSizes) if (value <= 0) return false;
        for (int value : uniformElementSizes) if (value == 0 || value < -1) return false;
        for (int value : uniformLocations) if (value < -1) return false;
        for (int value : uniformArraySizes) if (value <= 0) return false;
        for (int value : uniformBlockIndices) if (value < -1) return false;
        for (int value : uniformOffsets) if (value < -1) return false;
        for (int value : uniformArrayStrides) if (value < -1) return false;
        for (int value : uniformMatrixStrides) if (value < -1) return false;
        for (int value : uniformRowMajor) if (value < 0 || value > 1) return false;
        for (int index = 0; index < uniformNames.length; index++) {
            if (uniformBlockIndices[index] >= 0
                    && (uniformOffsets[index] < 0 || uniformElementSizes[index] <= 0)) return false;
        }
        for (int value : stageInputLocations) if (value < -1) return false;
        for (int value : stageOutputLocations) if (value < -1) return false;
        for (int value : stageInputInterpolation) if (value < 0) return false;
        for (int value : stageOutputInterpolation) if (value < 0) return false;
        return true;
    }

    /** Returns a new ABI fact after source-backed interpolation resolution. */
    public SemanticShaderInterface resolveInterpolation(int[] inputInterpolation, int[] outputInterpolation) {
        return new SemanticShaderInterface(uniformNames, uniformLocations, uniformTypes, uniformArraySizes,
                uniformBlockIndices, uniformOffsets, uniformArrayStrides, uniformMatrixStrides, uniformRowMajor,
                uniformElementSizes, attributeNames, attributeLocations,
                attributeTypes, stageInputNames, stageInputLocations, stageInputTypes, inputInterpolation,
                stageOutputNames, stageOutputLocations, stageOutputTypes, outputInterpolation,
                pushConstantBytes, pushConstantKnown, fingerprint, uniformBlockNames, uniformBlockSizes);
    }

    public long stableHash() {
        long value = fingerprint;
        value = mix(value ^ Arrays.hashCode(uniformNames));
        value = mix(value ^ Arrays.hashCode(uniformLocations));
        value = mix(value ^ Arrays.hashCode(uniformTypes));
        value = mix(value ^ Arrays.hashCode(uniformArraySizes));
        value = mix(value ^ Arrays.hashCode(uniformBlockIndices));
        value = mix(value ^ Arrays.hashCode(uniformOffsets));
        value = mix(value ^ Arrays.hashCode(uniformArrayStrides));
        value = mix(value ^ Arrays.hashCode(uniformMatrixStrides));
        value = mix(value ^ Arrays.hashCode(uniformRowMajor));
        value = mix(value ^ Arrays.hashCode(uniformElementSizes));
        value = mix(value ^ Arrays.hashCode(attributeNames));
        value = mix(value ^ Arrays.hashCode(attributeLocations));
        value = mix(value ^ Arrays.hashCode(attributeTypes));
        value = mix(value ^ Arrays.hashCode(stageInputNames));
        value = mix(value ^ Arrays.hashCode(stageInputLocations));
        value = mix(value ^ Arrays.hashCode(stageInputTypes));
        value = mix(value ^ Arrays.hashCode(stageInputInterpolation));
        value = mix(value ^ Arrays.hashCode(stageOutputNames));
        value = mix(value ^ Arrays.hashCode(stageOutputLocations));
        value = mix(value ^ Arrays.hashCode(stageOutputTypes));
        value = mix(value ^ Arrays.hashCode(stageOutputInterpolation));
        value = mix(value ^ Arrays.hashCode(uniformBlockNames));
        value = mix(value ^ Arrays.hashCode(uniformBlockSizes));
        return mix(value ^ pushConstantBytes ^ (pushConstantKnown ? 1L : 0L));
    }

    /**
     * Returns the exact byte end of the active members read from a linked
     * uniform block. The GL block data size is deliberately not used here:
     * it includes inactive-member and std140 tail padding that the shader
     * cannot read. A negative result means the linked layout is incomplete.
     * A zero result means the named block has no active members and is a
     * real no-op for the current linked program.
     */
    public long uniformBlockReadSize(String blockName) {
        if (blockName == null) return -1L;
        int blockIndex = -1;
        for (int index = 0; index < uniformBlockNames.length; index++) {
            if (blockName.equals(uniformBlockNames[index])) {
                blockIndex = index;
                break;
            }
        }
        if (blockIndex < 0) return 0L;
        long end = 0L;
        boolean hasMember = false;
        for (int index = 0; index < uniformNames.length; index++) {
            if (uniformBlockIndices[index] != blockIndex) continue;
            hasMember = true;
            int offset = uniformOffsets[index];
            int elementSize = uniformElementSizes[index];
            int arraySize = uniformArraySizes[index];
            int arrayStride = uniformArrayStrides[index];
            if (offset < 0 || elementSize <= 0 || arraySize <= 0
                    || (arraySize > 1 && arrayStride <= 0)) return -1L;
            try {
                long memberEnd = Math.addExact(offset,
                        Math.addExact(Math.multiplyExact((long)Math.max(0, arraySize - 1), arrayStride),
                                elementSize));
                end = Math.max(end, memberEnd);
            } catch (ArithmeticException overflow) {
                return -1L;
            }
        }
        return hasMember ? end : 0L;
    }

    private static String[] strings(String[] values) { return values == null ? new String[0] : values.clone(); }
    private static int[] ints(int[] values) { return values == null ? new int[0] : values.clone(); }
    private static int[] fill(String[] values, int value) {
        int[] result = new int[values == null ? 0 : values.length];
        Arrays.fill(result, value);
        return result;
    }
    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }
}
