package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;

/** Regression oracle for the native linked-program resource-query ABI. */
public final class ShaderInterfaceCaptureSelfTest {
    private ShaderInterfaceCaptureSelfTest() {
    }

    public static void main(String[] args) {
        verifyLengthAndValuesUseTheirNativePositions();
        verifyIncompleteNativeResultsFailClosed();
        verifyUniformBlockQueryUsesOnlySupportedProperties();
        System.out.println("SHADER_INTERFACE_CAPTURE_OK");
    }

    private static void verifyLengthAndValuesUseTheirNativePositions() {
        int[] properties = {0x92FA, 0x92FB, 0x930E};
        int[] reflected = ShaderInterfaceCapture.resourceValues(17, 0x92E1, 3, properties,
                (programId, interfaceKind, index, propertyBuffer, resultLength, values) -> {
                    require(programId == 17 && interfaceKind == 0x92E1 && index == 3,
                            "query identity changed");
                    require(resultLength.capacity() == 1, "result length is not a scalar output");
                    require(values.capacity() == properties.length, "parameter output was truncated");
                    for (int i = 0; i < properties.length; i++) {
                        require(propertyBuffer.get(i) == properties[i], "property order changed");
                        values.put(i, 100 + i);
                    }
                    resultLength.put(0, properties.length);
                });
        require(Arrays.equals(reflected, new int[]{100, 101, 102}), "reflected values changed");
    }

    private static void verifyIncompleteNativeResultsFailClosed() {
        boolean rejected = false;
        try {
            ShaderInterfaceCapture.resourceValues(1, 2, 0, new int[]{3, 4},
                    (programId, interfaceKind, index, properties, resultLength, values) -> {
                        values.put(0, 9);
                        resultLength.put(0, 1);
                    });
        } catch (IllegalStateException expected) {
            rejected = expected.getMessage().contains("incomplete linked resource reflection");
        }
        require(rejected, "partial linked reflection did not fail closed");
    }

    private static void verifyUniformBlockQueryUsesOnlySupportedProperties() {
        int[] properties = ShaderInterfaceCapture.uniformBlockResourceProperties();
        require(properties.length == 3, "uniform block query property count changed");
        require(!contains(properties, org.lwjgl.opengl.GL43C.GL_ARRAY_SIZE),
                "GL_UNIFORM_BLOCK query must not use GL_ARRAY_SIZE");
        require(contains(properties, org.lwjgl.opengl.GL43C.GL_BUFFER_DATA_SIZE),
                "uniform block byte size is not reflected");
    }

    private static boolean contains(int[] values, int expected) {
        for (int value : values) if (value == expected) return true;
        return false;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
