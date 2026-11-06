package top.ceroxe.mcvulkanrt.shadercompiler;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.system.MemoryUtil;

/** Build-only compiler. Uses the API's exact Vulkan target and optimization options. */
public final class ShadowShaderCompiler {
    private static final Pattern INCLUDE = Pattern.compile("(?m)^[ \\t]*#include[ \\t]+\"([^\"]+)\"[ \\t]*$");
    private final Path source;
    private ShadowShaderCompiler(Path source) { this.source = source; }

    public static void main(String[] args) throws Exception {
        var compiler = new ShadowShaderCompiler(Path.of(args[0]));
        Path output = Path.of(args[1]).resolve("assets/mcvulkanrt/rt/spv");
        String[] stages = {"rgen", "rmiss", "rchit", "rahit"};
        int[] kinds = {Shaderc.shaderc_raygen_shader, Shaderc.shaderc_miss_shader,
                Shaderc.shaderc_closesthit_shader, Shaderc.shaderc_anyhit_shader};
        Files.createDirectories(output);
        int applicationBinding=top.ceroxe.rt.renderer.api.SceneShaderBindings.APPLICATION_DATA;
        StringBuilder manifest = new StringBuilder("application-data-binding="+applicationBinding+'\n');
        for (int i = 0; i < stages.length; i++) {
            String name = "terrain_shadow." + stages[i];
            String glsl = compiler.expand(name, new HashSet<>()).replace("#version 460",
                    "#version 460\n#define MCVULKANRT_APP_DATA_BINDING "+applicationBinding);
            byte[] binary = compile(glsl, name, kinds[i]);
            Files.write(output.resolve(name + ".spv"), binary);
            manifest.append(name).append(" source=").append(hash(glsl.getBytes(StandardCharsets.UTF_8)))
                    .append(" spirv=").append(hash(binary)).append('\n');
            System.out.println(name + ": " + binary.length + " bytes");
            if (i == 0) {
                // Keep the published surface alias for existing integration checks.
                // The active shader contains no medium/optical transport in either variant.
                String specialized = glsl.replace("#version 460", "#version 460\n#define MCVULKANRT_NO_MEDIA 1");
                String variant = "terrain_shadow_nomedia.rgen";
                byte[] surfaceBinary = compile(specialized, variant, kinds[i]);
                Files.write(output.resolve(variant + ".spv"), surfaceBinary);
                manifest.append(variant).append(" source=").append(hash(specialized.getBytes(StandardCharsets.UTF_8)))
                        .append(" spirv=").append(hash(surfaceBinary)).append('\n');
                System.out.println(variant + ": " + surfaceBinary.length + " bytes");
            }
        }
        Files.writeString(output.resolve("manifest.sha256"), manifest, StandardCharsets.UTF_8);
    }

    private String expand(String name, Set<String> active) throws IOException {
        if (active.size() >= 24 || !active.add(name)) throw new IOException("Cyclic shader include: " + name);
        String text;
        Path local = source.resolve(name).normalize();
        if (!local.startsWith(source)) throw new IOException("Invalid include: " + name);
        if (Files.isRegularFile(local)) text = Files.readString(local, StandardCharsets.UTF_8);
        else try (var stream = getClass().getClassLoader().getResourceAsStream("assets/rtrenderer/shaders/gpuscene/" + name)) {
            if (stream == null) throw new IOException("Missing API shader include: " + name);
            text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher matcher = INCLUDE.matcher(text);
        StringBuilder expanded = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(expanded, Matcher.quoteReplacement(expand(matcher.group(1), active)));
        matcher.appendTail(expanded);
        active.remove(name);
        return expanded.toString();
    }

    private static byte[] compile(String source, String name, int kind) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0) throw new IllegalStateException("Cannot initialize shaderc");
        long options = Shaderc.shaderc_compile_options_initialize();
        if (options == 0) { Shaderc.shaderc_compiler_release(compiler); throw new IllegalStateException("Cannot initialize shaderc options"); }
        long result = 0;
        ByteBuffer sourceUtf8 = null, nameUtf8 = null, entryUtf8 = null;
        try {
            Shaderc.shaderc_compile_options_set_source_language(options, Shaderc.shaderc_source_language_glsl);
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
            Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
            Shaderc.shaderc_compile_options_set_warnings_as_errors(options);
            sourceUtf8 = MemoryUtil.memUTF8(source, false);
            nameUtf8 = MemoryUtil.memUTF8(name);
            entryUtf8 = MemoryUtil.memUTF8("main");
            result = Shaderc.shaderc_compile_into_spv(compiler, sourceUtf8, kind, nameUtf8, entryUtf8, options);
            if (result == 0 || Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success)
                throw new IllegalStateException(name + ": " + (result == 0 ? "no compiler result" : Shaderc.shaderc_result_get_error_message(result)));
            ByteBuffer data = Shaderc.shaderc_result_get_bytes(result);
            byte[] bytes = new byte[data.remaining()]; data.get(bytes);
            return bytes;
        } finally {
            if (result != 0) Shaderc.shaderc_result_release(result);
            MemoryUtil.memFree(sourceUtf8);
            MemoryUtil.memFree(nameUtf8);
            MemoryUtil.memFree(entryUtf8);
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

}
