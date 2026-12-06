package top.ceroxe.mcvulkanrt.shaders;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.lwjgl.util.shaderc.Shaderc.*;

/** Builds all supported display variants without a game process or GPU. */
public final class OfflineShaders {
    private static final Pattern VERSION = Pattern.compile("(?m)^#version [^\\r\\n]+\\R");
    private static final Pattern IMPORT = Pattern.compile("(?m)^#moj_import <(minecraft|mcvulkanrt):([a-z_.]+)>\\R");
    private static final Pattern INTERFACE = Pattern.compile("(?m)^((?:flat )?)(in|out) [a-z0-9]+ (\\w+);");
    private static final Pattern SAMPLER = Pattern.compile("(?m)^uniform sampler2D (\\w+);");
    private static final Pattern BLOCK = Pattern.compile("(?m)^layout\\(std140\\) uniform (\\w+)");
    private final Path sources;
    private final Path output;
    private final ZipFile minecraft;
    private final Set<String> processedSources = new HashSet<>();
    private final long compiler;
    private String worldFog;

    private OfflineShaders(Path sources, Path output, ZipFile minecraft, long compiler) {
        this.sources = sources;
        this.output = output;
        this.minecraft = minecraft;
        this.compiler = compiler;
    }

    public static void main(String[] args) throws IOException {
        long compiler = shaderc_compiler_initialize();
        if (compiler == 0) throw new IllegalStateException("Could not initialize the build-time shader compiler");
        try (var minecraft = new ZipFile(args[2])) {
            Path output = Path.of(args[1]);
            clearOutput(output);
            var build = new OfflineShaders(Path.of(args[0]), output, minecraft, compiler);
            if (args[3].equals("benchmark")) {
                build.shader("shadow_reconstruct_before", "fsh");
            } else {
                build.mainShaders();
            }
            try (var files = Files.list(build.sources)) {
                var unbuilt = files.filter(Files::isRegularFile).map(path -> path.getFileName().toString())
                        .filter(name -> name.matches(".*\\.(vsh|fsh|comp)") && !build.processedSources.contains(name)).toList();
                if (!unbuilt.isEmpty()) throw new IllegalStateException("Unpackaged shader sources: " + unbuilt);
            }
        } finally {
            shaderc_compiler_release(compiler);
        }
    }

