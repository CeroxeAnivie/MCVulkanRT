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

    /** The early lease requires the same plane mask as the actual native packet. */
    static boolean canRefineDielectric(int width,int height,int viewportWidth,int viewportHeight) {
        // Mirror native refinement admission. Native removes the plane when the coarse
        // grid already samples each raster pixel, is too coarse, or cannot fit one job.
        if(viewportWidth<width||viewportHeight<height||viewportWidth>4L*width||viewportHeight>4L*height
                ||(viewportWidth==width&&viewportHeight==height))return false;
        long rays=(1+(viewportWidth-1L)/width)*(1+(viewportHeight-1L)/height);
        long texels=(long)width*height;
        return texels-(texels+3)/4>=rays && (long)viewportWidth*viewportHeight>=32*rays;
    }

    static boolean canRefineDirect(int width,int height,int viewportWidth,int viewportHeight) {
        return width==extent(viewportWidth,4,false)&&height==extent(viewportHeight,4,false)
                &&canRefineDielectric(width,height,viewportWidth,viewportHeight);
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
                String id=medium.profileId();
                if (id.equals("glass") || id.startsWith("stained_glass:")) return true;
            }
        }
        return false;
    }

    /**
     * Alpha-tested terrain is not spatially band-limited: a moving leaf can fall
     * between two coarse RT samples while still covering the native receiver.
     * Keep the ordinary reduced grid for solid-only scenes, but use native pixel
     * centres whenever a cutout section is present in the published terrain.
     */
    static boolean pixelAlignedCutout(TerrainFrame terrain,boolean indirectDiffuse) {
        if (!indirectDiffuse || terrain == null) return false;
        for (var section : terrain.sections()) {
            if (section.mesh().cutout) return true;
        }
        return false;
    }
}
