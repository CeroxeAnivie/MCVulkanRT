package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.RenderSettings;

/** Only the shadow mask is sampled sparsely. Minecraft color, depth and output stay native. */
public final class ShadowSampling {
    private ShadowSampling() {}
    public static int extent(int nativeExtent) {
        if (nativeExtent <= 0) throw new IllegalArgumentException("Empty native viewport");
        return 1 + (nativeExtent - 1) / RenderSettings.SHADOW_SCALE.value();
    }
}
