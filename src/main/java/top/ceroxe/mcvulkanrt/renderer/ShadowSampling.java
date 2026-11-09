package top.ceroxe.mcvulkanrt.renderer;

/** Only the shadow mask is sampled sparsely. Minecraft color, depth and output stay native. */
public final class ShadowSampling {
    public static final int SCALE = Math.clamp(Integer.getInteger("mcvulkanrt.shadowScale", 3), 1, 5);
    private ShadowSampling() {}
    public static int extent(int nativeExtent) {
        if (nativeExtent <= 0) throw new IllegalArgumentException("Empty native viewport");
        return 1 + (nativeExtent - 1) / SCALE;
    }
}
