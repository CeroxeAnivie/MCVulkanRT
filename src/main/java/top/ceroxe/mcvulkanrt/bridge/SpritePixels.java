package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;

/** Stable bridge interface; mixin implementation classes are never application types. */
public interface SpritePixels {
    NativeImage mcvulkanrt$image();
    void mcvulkanrt$animation(SpriteAnimation animation);
    SpriteAnimation mcvulkanrt$animation();
    long mcvulkanrt$revision();
    boolean mcvulkanrt$writeRgba(int width,int height,boolean rgb,byte[] destination);
    int mcvulkanrt$currentFrameIndex();
    int mcvulkanrt$frameColumns();
}