    private static void clearOutput(Path output) throws IOException {
        if (!Files.exists(output)) return;
        try (var paths = Files.walk(output)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    private void mainShaders() throws IOException {
        // Vanilla's shader loader and the packaged diffuse-receiver variant must use the same include.
        String vanillaFog = minecraftShader("include/fog.glsl");
        worldFog = requireReplace(vanillaFog, "float FogCloudsEnd;", "float FogCloudsEnd;\n    vec4 FogAirMedium;")
                .replace("total_fog_value(", "vanilla_total_fog_value(").replace("apply_fog(", "vanilla_apply_fog(")
                + '\n' + Files.readString(sources.resolve("display_color.glsl"), UTF_8)
                + '\n' + Files.readString(sources.resolve("air_fog.glsl"), UTF_8);
        Path fogResource = output.resolve("assets/minecraft/shaders/include/fog.glsl");
        Files.createDirectories(fogResource.getParent());
        Files.writeString(fogResource, worldFog, UTF_8);
        shader("screenquad", "vsh");
        for (String stage : List.of("cloud_layer", "cloud_resolve", "diffuse_fill", "highlight_filter", "highlight_resolve", "highlight_add", "image_finish")) shader(stage, "fsh");
        for (String stage : List.of("print_resolve", "sensor_meter", "sensor_integrate", "sensor_latch", "sensor_columns", "sensor_finish", "photo_optics")) shader(stage, "fsh");
        WeatherAtlas.write(output.resolve("assets/mcvulkanrt/textures/environment/weather.png"));
        shader("liquid_interior", "fsh");
        shader("liquid_composite", "fsh");
        shader("dielectric_composite", "vsh");
        shader("dielectric_composite", "fsh");
        shader("frame_generation_motion", "comp");
        for (var batch : List.<Map<String, String>>of(Map.of(),
                Map.of("BATCH_SECTIONS", Integer.toString(DisplayShaderLayout.LIQUID_BATCH_SECTIONS)))) {
            shader("liquid_boundary", "vsh", batch, Set.of());
            shader("liquid_boundary", "fsh", batch, Set.of());
            shader("liquid_boundary", "vsh", batch, Set.of("SURFACE_PASS"));
            shader("liquid_surface", "fsh", batch, Set.of("SURFACE_PASS"));
        }
        shader("optical_receiver", "fsh");
        for (var stage : List.of("vsh", "fsh")) {
            shader("terrain_diffuse_receiver", stage);
            shader("terrain_diffuse_receiver", stage, Map.of("ALPHA_CUTOUT", "0.5"), Set.of());
            shader("terrain_diffuse_receiver", stage, Map.of(), Set.of("DRY_RELIEF"));
            shader("terrain_diffuse_receiver", stage, Map.of("ALPHA_CUTOUT", "0.5"), Set.of("DRY_RELIEF"));
            shader("terrain_diffuse_receiver", stage, Map.of(), Set.of("DRY_RELIEF", "COLOR_ONLY"));
            shader("terrain_diffuse_receiver", stage, Map.of("ALPHA_CUTOUT", "0.5"), Set.of("DRY_RELIEF", "COLOR_ONLY"));
        }
        for (String gain : List.of("0", "1")) {
            for (String motion : List.of("0", "1")) {
                shader("shadow_reconstruct", "fsh", Map.of("FLOAT_GAIN", gain, "SHADOW_MOTION", motion), Set.of());
            }
            for (int mask = 0; mask < 16; mask++) {
                var defines = new HashMap<>(Map.of("FLOAT_GAIN", gain, "DEBUG_SPECULAR", bit(mask, 0),
                        "SHADOW_RECONSTRUCTION", bit(mask, 1), "DIRECTIONAL_SPECULAR", bit(mask, 2),
                        "SUN_PENUMBRA", bit(mask, 3),"OPTICAL_DIFFUSE","0"));
                shader("terrain_shadow", "fsh", defines, Set.of());
                if ((mask & 1) == 0) shader("terrain_shadow", "fsh", defines, Set.of("MINERAL_RECEIVER"));
                if (gain.equals("1") && (mask & 3) == 0) {
                    defines.put("OPTICAL_DIFFUSE", "1");
                    shader("terrain_shadow", "fsh", defines, Set.of());
                }
            }
        }
    }

    private static String bit(int mask, int shift) {
        return Integer.toString((mask >> shift) & 1);
    }

    private void shader(String name, String stage) throws IOException {
        shader(name, stage, Map.of(), Set.of());
    }

    private void shader(String name, String stage, Map<String, String> defines, Set<String> flags) throws IOException {
        String file = name + '.' + stage;
        String source;
        if (name.equals("screenquad")) {
            source = minecraftShader("core/" + file);
        } else if (name.equals("terrain_diffuse_receiver")) {
            source = diffuseTerrainShader(stage, minecraftShader("core/terrain." + stage));
        } else {
            source = Files.readString(sources.resolve(file), UTF_8);
            processedSources.add(file);
        }
        var imports = IMPORT.matcher(source);
        var expanded = new StringBuilder();
        while (imports.find()) {
            String include = imports.group(1).equals("minecraft")
                    ? minecraftShader("include/" + imports.group(2))
                    : Files.readString(sources.resolve(imports.group(2)), UTF_8);
            include = VERSION.matcher(include).replaceFirst("");
            imports.appendReplacement(expanded, Matcher.quoteReplacement(include + '\n'));
        }
        source = imports.appendTail(expanded).toString();
        compile("gl", name, stage, openGlSource(name, stage, source), defines, flags);
        if (!stage.equals("comp")) {
            compile("vk", name, stage, VERSION.matcher(source).replaceFirst("#version 450\n"), defines, flags);
        }
    }

    // Keep vanilla's texture filtering, discard and fog in the very same draw. The extra
    // target exports the linear diffuse material before vanilla bakes in its light map.
    private static String diffuseTerrainShader(String stage, String source) {
        if (stage.equals("vsh")) {
            source = requireReplace(source, "void main() {", "#moj_import <mcvulkanrt:plant_wind.glsl>\nvoid main() {");
            source = requireReplace(source, "    gl_Position =", "#if defined(DRY_RELIEF) && defined(ALPHA_CUTOUT)\n    pos.xz += stalkOffset(pos,UV0);\n#endif\n    gl_Position =");
            source = requireReplace(source, "out vec4 vertexColor;", "out vec4 vertexColor;\nout vec3 receiverTint;");
            source = requireReplace(source, "out vec3 receiverTint;", "out vec3 receiverTint;\n#ifdef DRY_RELIEF\nout vec3 dryPosition;\nout float drySkyLight;\n#endif");
            return requireReplace(source, "vertexColor = Color *", "#ifdef DRY_RELIEF\n    dryPosition = pos; drySkyLight = clamp(float(UV2.y) / 240., 0., 1.);\n#endif\n    receiverTint = Color.rgb;\n    vertexColor = Color *");
        }
        source = requireReplace(source, "in vec4 vertexColor;", "in vec4 vertexColor;\nin vec3 receiverTint;");
        source = requireReplace(source, "void main() {", "#moj_import <mcvulkanrt:dry_surface.glsl>\nvoid main() {\n#ifdef DRY_RELIEF\n    float dryLight, mineralLight; vec2 materialUv = drySurface(texCoord0, dryLight, mineralLight);\n#else\n    vec2 materialUv = texCoord0;\n#endif");
        source = source.replace("(Sampler0, texCoord0,", "(Sampler0, materialUv,");
        source = requireReplace(source, "out vec4 fragColor;", "layout(location=0) out vec4 fragColor;\n#ifndef COLOR_ONLY\nlayout(location=1) out vec4 receiverMaterial;\n#endif");
        source = requireReplace(source, "vec4 color = (UseRgss", "vec4 material = (UseRgss");
        source = requireReplace(source, ") * vertexColor;", ");\n    vec4 color = material * vertexColor;\n#ifdef DRY_RELIEF\n    color.rgb *= dryLight;\n#ifndef ALPHA_CUTOUT\n    color.rgb = rainFilm(color.rgb);\n#endif\n#endif");
        return requireReplace(source, "    fragColor = apply_fog", """
                    #ifndef COLOR_ONLY
                    vec3 base = mix(material.rgb / 12.92, pow((material.rgb + .055) / 1.055, vec3(2.4)), greaterThan(material.rgb, vec3(.04045)));
                    // Encode linear tint times linear texture into UNORM without losing dark tones.
                    float glow = 0.0;
                    #if defined(DRY_RELIEF) && !defined(ALPHA_CUTOUT)
                    glow = mineralLight * ChunkVisibility;
                    #endif
                    receiverMaterial = vec4(sqrt(base * receiverTint), glow);
                    #endif
                    fragColor = apply_fog""");
    }

    private static String requireReplace(String source, String original, String replacement) {
        if (!source.contains(original)) throw new IllegalStateException("Terrain shader build input changed at " + original);
        return source.replace(original, replacement);
    }

    private String minecraftShader(String path) throws IOException {
        if (worldFog != null && path.equals("include/fog.glsl")) return worldFog;
        var entry = minecraft.getEntry("assets/minecraft/shaders/" + path);
        if (entry == null) throw new IOException("Missing Minecraft shader build input: " + path);
        try (var input = minecraft.getInputStream(entry)) {
            return new String(input.readAllBytes(), UTF_8);
        }
    }

    private static String openGlSource(String name, String stage, String source) {
        if (stage.equals("comp")) return source;
        source = VERSION.matcher(source).replaceFirst("#version 450 core\n");
        var attributes = switch (name) {
            case "terrain_diffuse_receiver" -> List.of("Position", "Color", "UV0", "UV2");
            case "liquid_boundary" -> List.of("Position", "Extinction", "UV0", "Color", "Light", "Optics", "VolumePosition", "SurfaceSlope");
            case "dielectric_composite" -> List.of("Position");
            default -> List.<String>of();
        };
        var varyings = switch (name) {
            case "terrain_diffuse_receiver" -> List.of("sphericalVertexDistance", "cylindricalVertexDistance", "vertexColor", "texCoord0", "receiverTint", "dryPosition", "drySkyLight");
            case "liquid_boundary", "liquid_surface" -> List.of("extinction", "relativePosition", "fluidUv", "fluidColor",
                    "fluidLight", "fluidOptics", "surfaceSlope", "rasterPosition", "physicalPosition");
            case "dielectric_composite" -> List.of("viewPosition", "waterSurface");
            default -> List.of("texCoord");
        };
        source = INTERFACE.matcher(source).replaceAll(line -> {
            boolean vertex = stage.equals("vsh");
            boolean input = line.group(2).equals("in");
            int location = vertex && input ? slot(attributes, line.group(3))
                    : !vertex && !input ? 0 : slot(varyings, line.group(3));
            return Matcher.quoteReplacement("layout(location=" + location + ") " + line.group());
        });
        source = SAMPLER.matcher(source).replaceAll(line -> {
            int slot = DisplayShaderLayout.samplerSlot(line.group(1));
            if(slot<0)throw new IllegalArgumentException("No binary sampler slot for "+line.group(1));
            return Matcher.quoteReplacement("layout(location=" + slot + ", binding=" + slot + ") " + line.group());
        });
        return BLOCK.matcher(source).replaceAll(line -> "layout(std140, binding="
                + slot(DisplayShaderLayout.BLOCKS, line.group(1)) + ") uniform " + line.group(1));
    }

    private static int slot(List<String> names, String name) {
        int slot = names.indexOf(name);
        if (slot < 0) throw new IllegalArgumentException("No binary shader interface slot for " + name);
        return slot;
    }

    private void compile(String target, String name, String stage, String source,
                         Map<String, String> defines, Set<String> flags) throws IOException {
        String resource = DisplayShaderLayout.resource(target, name, stage, defines, flags);
        int kind = switch (stage) {
            case "vsh" -> shaderc_vertex_shader;
            case "fsh" -> shaderc_fragment_shader;
            case "comp" -> shaderc_compute_shader;
            default -> throw new IllegalArgumentException(stage);
        };
        long options = shaderc_compile_options_initialize();
        if (options == 0) throw new IllegalStateException("Could not initialize shader compiler options");
        try {
            if (target.equals("vk")) {
                // Match Blaze3D's intermediary ABI, including names for pipeline-time rebinding.
                shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
                shaderc_compile_options_set_auto_bind_uniforms(options, true);
                shaderc_compile_options_set_auto_map_locations(options, true);
                shaderc_compile_options_add_macro_definition(options, "gl_VertexID", "gl_VertexIndex");
                shaderc_compile_options_add_macro_definition(options, "gl_InstanceID", "gl_InstanceIndex");
            } else {
                shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
            }
            defines.forEach((key, value) -> shaderc_compile_options_add_macro_definition(options, key, value));
            flags.forEach(key -> shaderc_compile_options_add_macro_definition(options, key, ""));
            long result = shaderc_compile_into_spv(compiler, source, kind, name + '.' + stage, "main", options);
            if (result == 0) throw new IllegalStateException("Shader compiler did not return a result: " + resource);
            try {
                if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                    throw new IllegalStateException(resource + '\n' + shaderc_result_get_error_message(result));
                }
                var binary = shaderc_result_get_bytes(result);
                byte[] bytes = new byte[binary.remaining()];
                binary.get(bytes);
                Path path = output.resolve(resource);
                Files.createDirectories(path.getParent());
                Files.write(path, bytes);
            } finally {
                shaderc_result_release(result);
            }
        } finally {
            shaderc_compile_options_release(options);
        }
    }

}
