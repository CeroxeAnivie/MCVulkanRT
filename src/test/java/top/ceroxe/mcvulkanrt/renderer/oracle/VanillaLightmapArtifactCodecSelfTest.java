package top.ceroxe.mcvulkanrt.renderer.oracle;

import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.util.Arrays;

public final class VanillaLightmapArtifactCodecSelfTest {
    private VanillaLightmapArtifactCodecSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        int[] expected = new int[VanillaLightmapLut.ENTRY_COUNT];
        for (int index = 0; index < expected.length; index++) expected[index] = 0xff00_0000 | index;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        VanillaLightmapArtifactCodec.write(expected, output);
        byte[] bytes = output.toByteArray();
        require(Arrays.equals(expected, VanillaLightmapArtifactCodec.read(new ByteArrayInputStream(bytes))),
                "Vanilla lightmap artifact must round-trip exactly");
        try {
            VanillaLightmapArtifactCodec.read(new ByteArrayInputStream(Arrays.copyOf(bytes, bytes.length - 1)));
            throw new AssertionError("truncated lightmap artifact must fail");
        } catch (EOFException expectedFailure) {
            // Exact truncation signal is part of the transport contract.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
