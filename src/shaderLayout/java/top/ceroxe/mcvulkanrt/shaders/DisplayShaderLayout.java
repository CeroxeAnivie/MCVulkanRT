package top.ceroxe.mcvulkanrt.shaders;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Explicit OpenGL SPIR-V interface shared by the offline compiler and the Blaze3D adapter. */
public final class DisplayShaderLayout {
    public static final String NAMESPACE = "mcvulkanrt";
    public static final int LIQUID_BATCH_SECTIONS = 96;
    public static final List<String> SAMPLERS = List.of("InSampler", "DepthSampler", "NativeSampler",
            "ReconstructionSampler", "SpecularSampler", "PenumbraSampler", "HistorySampler", "SceneSampler",
            "OpticalDepthSampler", "LightSampler", "AtlasSampler", "FootprintSampler");
    public static final List<String> BLOCKS = List.of("ShadowMotion", "LiquidFrame", "LiquidSection",
            "Globals", "Projection", "BedSection");

    private DisplayShaderLayout() { }

    public static String resource(String target, String name, String stage, Map<String, String> defines, Set<String> flags) {
        // Blaze3D passes fragment defines to both stages. The fullscreen vertex shader uses none.
        if (name.equals("screenquad")) {
            return "assets/mcvulkanrt/shaders/precompiled/" + target + "/screenquad.vsh.spv";
        }
        var macros = new TreeMap<>(defines);
        for (String flag : flags) macros.put(flag, "flag");
        var file = new StringBuilder("assets/mcvulkanrt/shaders/precompiled/").append(target).append('/').append(name);
        macros.forEach((key, value) -> file.append('.').append(key.toLowerCase(Locale.ROOT)).append('-').append(value));
        return file.append('.').append(stage).append(".spv").toString();
    }
}
