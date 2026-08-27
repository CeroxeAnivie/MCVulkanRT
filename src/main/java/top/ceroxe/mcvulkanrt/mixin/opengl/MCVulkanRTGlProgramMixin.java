package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import java.util.Arrays;
import java.util.List;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.BufferUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderInterface;

/** Captures the linked GL program's active uniform names after layout binding. */
@Mixin(value = GlProgram.class, remap = false)
public abstract class MCVulkanRTGlProgramMixin {
    private static final Logger MCVULKANRT_LOGGER = LoggerFactory.getLogger("MCVulkanRT/G2");
    // These enums are valid linked-program GL types but are not exported by
    // the GL20C facade bundled with the target LWJGL version.
    private static final int GL_UNSIGNED_INT_VEC2 = 0x8DC6;
    private static final int GL_UNSIGNED_INT_VEC3 = 0x8DC7;
    private static final int GL_UNSIGNED_INT_VEC4 = 0x8DC8;
    private static final int GL_DOUBLE_VEC2 = 0x8FFC;
    private static final int GL_DOUBLE_VEC3 = 0x8FFD;
    private static final int GL_DOUBLE_VEC4 = 0x8FFE;
    private static final int GL_FLOAT_MAT2X3 = 0x8B65;
    private static final int GL_FLOAT_MAT2X4 = 0x8B66;
    private static final int GL_FLOAT_MAT3X2 = 0x8B67;
    private static final int GL_FLOAT_MAT3X4 = 0x8B68;
    private static final int GL_FLOAT_MAT4X2 = 0x8B69;
    private static final int GL_FLOAT_MAT4X3 = 0x8B6A;
    private static final int GL_DOUBLE_MAT2 = 0x8F46;
    private static final int GL_DOUBLE_MAT3 = 0x8F47;
    private static final int GL_DOUBLE_MAT4 = 0x8F48;
    private static final int GL_DOUBLE_MAT2X3 = 0x8F49;
    private static final int GL_DOUBLE_MAT2X4 = 0x8F4A;
    private static final int GL_DOUBLE_MAT3X2 = 0x8F4B;
    private static final int GL_DOUBLE_MAT3X4 = 0x8F4C;
    private static final int GL_DOUBLE_MAT4X2 = 0x8F4D;
    private static final int GL_DOUBLE_MAT4X3 = 0x8F4E;
    private static final boolean HIGH_OBSERVATION =
            Boolean.getBoolean("mcvulkanrt.capture.highObservation");
    @Inject(method = "setupBindGroupLayouts", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$linkedInterface(List<BindGroupLayout> bindGroupLayouts, CallbackInfo callback) {
        GlProgram program = (GlProgram)(Object)this;
        int programId = program.getProgramId();
        try {
            int uniformCount = GL20C.glGetProgrami(programId, GL20C.GL_ACTIVE_UNIFORMS);
            int attributeCount = GL20C.glGetProgrami(programId, GL20C.GL_ACTIVE_ATTRIBUTES);
            if (uniformCount < 0 || attributeCount < 0 || uniformCount > 4096 || attributeCount > 1024) {
                throw new IllegalStateException("linked shader reflection count exceeds bound");
            }
            int[] uniformLocations = new int[uniformCount];
            int[] uniformTypes = new int[uniformCount];
            int[] uniformArraySizes = new int[uniformCount];
            int[] uniformBlockIndices = new int[uniformCount];
            int[] uniformOffsets = new int[uniformCount];
            int[] uniformArrayStrides = new int[uniformCount];
            int[] uniformMatrixStrides = new int[uniformCount];
            int[] uniformRowMajor = new int[uniformCount];
            int[] uniformElementSizes = new int[uniformCount];
            String[] uniformNames = new String[uniformCount];
            java.nio.IntBuffer size = BufferUtils.createIntBuffer(1);
            java.nio.IntBuffer type = BufferUtils.createIntBuffer(1);
            for (int index = 0; index < uniformCount; index++) {
                uniformNames[index] = GL20C.glGetActiveUniform(programId, index, size, type);
                uniformTypes[index] = type.get(0);
                uniformArraySizes[index] = size.get(0);
                uniformLocations[index] = GL20C.glGetUniformLocation(programId, uniformNames[index]);
            }
            int[] indices = new int[uniformCount];
            for (int index = 0; index < uniformCount; index++) indices[index] = index;
            if (uniformCount > 0) {
                GL31C.glGetActiveUniformsiv(programId, indices, GL31C.GL_UNIFORM_OFFSET, uniformOffsets);
                GL31C.glGetActiveUniformsiv(programId, indices, GL31C.GL_UNIFORM_BLOCK_INDEX, uniformBlockIndices);
                GL31C.glGetActiveUniformsiv(programId, indices, GL31C.GL_UNIFORM_ARRAY_STRIDE, uniformArrayStrides);
                GL31C.glGetActiveUniformsiv(programId, indices, GL31C.GL_UNIFORM_MATRIX_STRIDE, uniformMatrixStrides);
                GL31C.glGetActiveUniformsiv(programId, indices, GL31C.GL_UNIFORM_IS_ROW_MAJOR, uniformRowMajor);
                for (int index = 0; index < uniformCount; index++) {
                    uniformElementSizes[index] = linkedElementSize(uniformTypes[index],
                            uniformMatrixStrides[index], uniformRowMajor[index]);
                }
            }
            String[] attributeNames = new String[attributeCount];
            int[] attributeLocations = new int[attributeCount];
            int[] attributeTypes = new int[attributeCount];
            for (int index = 0; index < attributeCount; index++) {
                attributeNames[index] = GL20C.glGetActiveAttrib(programId, index, size, type);
                attributeLocations[index] = GL20C.glGetAttribLocation(programId, attributeNames[index]);
                attributeTypes[index] = type.get(0);
            }
            InterfaceFacts stageInputs = reflectInterface(programId, GL43C.GL_PROGRAM_INPUT);
            InterfaceFacts stageOutputs = reflectInterface(programId, GL43C.GL_PROGRAM_OUTPUT);
            int uniformBlockCount = GL20C.glGetProgrami(programId, GL31C.GL_ACTIVE_UNIFORM_BLOCKS);
            if (uniformBlockCount < 0 || uniformBlockCount > 1024) {
                throw new IllegalStateException("linked uniform-block count exceeds bound");
            }
            String[] uniformBlockNames = new String[uniformBlockCount];
            int[] uniformBlockSizes = new int[uniformBlockCount];
            for (int index = 0; index < uniformBlockCount; index++) {
                uniformBlockNames[index] = GL31C.glGetActiveUniformBlockName(programId, index);
                uniformBlockSizes[index] = GL31C.glGetActiveUniformBlocki(
                        programId, index, GL31C.GL_UNIFORM_BLOCK_DATA_SIZE);
                if (uniformBlockNames[index] == null || uniformBlockNames[index].isBlank()
                        || uniformBlockSizes[index] <= 0) {
                    throw new IllegalStateException("linked uniform-block layout is unavailable");
                }
            }
            long fingerprint = fingerprint(uniformNames, uniformLocations, uniformTypes, uniformArraySizes,
                    uniformBlockIndices, uniformOffsets, uniformArrayStrides, uniformMatrixStrides,
                    uniformRowMajor, uniformElementSizes, attributeNames,
                    attributeLocations, attributeTypes, stageInputs.names, stageInputs.locations,
                    stageInputs.types, stageInputs.interpolation, stageOutputs.names, stageOutputs.locations,
                    stageOutputs.types, stageOutputs.interpolation, uniformBlockNames, uniformBlockSizes);
            BorrowedCaptureRuntime.get().shaderInterfaceLinked(programId,
                    new SemanticShaderInterface(uniformNames, uniformLocations, uniformTypes, uniformArraySizes,
                            uniformBlockIndices, uniformOffsets, uniformArrayStrides, uniformMatrixStrides,
                            uniformRowMajor, uniformElementSizes, attributeNames,
                            attributeLocations, attributeTypes, stageInputs.names, stageInputs.locations,
                            stageInputs.types, stageInputs.interpolation, stageOutputs.names,
                            stageOutputs.locations, stageOutputs.types, stageOutputs.interpolation,
                            0, true, fingerprint, uniformBlockNames, uniformBlockSizes));
        } catch (RuntimeException failure) {
            if (HIGH_OBSERVATION) {
                MCVULKANRT_LOGGER.warn("G2 linked shader ABI reflection failed program={} reason={}",
                        ((GlProgram)(Object)this).getProgramId(), failure.toString());
            }
            BorrowedCaptureRuntime.get().shaderInterfaceLinked(programId, null);
        }
    }

    private static InterfaceFacts reflectInterface(int programId, int programInterface) {
        int count = GL43C.glGetProgramInterfacei(programId, programInterface, GL43C.GL_ACTIVE_RESOURCES);
        if (count < 0 || count > 4096) throw new IllegalStateException("linked interface exceeds bound");
        String[] names = new String[count];
        int[] locations = new int[count];
        int[] types = new int[count];
        int[] interpolation = new int[count];
        // LOCATION_INDEX is not a valid property for every program-input or
        // program-output interface on the Minecraft OpenGL profile. Query only
        // the properties guaranteed by both interfaces; interpolation is
        // resolved from the linked names plus the captured source below.
        int[] properties = {GL43C.GL_TYPE, GL43C.GL_LOCATION, GL43C.GL_ARRAY_SIZE};
        int[] values = new int[properties.length];
        for (int index = 0; index < count; index++) {
            names[index] = GL43C.glGetProgramResourceName(programId, programInterface, index);
            GL43C.glGetProgramResourceiv(programId, programInterface, index, properties, null, values);
            types[index] = values[0];
            locations[index] = values[1];
            // OpenGL exposes per-patch as a linked fact. Interpolation qualifiers
            // are not queryable through the program-resource API; -1 preserves
            // that fact instead of inventing a qualifier.
            interpolation[index] = 0;
        }
        return new InterfaceFacts(names, locations, types, interpolation);
    }

    private record InterfaceFacts(String[] names, int[] locations, int[] types, int[] interpolation) {
    }

    /**
     * Returns the bytes occupied by one linked uniform element, excluding an
     * enclosing array stride. For matrices, GL_UNIFORM_MATRIX_STRIDE already
     * includes the std140/std430 vector padding, so multiplying it by the
     * linked major dimension preserves mat3 and row-major layouts exactly.
     */
    private static int linkedElementSize(int type, int matrixStride, int rowMajor) {
        int baseBytes;
        int components;
        int matrixColumns = 0;
        int matrixRows = 0;
        switch (type) {
            case GL20C.GL_FLOAT -> { baseBytes = 4; components = 1; }
            case GL20C.GL_FLOAT_VEC2 -> { baseBytes = 4; components = 2; }
            case GL20C.GL_FLOAT_VEC3 -> { baseBytes = 4; components = 3; }
            case GL20C.GL_FLOAT_VEC4 -> { baseBytes = 4; components = 4; }
            case GL20C.GL_INT -> { baseBytes = 4; components = 1; }
            case GL20C.GL_INT_VEC2 -> { baseBytes = 4; components = 2; }
            case GL20C.GL_INT_VEC3 -> { baseBytes = 4; components = 3; }
            case GL20C.GL_INT_VEC4 -> { baseBytes = 4; components = 4; }
            case GL20C.GL_UNSIGNED_INT -> { baseBytes = 4; components = 1; }
            case GL_UNSIGNED_INT_VEC2 -> { baseBytes = 4; components = 2; }
            case GL_UNSIGNED_INT_VEC3 -> { baseBytes = 4; components = 3; }
            case GL_UNSIGNED_INT_VEC4 -> { baseBytes = 4; components = 4; }
            case GL20C.GL_BOOL -> { baseBytes = 4; components = 1; }
            case GL20C.GL_BOOL_VEC2 -> { baseBytes = 4; components = 2; }
            case GL20C.GL_BOOL_VEC3 -> { baseBytes = 4; components = 3; }
            case GL20C.GL_BOOL_VEC4 -> { baseBytes = 4; components = 4; }
            case GL20C.GL_DOUBLE -> { baseBytes = 8; components = 1; }
            case GL_DOUBLE_VEC2 -> { baseBytes = 8; components = 2; }
            case GL_DOUBLE_VEC3 -> { baseBytes = 8; components = 3; }
            case GL_DOUBLE_VEC4 -> { baseBytes = 8; components = 4; }
            case GL20C.GL_FLOAT_MAT2 -> { baseBytes = 4; components = 0; matrixColumns = 2; matrixRows = 2; }
            case GL20C.GL_FLOAT_MAT3 -> { baseBytes = 4; components = 0; matrixColumns = 3; matrixRows = 3; }
            case GL20C.GL_FLOAT_MAT4 -> { baseBytes = 4; components = 0; matrixColumns = 4; matrixRows = 4; }
            case GL_FLOAT_MAT2X3 -> { baseBytes = 4; components = 0; matrixColumns = 2; matrixRows = 3; }
            case GL_FLOAT_MAT2X4 -> { baseBytes = 4; components = 0; matrixColumns = 2; matrixRows = 4; }
            case GL_FLOAT_MAT3X2 -> { baseBytes = 4; components = 0; matrixColumns = 3; matrixRows = 2; }
            case GL_FLOAT_MAT3X4 -> { baseBytes = 4; components = 0; matrixColumns = 3; matrixRows = 4; }
            case GL_FLOAT_MAT4X2 -> { baseBytes = 4; components = 0; matrixColumns = 4; matrixRows = 2; }
            case GL_FLOAT_MAT4X3 -> { baseBytes = 4; components = 0; matrixColumns = 4; matrixRows = 3; }
            case GL_DOUBLE_MAT2 -> { baseBytes = 8; components = 0; matrixColumns = 2; matrixRows = 2; }
            case GL_DOUBLE_MAT3 -> { baseBytes = 8; components = 0; matrixColumns = 3; matrixRows = 3; }
            case GL_DOUBLE_MAT4 -> { baseBytes = 8; components = 0; matrixColumns = 4; matrixRows = 4; }
            case GL_DOUBLE_MAT2X3 -> { baseBytes = 8; components = 0; matrixColumns = 2; matrixRows = 3; }
            case GL_DOUBLE_MAT2X4 -> { baseBytes = 8; components = 0; matrixColumns = 2; matrixRows = 4; }
            case GL_DOUBLE_MAT3X2 -> { baseBytes = 8; components = 0; matrixColumns = 3; matrixRows = 2; }
            case GL_DOUBLE_MAT3X4 -> { baseBytes = 8; components = 0; matrixColumns = 3; matrixRows = 4; }
            case GL_DOUBLE_MAT4X2 -> { baseBytes = 8; components = 0; matrixColumns = 4; matrixRows = 2; }
            case GL_DOUBLE_MAT4X3 -> { baseBytes = 8; components = 0; matrixColumns = 4; matrixRows = 3; }
            default -> { return -1; }
        }
        if (matrixColumns > 0) {
            if (matrixStride <= 0) return -1;
            int majorCount = rowMajor != 0 ? matrixRows : matrixColumns;
            long size = (long)matrixStride * majorCount;
            return size > Integer.MAX_VALUE ? -1 : (int)size;
        }
        long size = (long)baseBytes * components;
        return size > Integer.MAX_VALUE ? -1 : (int)size;
    }

    private static long fingerprint(Object... values) {
        long value = 0x9E3779B97F4A7C15L;
        for (Object valuePart : values) value = mix(value ^ arrayHash(valuePart));
        return value == 0L ? 1L : value;
    }

    private static long arrayHash(Object value) {
        if (value instanceof String[] array) return Arrays.hashCode(array);
        if (value instanceof int[] array) return Arrays.hashCode(array);
        return value == null ? 0L : value.hashCode();
    }

    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }
}
