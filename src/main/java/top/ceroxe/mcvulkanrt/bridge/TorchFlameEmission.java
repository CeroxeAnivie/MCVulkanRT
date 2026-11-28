package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.resources.Identifier;
import top.ceroxe.rt.renderer.api.Rgb;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Emissive tile for the vanilla sprite shared by standing and wall torches. */
public final class TorchFlameEmission {
    private static final Identifier TORCH_SPRITE = Identifier.withDefaultNamespace("block/torch");
    private static final int VANILLA_SIZE = 16;
    // The four flame texels in torch.png; the handle begins at row 8.
    private static final int FLAME_LEFT = 7, FLAME_RIGHT = 9, FLAME_TOP = 6, FLAME_BOTTOM = 8;

    /** A white flame texel emits 0.75 linear units per channel before glass attenuation. */
    public static final Rgb DEFAULT_RADIANCE = new Rgb(.75f, .75f, .75f);
    public static final float ALPHA_CUTOFF = .1f;

    /** Constant nearest-filtered emission and coverage over a sprite-local UV rectangle. */
    public record Patch(double u0, double v0, double u1, double v1, float opacity, Rgb radiance) {}

    private record Window(int left, int top, int right, int bottom) {}

    private TorchFlameEmission() {}

    /** Checks the sprite ID without reading its pixels. */
    public static boolean matches(Identifier spriteName) {
        return TORCH_SPRITE.equals(spriteName);
    }

    /**
     * Builds a separate emissive texture from the matched torch's full-color RGBA8 pixels.
     * The sprite must keep the vanilla UV layout, but may be resized. Texels outside the
     * flame, including fully transparent texels inside it, are zero in every channel.
     */
    public static TextureAsset build(long textureId, int width, int height, byte[] spriteRgba) {
        var window = window(width, height, spriteRgba);
        byte[] emission = new byte[spriteRgba.length];
        for (int y = window.top; y < window.bottom; y++) {
            for (int x = window.left; x < window.right; x++) {
                int pixel = (y * width + x) * 4;
                if (spriteRgba[pixel + 3] != 0) System.arraycopy(spriteRgba, pixel, emission, pixel, 4);
            }
        }
        return TextureAsset.builder(textureId, width, height).pixelsRgba8(emission)
                .colorSpace(TextureAsset.ColorSpace.SRGB)
                .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE)
                .filter(TextureAsset.Filter.NEAREST).build();
    }

    static List<Patch> patches(int width, int height, byte[] spriteRgba) {
        var window = window(width, height, spriteRgba);
        int columns = window.right - window.left, rows = window.bottom - window.top;
        int[] pixels = new int[columns * rows];
        for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
            int i = ((window.top + y) * width + window.left + x) * 4;
            int rgb = (spriteRgba[i] & 255) | (spriteRgba[i + 1] & 255) << 8 | (spriteRgba[i + 2] & 255) << 16;
            if (rgb != 0 && spriteRgba[i + 3] != 0) pixels[y * columns + x] = rgb | spriteRgba[i + 3] << 24;
        }
        var patches = new ArrayList<Patch>();
        for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
            int pixel = pixels[y * columns + x];
            if (pixel == 0) continue;
            // A nearest-neighbor upscale of a vanilla sprite costs the original number of patches.
            int right = x + 1;
            while (right < columns && pixels[y * columns + right] == pixel) right++;
            int bottom = y + 1;
            extend: while (bottom < rows) {
                for (int column = x; column < right; column++)
                    if (pixels[bottom * columns + column] != pixel) break extend;
                bottom++;
            }
            for (int row = y; row < bottom; row++) Arrays.fill(pixels, row * columns + x, row * columns + right, 0);
            var radiance = new Rgb(linear(pixel) * DEFAULT_RADIANCE.red(), linear(pixel >>> 8) * DEFAULT_RADIANCE.green(),
                    linear(pixel >>> 16) * DEFAULT_RADIANCE.blue());
            patches.add(new Patch((double)(window.left + x) / width, (double)(window.top + y) / height,
                    (double)(window.left + right) / width, (double)(window.top + bottom) / height,
                    (pixel >>> 24) / 255f, radiance));
        }
        return List.copyOf(patches);
    }

    private static float linear(int channel) {
        double srgb = (channel & 255) / 255.0;
        return (float)(srgb <= .04045 ? srgb / 12.92 : Math.pow((srgb + .055) / 1.055, 2.4));
    }

    private static Window window(int width, int height, byte[] spriteRgba) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Torch sprite dimensions must be positive");
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (spriteRgba.length != bytes) throw new IllegalArgumentException("Expected one RGBA8 pixel per torch texel");
        return new Window(firstTexelAtOrAfter(FLAME_LEFT, width), firstTexelAtOrAfter(FLAME_TOP, height),
                firstTexelAtOrAfter(FLAME_RIGHT, width), firstTexelAtOrAfter(FLAME_BOTTOM, height));
    }

    private static int firstTexelAtOrAfter(int edge, int size) {
        // Compare texel centers in normalized UVs; the upper edge is exclusive.
        return (int) Math.ceil((double) edge * size / VANILLA_SIZE - .5);
    }
}
