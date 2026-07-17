package top.ceroxe.mcvulkanrt.renderer.oracle;

import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;

import java.util.Objects;

/** Immutable final-color oracle image using little-endian packed RGBA8 pixels. */
public record ForwardColorSnapshot(long frameSequence, int width, int height, int[] rgba8) {
    public ForwardColorSnapshot {
        if (frameSequence < 0L) {
            throw new IllegalArgumentException("frameSequence must not be negative");
        }
        int pixels = pixelCount(width, height);
        rgba8 = Objects.requireNonNull(rgba8, "rgba8").clone();
        if (rgba8.length != pixels) {
            throw new IllegalArgumentException("forward color pixel count mismatch");
        }
    }

    public static ForwardColorSnapshot fromRtFrame(RtFrameSnapshot frame) {
        Objects.requireNonNull(frame, "frame");
        byte[] bytes = frame.copyRgba8();
        int[] pixels = new int[pixelCount(frame.width(), frame.height())];
        for (int pixel = 0; pixel < pixels.length; pixel++) {
            int offset = pixel * 4;
            pixels[pixel] = Byte.toUnsignedInt(bytes[offset])
                    | Byte.toUnsignedInt(bytes[offset + 1]) << 8
                    | Byte.toUnsignedInt(bytes[offset + 2]) << 16
                    | Byte.toUnsignedInt(bytes[offset + 3]) << 24;
        }
        return new ForwardColorSnapshot(frame.frameStateSequence(), frame.width(), frame.height(), pixels);
    }

    @Override
    public int[] rgba8() {
        return rgba8.clone();
    }

    static int pixelCount(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("forward color dimensions must be positive");
        }
        long pixels = (long) width * height;
        if (pixels > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("forward color image is too large");
        }
        return (int) pixels;
    }
}
