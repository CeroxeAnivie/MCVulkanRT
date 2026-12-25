package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.textures.GpuTexture;

/** Level-zero write provenance for Minecraft's managed GL command encoder. */
public interface GpuTextureContent {
    long mcvulkanrt$contentRevision();
    void mcvulkanrt$written();

    static void written(GpuTexture texture){
        if(texture instanceof GpuTextureContent content)content.mcvulkanrt$written();
    }
}
