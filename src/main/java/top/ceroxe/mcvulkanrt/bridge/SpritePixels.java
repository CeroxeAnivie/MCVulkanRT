package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;

/** Stable bridge interface; mixin implementation classes are never application types. */
public interface SpritePixels {
    NativeImage mcvulkanrt$image();
    void mcvulkanrt$animation(SpriteAnimation animation);
    default SpriteAnimation mcvulkanrt$animation(){return null;}
    long mcvulkanrt$revision();
    byte[] mcvulkanrt$rgba(int width,int height);
    boolean mcvulkanrt$writeRgba(int width,int height,boolean rgb,byte[] destination);
}
