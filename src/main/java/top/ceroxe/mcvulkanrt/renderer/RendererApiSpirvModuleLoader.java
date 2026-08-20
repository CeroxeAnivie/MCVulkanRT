package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Bounded startup-time loader for complete native-order SPIR-V modules. */
public final class RendererApiSpirvModuleLoader {
    public static final int SPIRV_MAGIC = 0x07230203;
    public static final int DEFAULT_MAXIMUM_BYTES = 64 * 1024 * 1024;

    private RendererApiSpirvModuleLoader() {
    }

    /**
     * Reads one module once into a direct native-order buffer. This is an initialization operation,
     * never a per-frame path; the API's ShaderModule performs the final module/reflection check.
     */
    public static ByteBuffer load(Path path) throws IOException {
        return load(path, DEFAULT_MAXIMUM_BYTES);
    }

    public static ByteBuffer load(Path path, int maximumBytes) throws IOException {
        Objects.requireNonNull(path, "path");
        if (maximumBytes < 20 || (maximumBytes & 3) != 0) {
            throw new IllegalArgumentException("maximum SPIR-V size must be aligned and at least a header");
        }
        long size = Files.size(path);
        if (size < 20L || size > maximumBytes || (size & 3L) != 0L) {
            throw new IllegalArgumentException("SPIR-V file has an invalid bounded size: " + path);
        }
        byte[] bytes = Files.readAllBytes(path);
        if (bytes.length != size) throw new IOException("SPIR-V file changed while it was read: " + path);
        ByteBuffer module = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
        module.put(bytes).flip();
        if (module.getInt(0) != SPIRV_MAGIC) throw new IllegalArgumentException("SPIR-V magic word is missing: " + path);
        return module;
    }
}
