package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpritePixelWriterTest {
    @Test
    void shadedTextureWritesRgbaAndDetectsChangesInEitherRgbOrAlpha() {
        int[] argb = {0x80402010, 0x00FEDCBA};
        SpritePixelWriter.Pixels pixels = (x, y) -> argb[x];
        byte[] upload = new byte[8];

        assertTrue(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, true, upload));
        assertArrayEquals(rgba(0x40, 0x20, 0x10, 0x80, 0xFE, 0xDC, 0xBA, 0), upload);
        assertFalse(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, true, upload));

        argb[0] = 0x80112233;
        assertTrue(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, true, upload));
        assertArrayEquals(rgba(0x11, 0x22, 0x33, 0x80, 0xFE, 0xDC, 0xBA, 0), upload);

        argb[1] = 0xFFFEDCBA;
        assertTrue(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, true, upload));
        assertArrayEquals(rgba(0x11, 0x22, 0x33, 0x80, 0xFE, 0xDC, 0xBA, 0xFF), upload);
        assertFalse(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, true, upload));
    }

    @Test
    void alphaOnlyWritePreservesDestinationRgbAndIgnoresSourceRgbChanges() {
        int[] argb = {0x60402010, 0xC0FEDCBA};
        SpritePixelWriter.Pixels pixels = (x, y) -> argb[x];
        byte[] upload = rgba(1, 2, 3, 0, 4, 5, 6, 0);

        assertTrue(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, false, upload));
        assertArrayEquals(rgba(1, 2, 3, 0x60, 4, 5, 6, 0xC0), upload);

        argb[1] = 0xC0112233;
        assertFalse(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, false, upload));
        assertArrayEquals(rgba(1, 2, 3, 0x60, 4, 5, 6, 0xC0), upload);

        argb[1] = 0x00112233;
        assertTrue(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, false, upload));
        assertArrayEquals(rgba(1, 2, 3, 0x60, 4, 5, 6, 0), upload);
        assertFalse(SpritePixelWriter.write(pixels, 2, 1, 0, 0, 1, 0, false, upload));
    }

    @Test
    void discreteAnimationUsesFrameSequenceAndReusesPixelsAcrossSubframes() {
        int[][] sheet = {
                {0x10203040, 0x50607080, 0, 0},
                {0, 0, 0x90A0B0C0, 0xD0E0F0FF}
        };
        SpritePixelWriter.Pixels pixels = (x, y) -> sheet[y][x];
        MutableClock clock = new MutableClock();
        SpriteAnimation animation = new SpriteAnimation(new int[]{3, 0}, new int[]{4, 2}, 2, false, clock);
        byte[] upload = new byte[8];
        assertEquals(3,animation.currentFrameIndex());
        assertEquals(2,animation.columns());

        assertTrue(animation.writeRgba(pixels, 2, 1, true, upload));
        assertArrayEquals(rgba(0xA0, 0xB0, 0xC0, 0x90, 0xE0, 0xF0, 0xFF, 0xD0), upload);

        long revision = animation.revision();
        clock.subFrame = 3;
        assertEquals(revision, animation.revision());
        assertFalse(animation.writeRgba(pixels, 2, 1, true, upload));

        clock.frame = 1;
        clock.subFrame = 0;
        assertEquals(0,animation.currentFrameIndex());
        assertEquals(1L << 32, animation.revision());
        assertTrue(animation.writeRgba(pixels, 2, 1, true, upload));
        assertArrayEquals(rgba(0x20, 0x30, 0x40, 0x10, 0x60, 0x70, 0x80, 0x50), upload);
        assertFalse(animation.writeRgba(pixels, 2, 1, true, upload));
    }

    @Test
    void interpolatedAnimationQuantizesProgressAndReusesTheSameUploadBuffer() {
        int[] argb = {0x140AC85A, 0xE66E145D};
        SpritePixelWriter.Pixels pixels = (x, y) -> argb[x];
        MutableClock clock = new MutableClock();
        SpriteAnimation animation = new SpriteAnimation(new int[]{0, 1}, new int[]{6, 4}, 2, true, clock);
        byte[] upload = new byte[4];

        assertTrue(animation.writeRgba(pixels, 1, 1, true, upload));
        assertArrayEquals(rgba(10, 200, 90, 20), upload);

        clock.subFrame = 1;
        assertEquals(1L, animation.revision());
        assertTrue(animation.writeRgba(pixels, 1, 1, true, upload));
        // At 0.166, blue is 90.498 and rounds to 90; unquantized 1/6 would round to 91.
        assertArrayEquals(rgba(27, 170, 90, 55), upload);
        assertFalse(animation.writeRgba(pixels, 1, 1, true, upload));

        clock.subFrame = 3;
        assertEquals(3L, animation.revision());
        assertTrue(animation.writeRgba(pixels, 1, 1, true, upload));
        assertArrayEquals(rgba(60, 110, 92, 125), upload);

        clock.frame = 1;
        clock.subFrame = 1;
        assertEquals((1L << 32) | 1, animation.revision());
        assertTrue(animation.writeRgba(pixels, 1, 1, true, upload));
        assertArrayEquals(rgba(85, 65, 92, 178), upload);
        assertFalse(animation.writeRgba(pixels, 1, 1, true, upload));
    }

    @Test
    void animationCopiesAndValidatesItsFrameTable() {
        int[] frames = {1, 0};
        int[] durations = {4, 2};
        var animation = new SpriteAnimation(frames, durations, 2, false, new MutableClock());

        frames[0] = 9;
        durations[0] = 0;
        animation.frames()[1] = 9;
        animation.durations()[1] = 0;

        assertArrayEquals(new int[]{1, 0}, animation.frames());
        assertArrayEquals(new int[]{4, 2}, animation.durations());
        assertThrows(IllegalArgumentException.class,
                () -> new SpriteAnimation(new int[0], new int[0], 1, false, new MutableClock()));
        assertThrows(IllegalArgumentException.class,
                () -> new SpriteAnimation(new int[]{0}, new int[0], 1, false, new MutableClock()));
        assertThrows(IllegalArgumentException.class,
                () -> new SpriteAnimation(new int[]{0}, new int[]{0}, 1, false, new MutableClock()));
    }

    private static byte[] rgba(int... channels) {
        byte[] bytes = new byte[channels.length];
        for (int i = 0; i < channels.length; i++) {
            bytes[i] = (byte) channels[i];
        }
        return bytes;
    }

    private static final class MutableClock implements SpriteAnimation.Clock {
        private int frame;
        private int subFrame;

        @Override
        public int mcvulkanrt$frame() {
            return frame;
        }

        @Override
        public int mcvulkanrt$subFrame() {
            return subFrame;
        }
    }
}
