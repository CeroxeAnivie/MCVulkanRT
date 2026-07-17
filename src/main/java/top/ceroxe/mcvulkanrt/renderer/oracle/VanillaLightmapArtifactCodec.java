package top.ceroxe.mcvulkanrt.renderer.oracle;

import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

/** Versioned transport for the exact 16x16 RGBA8 Vanilla lightmap used by one frame. */
public final class VanillaLightmapArtifactCodec {
    private static final int MAGIC = 0x4D434C4D; // MCLM
    private static final int VERSION = 1;

    private VanillaLightmapArtifactCodec() {
    }

    public static void write(int[] packedRgba8, OutputStream output) throws IOException {
        Objects.requireNonNull(packedRgba8, "packedRgba8");
        if (packedRgba8.length != VanillaLightmapLut.ENTRY_COUNT) {
            throw new IllegalArgumentException("lightmap artifact must contain 256 RGBA8 entries");
        }
        DataOutputStream data = new DataOutputStream(Objects.requireNonNull(output, "output"));
        data.writeInt(MAGIC);
        data.writeInt(VERSION);
        for (int rgba8 : packedRgba8) data.writeInt(rgba8);
        data.flush();
    }

    public static int[] read(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(Objects.requireNonNull(input, "input"));
        if (data.readInt() != MAGIC) throw new IOException("not an MCVulkanRT Vanilla lightmap artifact");
        if (data.readInt() != VERSION) throw new IOException("unsupported Vanilla lightmap artifact version");
        int[] packed = new int[VanillaLightmapLut.ENTRY_COUNT];
        for (int index = 0; index < packed.length; index++) packed[index] = data.readInt();
        return packed;
    }
}
