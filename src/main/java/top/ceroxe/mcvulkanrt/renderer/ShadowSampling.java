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
        // Explicit full-raster transmission applies to the shared grid, regardless
        // of how a resident medium was named or whether it is directly visible.
        if (!indirectDiffuse || !RenderSettings.PIXEL_TRANSMISSION.enabled()) return false;
        for (var section : optics.resident()) if (!section.media().isEmpty()) return true;
        return false;
    }

}
