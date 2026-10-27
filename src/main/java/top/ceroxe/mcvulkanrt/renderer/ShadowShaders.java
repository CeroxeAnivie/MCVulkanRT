package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import top.ceroxe.rt.renderer.api.SceneShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderStage;

/** Build-compiled shaders; the API validates the public scene binding contract. */
public final class ShadowShaders {
    private ShadowShaders() {}
    public static SceneShaderProgram program() { return Program.INSTANCE; }
    private static final class Program {
        static final SceneShaderProgram INSTANCE = SceneShaderProgram.builder()
                .spirv(ShaderStage.RAY_GENERATION, binary("terrain_shadow.rgen"))
                .spirv(ShaderStage.RAY_MISS, binary("terrain_shadow.rmiss"))
                .spirv(ShaderStage.RAY_CLOSEST_HIT, binary("terrain_shadow.rchit"))
                .spirv(ShaderStage.RAY_ANY_HIT, binary("terrain_shadow.rahit"))
                .dataBindingCount(4).build();
    }
    private static byte[] binary(String name) {
        String path = "assets/mcvulkanrt/rt/spv/" + name + ".spv";
        try (var stream = ShadowShaders.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) throw new IllegalStateException("Missing build-compiled shader: " + path);
            return stream.readAllBytes();
        } catch (IOException failure) { throw new IllegalStateException("Could not read shader: " + path, failure); }
    }
}
