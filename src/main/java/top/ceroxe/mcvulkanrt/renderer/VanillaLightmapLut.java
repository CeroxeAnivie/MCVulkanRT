package top.ceroxe.mcvulkanrt.renderer;

import java.util.Arrays;
import java.util.Objects;

/**
 * CPU-side bake of Minecraft's 16x16 lightmap shader.
 *
 * <p>Minecraft 26.2 builds the lightmap by rendering
 * {@code assets/minecraft/shaders/core/lightmap.fsh} into an RGBA8 texture. The
 * RT shader consumes this baked table instead of re-deriving lighting with its
 * own approximations, so Java validation and GPU shading share one contract.</p>
 */
public final class VanillaLightmapLut {
    public static final int SIZE = 16;
    public static final int ENTRY_COUNT = SIZE * SIZE;
    public static final int PACKED_UVEC4_RECORDS = ENTRY_COUNT / 4;

    private final VanillaLightmapState state;
    private final int[] packedRgba8;

    private VanillaLightmapLut(VanillaLightmapState state, int[] packedRgba8) {
        this.state = Objects.requireNonNull(state, "state");
        this.packedRgba8 = validatePackedRgba8(packedRgba8);
    }

    public static VanillaLightmapLut bake(VanillaLightmapState state) {
        VanillaLightmapState effectiveState = state == null ? VanillaLightmapState.unknown() : state;
        int[] packed = new int[ENTRY_COUNT];
        for (int skyLight = 0; skyLight < SIZE; skyLight++) {
            for (int blockLight = 0; blockLight < SIZE; blockLight++) {
                packed[index(skyLight, blockLight)] = packRgba8(color(effectiveState, skyLight, blockLight));
            }
        }
        return new VanillaLightmapLut(effectiveState, packed);
    }

    public VanillaLightmapState state() {
        return state;
    }

    public int packedRgba8(int skyLight, int blockLight) {
        return packedRgba8[index(skyLight, blockLight)];
    }

    public int[] packedRgba8() {
        return Arrays.copyOf(packedRgba8, packedRgba8.length);
    }

    public void writePackedUvec4Records(IntQuadSink sink) {
        Objects.requireNonNull(sink, "sink");
        for (int offset = 0; offset < packedRgba8.length; offset += 4) {
            sink.put(
                    packedRgba8[offset],
                    packedRgba8[offset + 1],
                    packedRgba8[offset + 2],
                    packedRgba8[offset + 3]
            );
        }
    }

    public static int index(int skyLight, int blockLight) {
        return clampLightNibble(skyLight) * SIZE + clampLightNibble(blockLight);
    }

    private static float[] color(VanillaLightmapState state, int skyLight, int blockLight) {
        float blockLevel = clampLightNibble(blockLight) / 15.0F;
        float skyLevel = clampLightNibble(skyLight) / 15.0F;
        float blockBrightness = brightness(blockLevel) * state.blockFactor();
        float skyBrightness = brightness(skyLevel) * state.skyFactor();

        float nightRed = state.nightVisionColorRed() * state.nightVisionFactor();
        float nightGreen = state.nightVisionColorGreen() * state.nightVisionFactor();
        float nightBlue = state.nightVisionColorBlue() * state.nightVisionFactor();

        float red = Math.max(state.ambientColorRed(), nightRed);
        float green = Math.max(state.ambientColorGreen(), nightGreen);
        float blue = Math.max(state.ambientColorBlue(), nightBlue);

        red += state.skyLightColorRed() * skyBrightness;
        green += state.skyLightColorGreen() * skyBrightness;
        blue += state.skyLightColorBlue() * skyBrightness;

        float blockMix = 0.9F * parabolicMixFactor(blockLevel);
        red += mix(state.blockLightTintRed(), 1.0F, blockMix) * blockBrightness;
        green += mix(state.blockLightTintGreen(), 1.0F, blockMix) * blockBrightness;
        blue += mix(state.blockLightTintBlue(), 1.0F, blockMix) * blockBrightness;

        float bossDarkening = state.bossOverlayWorldDarkeningFactor();
        red = mix(red, red * 0.7F, bossDarkening);
        green = mix(green, green * 0.6F, bossDarkening);
        blue = mix(blue, blue * 0.6F, bossDarkening);

        red = clamp01(red - state.darknessScale());
        green = clamp01(green - state.darknessScale());
        blue = clamp01(blue - state.darknessScale());

        float[] notGamma = notGamma(red, green, blue);
        float brightness = state.brightnessFactor();
        return new float[]{
                clamp01(mix(red, notGamma[0], brightness)),
                clamp01(mix(green, notGamma[1], brightness)),
                clamp01(mix(blue, notGamma[2], brightness))
        };
    }

    private static float brightness(float level) {
        return level / (4.0F - 3.0F * level);
    }

    private static float parabolicMixFactor(float level) {
        float shaped = 2.0F * level - 1.0F;
        return shaped * shaped;
    }

    private static float[] notGamma(float red, float green, float blue) {
        float maxComponent = Math.max(Math.max(red, green), blue);
        if (maxComponent <= 0.0F) {
            return new float[]{red, green, blue};
        }
        float maxInverted = 1.0F - maxComponent;
        float maxScaled = 1.0F - maxInverted * maxInverted * maxInverted * maxInverted;
        float scale = maxScaled / maxComponent;
        return new float[]{red * scale, green * scale, blue * scale};
    }

    private static float mix(float left, float right, float alpha) {
        return left * (1.0F - alpha) + right * alpha;
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static int packRgba8(float[] rgb) {
        return quantize(rgb[0])
                | (quantize(rgb[1]) << 8)
                | (quantize(rgb[2]) << 16)
                | 0xff000000;
    }

    private static int quantize(float value) {
        return Math.max(0, Math.min(255, Math.round(clamp01(value) * 255.0F)));
    }

    private static int clampLightNibble(int value) {
        return Math.max(0, Math.min(15, value));
    }

    private static int[] validatePackedRgba8(int[] source) {
        Objects.requireNonNull(source, "packedRgba8");
        if (source.length != ENTRY_COUNT) {
            throw new IllegalArgumentException("lightmap LUT must contain " + ENTRY_COUNT + " entries");
        }
        return Arrays.copyOf(source, source.length);
    }

    @FunctionalInterface
    public interface IntQuadSink {
        void put(int x, int y, int z, int w);
    }
}
