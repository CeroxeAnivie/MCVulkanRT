package top.ceroxe.mcvulkanrt.renderer;

/**
 * Renderer-owned copy of Minecraft's 16x16 lightmap uniform state.
 *
 * <p>Vanilla does not light terrain by multiplying a packed sky/block value into
 * the material. It first builds a lightmap from ambient color, sky light, block
 * tint, gamma/brightness, darkness, night vision, and boss overlay state. Keeping
 * those values as a first-class render input mirrors the UE-style split between
 * base material data and view/scene lighting uniforms, while avoiding any
 * Minecraft object lifetime crossing into the RT backend.</p>
 */
public record VanillaLightmapState(
        long revision,
        float skyFactor,
        float blockFactor,
        float nightVisionFactor,
        float darknessScale,
        float bossOverlayWorldDarkeningFactor,
        float brightnessFactor,
        float blockLightTintRed,
        float blockLightTintGreen,
        float blockLightTintBlue,
        float skyLightColorRed,
        float skyLightColorGreen,
        float skyLightColorBlue,
        float ambientColorRed,
        float ambientColorGreen,
        float ambientColorBlue,
        float nightVisionColorRed,
        float nightVisionColorGreen,
        float nightVisionColorBlue
) {
    private static final VanillaLightmapState UNKNOWN = new VanillaLightmapState(
            0L,
            1.0F,
            1.0F,
            0.0F,
            0.0F,
            0.0F,
            0.0F,
            1.0F,
            0.76F,
            0.56F,
            0.92F,
            0.96F,
            1.0F,
            0.045F,
            0.047F,
            0.050F,
            1.0F,
            1.0F,
            1.0F
    );

    public VanillaLightmapState {
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must not be negative");
        }
        skyFactor = finiteNonNegative(skyFactor, "skyFactor");
        blockFactor = finiteNonNegative(blockFactor, "blockFactor");
        nightVisionFactor = clamp01Finite(nightVisionFactor, "nightVisionFactor");
        darknessScale = finiteNonNegative(darknessScale, "darknessScale");
        bossOverlayWorldDarkeningFactor = clamp01Finite(
                bossOverlayWorldDarkeningFactor,
                "bossOverlayWorldDarkeningFactor"
        );
        brightnessFactor = clamp01Finite(brightnessFactor, "brightnessFactor");
        blockLightTintRed = clampColor(blockLightTintRed, "blockLightTintRed");
        blockLightTintGreen = clampColor(blockLightTintGreen, "blockLightTintGreen");
        blockLightTintBlue = clampColor(blockLightTintBlue, "blockLightTintBlue");
        skyLightColorRed = clampColor(skyLightColorRed, "skyLightColorRed");
        skyLightColorGreen = clampColor(skyLightColorGreen, "skyLightColorGreen");
        skyLightColorBlue = clampColor(skyLightColorBlue, "skyLightColorBlue");
        ambientColorRed = clampColor(ambientColorRed, "ambientColorRed");
        ambientColorGreen = clampColor(ambientColorGreen, "ambientColorGreen");
        ambientColorBlue = clampColor(ambientColorBlue, "ambientColorBlue");
        nightVisionColorRed = clampColor(nightVisionColorRed, "nightVisionColorRed");
        nightVisionColorGreen = clampColor(nightVisionColorGreen, "nightVisionColorGreen");
        nightVisionColorBlue = clampColor(nightVisionColorBlue, "nightVisionColorBlue");
    }

    public static VanillaLightmapState unknown() {
        return UNKNOWN;
    }

    public boolean known() {
        return revision > 0L;
    }

    public String asLogFragment() {
        return "vanillaLightmap{revision=" + revision
                + ", known=" + known()
                + ", skyFactor=" + skyFactor
                + ", blockFactor=" + blockFactor
                + ", nightVisionFactor=" + nightVisionFactor
                + ", darknessScale=" + darknessScale
                + ", bossOverlayWorldDarkeningFactor=" + bossOverlayWorldDarkeningFactor
                + ", brightnessFactor=" + brightnessFactor
                + ", blockLightTint=(" + blockLightTintRed + ", " + blockLightTintGreen + ", " + blockLightTintBlue + ")"
                + ", skyLightColor=(" + skyLightColorRed + ", " + skyLightColorGreen + ", " + skyLightColorBlue + ")"
                + ", ambientColor=(" + ambientColorRed + ", " + ambientColorGreen + ", " + ambientColorBlue + ")"
                + ", nightVisionColor=(" + nightVisionColorRed + ", " + nightVisionColorGreen + ", "
                + nightVisionColorBlue + ")}";
    }

    private static float finiteNonNegative(float value, String name) {
        requireFinite(value, name);
        return Math.max(0.0F, value);
    }

    private static float clamp01Finite(float value, String name) {
        requireFinite(value, name);
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static float clampColor(float value, String name) {
        requireFinite(value, name);
        return Math.max(0.0F, Math.min(4.0F, value));
    }

    private static void requireFinite(float value, String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }
}
