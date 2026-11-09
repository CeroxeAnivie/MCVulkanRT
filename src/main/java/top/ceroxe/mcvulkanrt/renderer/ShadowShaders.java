package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import top.ceroxe.rt.renderer.api.SceneShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderStage;

/** Public scene shaders; compilation and binding validation belong to the API. */
public final class ShadowShaders {
    private ShadowShaders() {}
    public static SceneShaderProgram program() { return Program.INSTANCE; }
    private static final class Program {
        static final SceneShaderProgram INSTANCE = SceneShaderProgram.builder()
                .shader(ShaderStage.RAY_GENERATION, read("terrain_shadow.rgen"))
                .shader(ShaderStage.RAY_MISS, read("terrain_shadow.rmiss"))
                .shader(ShaderStage.RAY_CLOSEST_HIT, read("terrain_shadow.rchit"))
                .shader(ShaderStage.RAY_ANY_HIT, read("terrain_shadow.rahit"))
                .dataBindingCount(4).build();
    }
    private static String read(String name) {
        String path = "assets/mcvulkanrt/rt/" + name;
        try (var stream = ShadowShaders.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) throw new IllegalStateException("Missing shader: " + path);
            String source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            for (String include : new String[]{"terrain_payload.glsl", "terrain_surfaces.glsl", "terrain_lightmap.glsl", "terrain_coverage.glsl"}) {
                String directive = "#include \"" + include + "\"";
                if (source.contains(directive)) source = source.replace(directive, read(include));
            }
            source=source.replace("#define TERRAIN_COVERAGE_FILTER 1", "#define TERRAIN_COVERAGE_FILTER "
                    +(Boolean.getBoolean("mcvulkanrt.disableCoverageFilter")?"0":"1"));
            return source;
        } catch (IOException failure) { throw new IllegalStateException("Could not read shader: " + path, failure); }
    }
}
