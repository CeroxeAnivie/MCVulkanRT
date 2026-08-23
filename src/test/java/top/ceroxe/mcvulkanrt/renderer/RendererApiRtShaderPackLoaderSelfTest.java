package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;

/** Verifies bounded manifest loading and strict fail-closed shader-pack admission. */
public final class RendererApiRtShaderPackLoaderSelfTest {
    private RendererApiRtShaderPackLoaderSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("mcvulkanrt-pack-");
        try {
            for (String name : List.of("raygen.spv", "miss.spv", "closest.spv", "closest2.spv")) {
                Files.write(root.resolve(name), minimalSpirv());
            }
            PipelineState captured = capturedPipeline("void main() {}\n");
            PipelineState capturedSecond = capturedPipeline("void main() { gl_Position = vec4(1.0); }\n");
            String key = SpirvProgramKey.from(captured).sha256();
            String secondKey = SpirvProgramKey.from(capturedSecond).sha256();
            String manifest = "version=1\n"
                    + "identity=test-pack\n"
                    + "entries=" + key + "," + secondKey + "\n"
                    + entry(key, "closest.spv") + entry(secondKey, "closest2.spv");
            Path manifestPath = root.resolve("pack.properties");
            Files.writeString(manifestPath, manifest);
            RendererApiRtShaderPack pack = RendererApiRtShaderPackLoader.load(manifestPath);
            require(pack.size() == 2, "manifest did not load exactly two entries");
            var resolved = pack.resolve(captured).orElseThrow(() ->
                    new AssertionError("loaded pack did not resolve captured content"));
            require(resolved.geometryBinding().isPresent(), "manifest geometry ABI was not retained");
            var resolvedSecond = pack.resolve(capturedSecond).orElseThrow(() ->
                    new AssertionError("loaded pack did not resolve second captured content"));
            require(resolved.pipeline() == resolvedSecond.pipeline(),
                    "multiple captured pipelines were not unified into one RT dispatch pipeline");
            require(Set.of(resolved.shaderBindingTableRecordOffset(),
                            resolvedSecond.shaderBindingTableRecordOffset()).equals(Set.of(0, 1)),
                    "hit-group records were not assigned deterministically");

            Files.writeString(manifestPath, manifest.replace("raygen.spv", "../raygen.spv"));
            expectFailure(() -> RendererApiRtShaderPackLoader.load(manifestPath), "path escape accepted");
        } finally {
            try (var paths = Files.walk(root)) {
                paths.sorted((left, right) -> right.compareTo(left)).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception failure) {
                        throw new RuntimeException(failure);
                    }
                });
            }
        }
        System.out.println("RENDERER_API_RT_SHADER_PACK_LOADER_OK");
    }

    private static byte[] minimalSpirv() {
        ByteBuffer value = ByteBuffer.allocate(20).order(ByteOrder.nativeOrder());
        value.putInt(RendererApiSpirvModuleLoader.SPIRV_MAGIC).putInt(0).putInt(0).putInt(0).putInt(0);
        return value.array();
    }

    private static String entry(String key, String closestHit) {
        return "entry." + key + ".raygen=raygen.spv\n"
                + "entry." + key + ".miss=miss.spv\n"
                + "entry." + key + ".closestHit=" + closestHit + "\n"
                + "entry." + key + ".bindings="
                + "0:0|READ_WRITE_STORAGE_TEXTURE|1|RAY_GENERATION,RAY_MISS,RAY_CLOSEST_HIT|false;"
                + "0:1|ACCELERATION_STRUCTURE|1|RAY_GENERATION,RAY_MISS,RAY_CLOSEST_HIT|false;"
                + "0:5|READ_ONLY_STORAGE_BUFFER|1|RAY_CLOSEST_HIT|false;"
                + "0:6|READ_ONLY_STORAGE_BUFFER|1|RAY_CLOSEST_HIT|false;"
                + "0:7|READ_ONLY_STORAGE_BUFFER|1|RAY_CLOSEST_HIT|false\n"
                + "entry." + key + ".outputBinding=0:0\n"
                + "entry." + key + ".accelerationStructureBinding=0:1\n"
                + "entry." + key + ".position=0|Position|0\n"
                + "entry." + key + ".geometry=0:5|0:6|0:7\n"
                + "entry." + key + ".recursionDepth=1\n"
                + "entry." + key + ".pushConstantBytes=0\n";
    }

    private static PipelineState capturedPipeline(String fragmentSource) {
        PipelineState.ShaderProgram shaders = new PipelineState.ShaderProgram(
                "captured-vertex", "captured-fragment", "main", "main", Optional.of("void main() {}"),
                Optional.of(fragmentSource), Map.of(), Set.of(), List.of(),
                Optional.of(new PipelineState.ShaderInterface(List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), Optional.empty())));
        return new PipelineState("captured", shaders,
                List.of(new PipelineState.VertexBinding(0, new VertexLayout(12, 0,
                        List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGB32_FLOAT))))),
                PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, false,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty());
    }

    private static void expectFailure(ThrowingRunnable action, String detail) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(detail);
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
