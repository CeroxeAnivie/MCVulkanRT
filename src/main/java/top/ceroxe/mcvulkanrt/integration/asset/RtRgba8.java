package top.ceroxe.mcvulkanrt.integration.asset;

/**
 * Canonical packed RGBA8 integer conversion at the Minecraft/API boundary.
 *
 * <p>The public renderer ABI stores the red byte in bits 0..7, green in 8..15,
 * blue in 16..23, and alpha in 24..31. Minecraft's vertex colors are ARGB
 * integers, so a bit rotation is not a valid conversion when the value is
 * written through a native-order {@code IntBuffer}; it reverses the semantic
 * byte lanes observed by the Vulkan shader. Keeping this conversion in one
 * small, side-effect-free helper prevents each capture path from inventing a
 * different packing convention.</p>
 */
public final class RtRgba8 {
    private RtRgba8() {
    }

    /** Converts Minecraft's {@code 0xAARRGGBB} value to the renderer ABI layout. */
    public static int fromArgb(int argb) {
        return (argb >>> 16 & 0xff)
                | (argb >>> 8 & 0xff) << 8
                | (argb & 0xff) << 16
                | (argb >>> 24 & 0xff) << 24;
    }

    /** Converts an opaque Minecraft {@code 0xRRGGBB} value to packed RGBA8. */
    public static int fromRgb(int rgb) {
        return (rgb >>> 16 & 0xff)
                | (rgb >>> 8 & 0xff) << 8
                | (rgb & 0xff) << 16
                | 0xff00_0000;
    }

    /** Converts an RGB24 value plus an 8-bit alpha value to packed RGBA8. */
    public static int fromRgbAlpha(int rgb, int alpha) {
        if ((alpha & ~0xff) != 0) {
            throw new IllegalArgumentException("alpha must be an unsigned 8-bit value");
        }
        return fromComponents(
                rgb >>> 16 & 0xff,
                rgb >>> 8 & 0xff,
                rgb & 0xff,
                alpha
        );
    }

    /**
     * Packs independently decoded unsigned color components into the renderer ABI layout.
     *
     * <p>This is deliberately component-based rather than a rotation: it is used when capture
     * code must cross from byte-addressed Minecraft vertex data into the API's native-order
     * {@code IntBuffer}. The same numeric value therefore has the same on-GPU byte lanes on
     * every supported host.</p>
     */
    public static int fromComponents(int red, int green, int blue, int alpha) {
        if ((red | green | blue | alpha) < 0
                || (red | green | blue | alpha) > 0xff) {
            throw new IllegalArgumentException("RGBA components must be unsigned 8-bit values");
        }
        return red | green << 8 | blue << 16 | alpha << 24;
    }
}
