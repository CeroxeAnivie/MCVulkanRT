package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Two host shaders on the pinned 4.2.2 GPUScene ABI; the API still owns all GPU resources. */
public final class ShadowShaders {
    private static final String ROOT = "assets/rtrenderer/shaders/gpuscene/";
    private static final Map<String, byte[]> COMPILED = new HashMap<>();
    private static int installed;
    private ShadowShaders() {}

    public static synchronized byte[] replacement(String path) {
        boolean raygen = path.endsWith("/gpuscene_gpuscene.rgen.spv");
        boolean hit = path.endsWith("/gpuscene_gpuscene.rchit.spv");
        if (!raygen && !hit) return null;
        if (!path.contains("/spv/base/")) throw new IllegalStateException("Shadow adapter requires SDR without SER/GBUFFER");
        String name = raygen ? "terrain_shadow.rgen" : "terrain_shadow.rchit";
        byte[] bytes = COMPILED.computeIfAbsent(name, key -> compile(key, raygen));
        installed |= raygen ? 1 : 2;
        return bytes;
    }

    public static synchronized void requireInstalled() {
        if (installed != 3) throw new IllegalStateException("RT shadow shader hook was not installed; preserving native terrain");
    }

    private static byte[] compile(String name, boolean raygen) {
        String abi = checked("gpuscene_abi.glsl", "d9b2fe1c5b27fe81a5698125f1425601face5bfc61d30abcff7bdcbf98123228");
        String common = checked("gpuscene_common.glsl", "dbeabc3c7f637417aa647f1d5630b0d5bf4cf609c40415381083989994d1204c")
                .replace("#include \"gpuscene_abi.glsl\"", abi);
        String source = read("assets/mcvulkanrt/rt/" + name).replace("#include \"gpuscene_common.glsl\"", common);
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0) throw new IllegalStateException("Could not create shadow shader compiler");
        long options = Shaderc.shaderc_compile_options_initialize(), result = 0;
        ByteBuffer utf8 = null, file = null, entry = null;
        try {
            if (options == 0) throw new IllegalStateException("Could not create shadow shader options");
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
            Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
            utf8 = MemoryUtil.memUTF8(source, false); file = MemoryUtil.memUTF8(name); entry = MemoryUtil.memUTF8("main");
            result = Shaderc.shaderc_compile_into_spv(compiler, utf8,
                    raygen ? Shaderc.shaderc_raygen_shader : Shaderc.shaderc_closesthit_shader, file, entry, options);
            if (result == 0) throw new IllegalStateException("No SPIR-V returned for " + name);
            if (Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success) {
                throw new IllegalStateException(name + ": " + Shaderc.shaderc_result_get_error_message(result));
            }
            long length = Shaderc.shaderc_result_get_length(result);
            byte[] bytes = new byte[Math.toIntExact(length)];
            Shaderc.shaderc_result_get_bytes(result, length).get(0, bytes);
            MCVulkanRTClient.LOG.info("RT_SHADOW_SHADER_READY: {}, {} bytes, API ABI 4.2.2 verified", name, bytes.length);
            return bytes;
        } finally {
            if (result != 0) Shaderc.shaderc_result_release(result);
            MemoryUtil.memFree(entry); MemoryUtil.memFree(file); MemoryUtil.memFree(utf8);
            if (options != 0) Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static String checked(String name, String expected) {
        String text = read(ROOT + name);
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
            if (!digest.equals(expected)) throw new IllegalStateException("Unsupported RTAPI shader ABI: " + name);
            return text;
        } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }

    private static String read(String path) {
        try (var stream = ShadowShaders.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) throw new IllegalStateException("Missing shader: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) { throw new IllegalStateException("Could not read shader: " + path, failure); }
    }
}
