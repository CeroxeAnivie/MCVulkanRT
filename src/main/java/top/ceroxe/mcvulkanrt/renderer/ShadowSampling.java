package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.bridge.OpticalBlockMaterials;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;

/** Sizes the shared RT lighting grid; raster color, depth and output stay native. */
public final class ShadowSampling {
    private ShadowSampling() {}
    // Linear detail follows the actual sample area, not a menu setting.
    // Integral density keeps world lattice phases stable across origin rebases.
    public static int samplesPerBlock(int w,int h,int rasterWidth,int rasterHeight){
        double fraction=((double)w*h)/((double)rasterWidth*rasterHeight);
        return Math.clamp(Math.round(16*Math.sqrt(fraction)),1,16);
    }
    public static int extent(int nativeExtent) {
        return extent(nativeExtent,RenderSettings.SHADOW_SCALE.value(),false);
    }

    static int extent(int nativeExtent,int divisor,boolean pixelAlignedTransmission) {
        if (nativeExtent <= 0) throw new IllegalArgumentException("Empty native viewport");
        return pixelAlignedTransmission ? nativeExtent : 1 + (nativeExtent - 1) / divisor;
    }

    /** The early lease requires the same plane mask as the actual native packet. */
    static boolean canRefineDielectric(int width,int height,int viewportWidth,int viewportHeight) {
        if(!canRefineDirect(width,height,viewportWidth,viewportHeight))return false;
        long rays=(long)Math.ceilDiv(viewportWidth,width)*Math.ceilDiv(viewportHeight,height);
        return (long)viewportWidth*viewportHeight>=32*rays;
    }

    static boolean canRefineDirect(int width,int height,int viewportWidth,int viewportHeight) {
        if(width<=0||height<=0||viewportWidth<width||viewportHeight<height
                ||viewportWidth>4L*width||viewportHeight>4L*height
                ||(viewportWidth==width&&viewportHeight==height))return false;
        long rays=(long)Math.ceilDiv(viewportWidth,width)*Math.ceilDiv(viewportHeight,height);
        long texels=(long)width*height;
        return texels-(texels+3)/4>=rays;
    }

    static boolean pixelAlignedTransmission(TerrainFrame.OpticalSections optics,boolean indirectDiffuse) {
        // Full-raster transmission preserves exact pixel spacing at glass edges, but can
        // multiply the native lighting workload. Keep the quality mode explicit so the
        // ordinary shadow-scale path remains the default.
        if (!indirectDiffuse || !RenderSettings.PIXEL_TRANSMISSION.enabled()) return false;
        // Native publishes gain and transmitted light on the same grid. Use
        // raster pixel centers for glass transmission so crossing a color or
        // coverage edge cannot change a sample shared by several raster pixels.
        // Consider offscreen panes too: their projected light can be visible.
        for (var section : optics.resident()) {
            for (var medium : section.media()) {
                if (OpticalBlockMaterials.isGlassPreset(medium.profileId())) return true;
            }
        }
        return false;
    }

}
