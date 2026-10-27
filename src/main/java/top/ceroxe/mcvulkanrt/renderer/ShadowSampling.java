package top.ceroxe.mcvulkanrt.renderer;

/** Only the shadow mask is sampled sparsely. Minecraft color, depth and output stay native. */
public final class ShadowSampling {
    private ShadowSampling() {}
    public static int extent(int nativeExtent) {
        return extent(nativeExtent, LightingQuality.current());
    }
    public static int extent(int nativeExtent, LightingQuality.Settings quality) {
        if (nativeExtent <= 0) throw new IllegalArgumentException("Empty native viewport");
        return 1 + (nativeExtent - 1) / quality.shadowScale();
    }
}
