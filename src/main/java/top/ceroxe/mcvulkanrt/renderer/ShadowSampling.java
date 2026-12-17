package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;

/** Sizes the shared RT lighting grid; raster color, depth and output stay native. */
public final class ShadowSampling {
    private ShadowSampling() {}
    public static int extent(int nativeExtent) {
        return extent(nativeExtent,RenderSettings.SHADOW_SCALE.value(),false);
    }

    static int extent(int nativeExtent,int divisor,boolean pixelAlignedTransmission) {
        if (nativeExtent <= 0) throw new IllegalArgumentException("Empty native viewport");
        return pixelAlignedTransmission ? nativeExtent : 1 + (nativeExtent - 1) / divisor;
    }

    static boolean pixelAlignedTransmission(TerrainFrame.OpticalSections optics,boolean indirectDiffuse) {
        if (!indirectDiffuse) return false;
        // Native publishes gain and transmitted light on the same grid. Use
        // raster pixel centers for glass transmission so crossing a color or
        // coverage edge cannot change a sample shared by several raster pixels.
        // Consider offscreen panes too: their projected light can be visible.
        for (var section : optics.resident()) {
            for (var medium : section.media()) {
                String id=medium.profileId();
                if (id.equals("glass") || id.startsWith("stained_glass:")) return true;
            }
        }
        return false;
    }
}
