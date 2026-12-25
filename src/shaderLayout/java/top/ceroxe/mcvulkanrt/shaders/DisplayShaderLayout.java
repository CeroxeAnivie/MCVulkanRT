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
    // Empty entries leave retired slots unbound without shifting live SPIR-V bindings.
    public static final List<String> SAMPLERS = List.of("InSampler", "DepthSampler", "NativeSampler",
            "ReconstructionSampler", "SpecularSampler", "PenumbraSampler", "HistorySampler", "SceneSampler",
            "OpticalDepthSampler", "LightSampler", "DielectricRefinementSampler", "ParticleDepthSampler");
    public static final List<String> BLOCKS = List.of("ShadowMotion", "LiquidFrame", "LiquidSection",
            "Globals", "Projection", "Fog", "DielectricFrame", "DielectricSection", "ChunkSection", "OpticalFrame", "AtmosphereFrame", "SensorFrame", "PhotoOpticsFrame", "DrySurfaceFrame", "BounceFrame", "FilterMaterial", "Lighting", "DynamicTransforms", "RainColumns");

    private DisplayShaderLayout() { }

    public static int samplerSlot(String name) {
        // Blaze3D tracks twelve texture units. Liquid surfaces do not use the
        // fullscreen input sampler, so their separate visibility depth reuses unit zero.
        return SAMPLERS.indexOf(switch (name) {
            case "LiquidVisibilitySampler" -> "InSampler";
            case "DielectricSampler" -> "ReconstructionSampler";
            case "BedFaceSampler" -> "NativeSampler";
            case "BedAtlasSampler" -> "SpecularSampler";
            case "BackdropColor" -> "NativeSampler";
            case "BackdropDepth" -> "DepthSampler";
            case "DielectricHistorySampler" -> "PenumbraSampler";
            // Terrain composition never binds the reconstruction pass's history or the liquid scene snapshot.
            case "ReceiverDistanceSampler", "ReceiverPlaneSampler" -> "HistorySampler";
            case "IndirectSampler" -> "SceneSampler";
            // Direct and dielectric atlases are consumed by separate draws.
            case "DirectRefinementSampler" -> "DielectricRefinementSampler";
            case "ReceiverIdentitySampler" -> "ParticleDepthSampler";
            case "Sampler0" -> "InSampler";
            case "Sampler1" -> "DepthSampler";
            case "Sampler2" -> "NativeSampler";
            case "LabPageSampler" -> "ReconstructionSampler";
            case "LabBoundsSampler" -> "OpticalDepthSampler";
            case "LabNormalSampler" -> "PenumbraSampler";
            case "LabSpecSampler" -> "SpecularSampler";
            case "DissolveMaskSampler" -> "SpecularSampler";
            case "ReceiverMotionSampler" -> "LightSampler";
            case "ReceiverAtlasSampler" -> "SceneSampler";
            case "ReceiverMaterialSampler" -> "OpticalDepthSampler";
            default -> name;
        });
    }

    public static String resource(String target, String name, String stage, Map<String, String> defines, Set<String> flags) {
        // Blaze3D passes fragment defines to both stages. The fullscreen vertex shader uses none.
        if (name.equals("screenquad")) {
            return "assets/mcvulkanrt/shaders/precompiled/" + target + "/screenquad.vsh.spv";
        }
        if(name.equals("cutout_tiles"))return "assets/mcvulkanrt/shaders/precompiled/"+target+"/cutout_tiles.vsh.spv";
        var macros = new TreeMap<>(defines);
        for (String flag : flags) macros.put(flag, "flag");
        var file = new StringBuilder("assets/mcvulkanrt/shaders/precompiled/").append(target).append('/').append(name);
        macros.forEach((key, value) -> file.append('.').append(key.toLowerCase(Locale.ROOT)).append('-').append(value));
        return file.append('.').append(stage).append(".spv").toString();
    }
}
