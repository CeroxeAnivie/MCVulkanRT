package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.Rgb;
import top.ceroxe.rt.renderer.api.TextureAsset;

import static org.junit.jupiter.api.Assertions.*;

class TorchFlameEmissionTest {
    @Test
    void matchesOnlyTheSharedVanillaTorchSprite() {
        assertTrue(TorchFlameEmission.matches(Identifier.withDefaultNamespace("block/torch")));
        assertFalse(TorchFlameEmission.matches(Identifier.withDefaultNamespace("block/wall_torch")));
        assertFalse(TorchFlameEmission.matches(Identifier.withDefaultNamespace("block/soul_torch")));
        assertFalse(TorchFlameEmission.matches(Identifier.fromNamespaceAndPath("other", "block/torch")));
    }

    @Test
    void preservesFlameColorAndZerosHandleAndTransparentPixels() {
        byte[] sprite = new byte[16 * 16 * 4];
        put(sprite, 16, 7, 6, 255, 216, 0, 255);
        put(sprite, 16, 8, 6, 255, 143, 0, 0); // Transparent texel with hidden RGB.
        put(sprite, 16, 7, 7, 255, 255, 151, 255);
        put(sprite, 16, 8, 7, 255, 255, 255, 255);
        put(sprite, 16, 7, 8, 159, 127, 80, 255); // Handle begins here.
        put(sprite, 16, 7, 11, 159, 127, 80, 255); // The original probe's row.
        put(sprite, 16, 6, 7, 255, 255, 255, 255); // Outside the authored flame columns.
        byte[] original = sprite.clone();

        var texture = TorchFlameEmission.build(42, 16, 16, sprite);

        byte[] expected = new byte[sprite.length];
        put(expected, 16, 7, 6, 255, 216, 0, 255);
        put(expected, 16, 7, 7, 255, 255, 151, 255);
        put(expected, 16, 8, 7, 255, 255, 255, 255);
        assertArrayEquals(expected, pixels(texture));
        assertArrayEquals(original, sprite);
        assertEquals(42L, texture.id());
        assertEquals(TextureAsset.ColorSpace.SRGB, texture.colorSpace());
        assertEquals(TextureAsset.Filter.NEAREST, texture.filter());
        assertEquals(TextureAsset.AddressMode.CLAMP_TO_EDGE, texture.addressU());
        assertEquals(TextureAsset.AddressMode.CLAMP_TO_EDGE, texture.addressV());
        assertEquals(1, texture.mipLevelCount());
        assertEquals(new Rgb(.75f, .75f, .75f), TorchFlameEmission.DEFAULT_RADIANCE);
    }

    @Test
    void scalesTheFlameUvBoundsAtIntegerAndFractionalSizes() {
        assertFlameRectangle(32, 32, 14, 18, 12, 16);
        assertFlameRectangle(19, 23, 8, 11, 9, 11);
    }

    @Test
    void rejectsInvalidPixelDimensions() {
        assertThrows(IllegalArgumentException.class, () -> TorchFlameEmission.build(42, 0, 16, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> TorchFlameEmission.build(42, 16, 16, new byte[4]));
    }

    private static void assertFlameRectangle(int width, int height, int left, int right, int top, int bottom) {
        byte[] sprite = new byte[width * height * 4];
        Arrays.fill(sprite, (byte) 255);
        byte[] expected = new byte[sprite.length];
        for (int y = top; y < bottom; y++) {
            Arrays.fill(expected, (y * width + left) * 4, (y * width + right) * 4, (byte) 255);
        }
        var texture = TorchFlameEmission.build(42, width, height, sprite);
        assertEquals(width, texture.width());
        assertEquals(height, texture.height());
        assertArrayEquals(expected, pixels(texture));
    }

    private static void put(byte[] rgba, int width, int x, int y, int r, int g, int b, int a) {
        int index = (y * width + x) * 4;
        rgba[index] = (byte) r;
        rgba[index + 1] = (byte) g;
        rgba[index + 2] = (byte) b;
        rgba[index + 3] = (byte) a;
    }

    private static byte[] pixels(TextureAsset texture) {
        var rgba = texture.rgba8();
        var bytes = new byte[rgba.remaining()];
        rgba.get(bytes);
        return bytes;
    }
}
