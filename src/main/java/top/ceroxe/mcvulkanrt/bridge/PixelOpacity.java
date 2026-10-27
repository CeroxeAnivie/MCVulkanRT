package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;

/** A proof for every animation frame, rather than a guess from the current frame. */
public final class PixelOpacity {
    private PixelOpacity() {}
    public static boolean opaque(NativeImage image) {
        for (int y=0;y<image.getHeight();y++) for (int x=0;x<image.getWidth();x++)
            if ((image.getPixel(x,y) >>> 24) != 255) return false;
        return true;
    }
}
