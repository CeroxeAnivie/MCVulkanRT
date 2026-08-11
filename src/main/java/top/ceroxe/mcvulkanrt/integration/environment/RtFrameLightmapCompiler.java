package top.ceroxe.mcvulkanrt.integration.environment;

import top.ceroxe.rt.renderer.api.LightmapState;

/** Exact CPU transcription of Minecraft 26.2 {@code lightmap.fsh}. */
public final class RtFrameLightmapCompiler {
    private RtFrameEnvironmentSnapshot.Lightmap cachedInput;
    private long cachedRevision = -1L;
    private LightmapState cachedState = LightmapState.fullIntensity();

    public LightmapState compile(long revision, RtFrameEnvironmentSnapshot.Lightmap input) {
        if (revision <= 0L) throw new IllegalArgumentException("lightmap revision must be positive");
        if (revision == cachedRevision && input.equals(cachedInput)) return cachedState;
        int[] texels = new int[LightmapState.ENTRY_COUNT];
        for (int block = 0; block < LightmapState.AXIS_SIZE; block++) {
            for (int sky = 0; sky < LightmapState.AXIS_SIZE; sky++) {
                texels[block * LightmapState.AXIS_SIZE + sky] = texel(input, block, sky);
            }
        }
        cachedInput = input;
        cachedRevision = revision;
        cachedState = new LightmapState(revision, texels);
        return cachedState;
    }

    public void reset() {
        cachedInput = null;
        cachedRevision = -1L;
        cachedState = LightmapState.fullIntensity();
    }

    private static int texel(RtFrameEnvironmentSnapshot.Lightmap in, int block, int sky) {
        float blockLevel = block / 15.0F;
        float skyLevel = sky / 15.0F;
        float blockBrightness = brightness(blockLevel) * in.blockFactor();
        float skyBrightness = brightness(skyLevel) * in.skyFactor();
        float r = Math.max(in.ambientColorRed(), in.nightVisionColorRed()
                * in.nightVisionEffectIntensity());
        float g = Math.max(in.ambientColorGreen(), in.nightVisionColorGreen()
                * in.nightVisionEffectIntensity());
        float b = Math.max(in.ambientColorBlue(), in.nightVisionColorBlue()
                * in.nightVisionEffectIntensity());
        r += in.skyLightColorRed() * skyBrightness;
        g += in.skyLightColorGreen() * skyBrightness;
        b += in.skyLightColorBlue() * skyBrightness;
        float parabolic = square(2.0F * blockLevel - 1.0F);
        float mix = 0.9F * parabolic;
        r += lerp(in.blockLightTintRed(), 1.0F, mix) * blockBrightness;
        g += lerp(in.blockLightTintGreen(), 1.0F, mix) * blockBrightness;
        b += lerp(in.blockLightTintBlue(), 1.0F, mix) * blockBrightness;
        float boss = in.bossOverlayWorldDarkening();
        r = lerp(r, r * 0.7F, boss) - in.darknessEffectScale();
        g = lerp(g, g * 0.6F, boss) - in.darknessEffectScale();
        b = lerp(b, b * 0.6F, boss) - in.darknessEffectScale();
        r = clamp01(r);
        g = clamp01(g);
        b = clamp01(b);
        float max = Math.max(r, Math.max(g, b));
        if (max > 0.0F) {
            float inverted = 1.0F - max;
            float scaled = 1.0F - square(square(inverted));
            float scale = scaled / max;
            float brightness = in.brightness();
            r = lerp(r, r * scale, brightness);
            g = lerp(g, g * scale, brightness);
            b = lerp(b, b * scale, brightness);
        }
        return packRgba8(r, g, b);
    }

    private static float brightness(float level) { return level / (4.0F - 3.0F * level); }
    private static float square(float value) { return value * value; }
    private static float lerp(float from, float to, float amount) {
        return from + amount * (to - from);
    }
    private static float clamp01(float value) { return Math.max(0.0F, Math.min(1.0F, value)); }
    private static int packRgba8(float r, float g, float b) {
        return channel(r) | channel(g) << 8 | channel(b) << 16 | 0xff00_0000;
    }
    private static int channel(float value) { return Math.round(clamp01(value) * 255.0F); }
}
