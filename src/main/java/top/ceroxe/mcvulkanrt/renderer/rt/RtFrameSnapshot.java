package top.ceroxe.mcvulkanrt.renderer.rt;

import java.util.Arrays;
import java.util.Locale;

/**
 * Immutable CPU-visible output of the native RT backend.
 *
 * <p>The presentation layer consumes this value object instead of peeking into
 * Vulkan pipeline internals. That keeps the native backend free to replace
 * readback with shared images later while renderer-side code still has one
 * stable, testable contract.</p>
 */
public record RtFrameSnapshot(
        long frameStateSequence,
        int width,
        int height,
        int origin,
        int center,
        int last,
        long checksum,
        byte[] rgba8
) {
    public RtFrameSnapshot {
        if (frameStateSequence < 0L) {
            throw new IllegalArgumentException("frameStateSequence must not be negative");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("RT frame dimensions must be positive");
        }
        long expectedBytes = (long) width * height * Integer.BYTES;
        if (expectedBytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("RT frame is too large for a Java byte array");
        }
        rgba8 = rgba8 == null ? null : rgba8.clone();
        if (rgba8 == null || rgba8.length != (int) expectedBytes) {
            throw new IllegalArgumentException(
                    "RT frame byte size mismatch: expected " + expectedBytes
                            + ", actual " + (rgba8 == null ? "null" : rgba8.length)
            );
        }
    }

    public static RtFrameSnapshot capture(byte[] rgba8, int width, int height, long frameStateSequence) {
        if (rgba8 == null) {
            throw new IllegalArgumentException("rgba8 must not be null");
        }
        long expectedBytes = (long) width * height * Integer.BYTES;
        if (width <= 0 || height <= 0 || expectedBytes > Integer.MAX_VALUE || rgba8.length != (int) expectedBytes) {
            throw new IllegalStateException(
                    "RT frame byte size mismatch: expected " + expectedBytes + ", actual " + rgba8.length
            );
        }
        int origin = pixel(rgba8, width, 0, 0);
        int center = pixel(rgba8, width, width / 2, height / 2);
        int last = pixel(rgba8, width, width - 1, height - 1);
        return new RtFrameSnapshot(
                frameStateSequence,
                width,
                height,
                origin,
                center,
                last,
                checksum(rgba8),
                rgba8
        );
    }

    public byte[] copyRgba8() {
        return rgba8.clone();
    }

    public String asLogFragment() {
        return "{seq=" + frameStateSequence
                + ", extent=" + width + "x" + height
                + ", origin=" + hex(origin)
                + ", center=" + hex(center)
                + ", last=" + hex(last)
                + ", checksum=" + hex(checksum)
                + "}";
    }

    public static int pixel(byte[] bytes, int width, int x, int y) {
        int byteOffset = (y * width + x) * Integer.BYTES;
        return Byte.toUnsignedInt(bytes[byteOffset])
                | (Byte.toUnsignedInt(bytes[byteOffset + 1]) << 8)
                | (Byte.toUnsignedInt(bytes[byteOffset + 2]) << 16)
                | (Byte.toUnsignedInt(bytes[byteOffset + 3]) << 24);
    }

    public static long checksum(byte[] bytes) {
        long result = 0xcbf29ce484222325L;
        for (byte value : bytes) {
            result ^= Byte.toUnsignedInt(value);
            result *= 0x100000001b3L;
        }
        return result;
    }

    public static String hex(int value) {
        return String.format(Locale.ROOT, "0x%08x", value);
    }

    public static String hex(long value) {
        return String.format(Locale.ROOT, "0x%016x", value);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RtFrameSnapshot that
                && frameStateSequence == that.frameStateSequence
                && width == that.width
                && height == that.height
                && origin == that.origin
                && center == that.center
                && last == that.last
                && checksum == that.checksum
                && Arrays.equals(rgba8, that.rgba8);
    }

    @Override
    public int hashCode() {
        int result = Long.hashCode(frameStateSequence);
        result = 31 * result + width;
        result = 31 * result + height;
        result = 31 * result + origin;
        result = 31 * result + center;
        result = 31 * result + last;
        result = 31 * result + Long.hashCode(checksum);
        result = 31 * result + Arrays.hashCode(rgba8);
        return result;
    }
}
