package top.ceroxe.mcvulkanrt;

import java.util.Locale;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;

/** Distinguish the cost of the work from a guaranteed change in frame rate. */
final class GraphicsFeedback {
    private GraphicsFeedback() {}

    enum Impact {
        HIGH_GPU(3,"gpu"), MEDIUM_GPU(2,"gpu"), LOW_GPU(1,"gpu"),
        HIGH_CPU(3,"cpu"), MEDIUM_CPU(2,"cpu"), LOW_CPU(1,"cpu"),
        HIGH_MIXED(3,"mixed"), MEDIUM_MIXED(2,"mixed"), LOW_MIXED(1,"mixed"),
        MEDIUM_MEMORY(2,"memory"), LOW_MEMORY(1,"memory"),
        HIGH_DISPLAY(3,"display"), MEDIUM_DISPLAY(2,"display"), LOW_DISPLAY(1,"display"), LOW_UI(1,"ui");

        final int level;
        final String load;
        Impact(int level, String load) { this.level = level; this.load = load; }

        Component text() {
            return Component.translatable("mcvulkanrt.impact.label",
                    Component.translatable("mcvulkanrt.impact." + level), Component.translatable("mcvulkanrt.impact." + load));
        }
    }

    // Rate the potential impact of changing a control, not whether a switch is currently on.
    // For quality tiers and sampling grids the chosen tier determines the comparison.
    static Impact impact(String id, int value) {
        return switch (id) {
            case "qualityProfile" -> switch (value) {
                case 1 -> Impact.LOW_MIXED;
                case 2 -> Impact.MEDIUM_MIXED;
                default -> Impact.HIGH_MIXED;
            };
            // Every tier still runs the full native RT lighting path. The
            // smaller grid lowers quality and cost, but it remains a major GPU
            // control rather than a low-impact UI tweak.
            case "shadowScale" -> Impact.HIGH_GPU;
            case "rt", "pixelAlignedTransmission", "fullscreenResolution", "improvedTransparency" -> Impact.HIGH_GPU;
            case "renderDistance", "graphicsPreset", "entityDistanceScaling", "entityGeometry", "localLights" -> Impact.HIGH_MIXED;
            case "simulationDistance", "chunkBuildThreads" -> Impact.HIGH_CPU;
            case "frameGeneration", "framerateLimit", "enableVsync", "preferredGraphicsBackend" -> Impact.HIGH_DISPLAY;
            case "cloudStatus", "shadowReconstruction", "sunPenumbra", "opticalDiffuse", "dielectricRadiance",
                    "dielectricRefinement", "liquidMedia", "liquidSurface", "cinematicAtmosphere", "localDiffuseFill",
                    "photoLens", "photoDetail", "photoTrails", "lensBlur", "vanillaWater" -> Impact.MEDIUM_GPU;
            case "fov", "dynamicLights", "particleLights", "particles", "cutoutLeaves", "cloudRange", "weatherRadius",
                    "entityOcclusion", "fogOcclusion", "blockFaceCulling", "visibleTextureAnimations" -> Impact.MEDIUM_MIXED;
            case "prioritizeChunkUpdates", "chunkUpdateLatency", "biomeBlendRadius", "terrainTranslucentSorting",
                    "entityTranslucentSorting", "ambientOcclusion" -> Impact.MEDIUM_CPU;
            case "mipmapLevels", "textureFiltering", "compactLightingGain" -> Impact.MEDIUM_MEMORY;
            case "inactivityFpsLimit" -> Impact.MEDIUM_DISPLAY;
            case "fullscreen", "exclusiveFullscreen" -> Impact.LOW_DISPLAY;
            case "maxAnisotropyBit" -> Impact.LOW_MEMORY;
            case "itemLights", "beaconLights", "entityShadows" -> Impact.LOW_MIXED;
            case "bobView", "damageTiltStrength", "fovEffectScale" -> Impact.LOW_CPU;
            case "guiScale", "statusHud", "attackIndicator", "showAutosaveIndicator", "highContrastBlockOutline",
                    "panoramaSpeed", "menuBackgroundBlurriness" -> Impact.LOW_UI;
            case "photoColor", "bloom", "gamma", "vignette", "screenEffectScale", "darknessEffectScale", "glintSpeed",
                    "glintStrength", "hideLightningFlash", "chunkSectionFadeInTime", "directionalSpecular", "shadowMotion",
                    "sunRadius", "cloudSpeed", "cloudOpacity", "windSpeed", "rainSurfaceFilm", "wetness", "oreGlow",
                    "oreIntensity", "photoFocus", "lensFalloff", "lensFringe", "photoExposure", "photoAperture",
                    "photoShutter", "photoIso", "photoCompensation", "photoMetering", "adaptation", "photoRecording" -> Impact.LOW_GPU;
            default -> throw new IllegalArgumentException("Missing performance rating: " + id);
        };
    }

    static String frameRestriction(String adapter) {
        if (!System.getProperty("os.name", "").startsWith("Windows") ||
                !System.getProperty("os.arch", "").matches("(?i)amd64|x86_64")) return "windows";
        if (FrameDeliveryProbe.state().equals("baseOnly")) return "baseOnly";
        String gpu = adapter.toUpperCase(Locale.ROOT);
        if (gpu.contains("RADEON") || gpu.contains("INTEL") || gpu.contains("GEFORCE GTX") ||
                gpu.matches(".*GEFORCE RTX [23][0-9]{3}.*")) return "unsupported";
        return null; // Unknown hardware stays selectable; the SDK is authoritative.
    }

    static Component status(String key) { return Component.translatable("mcvulkanrt.state." + key); }
}
