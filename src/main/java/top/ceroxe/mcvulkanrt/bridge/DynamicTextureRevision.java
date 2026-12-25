package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.textures.GpuTexture;

/** Only feature textures requested by the native scene retain an upload snapshot. */
public interface DynamicTextureRevision {
    record Upload(GpuTexture texture,long revision,int width,int height,byte[] rgba) {}
    long mcvulkanrt$revision();
    Upload mcvulkanrt$watchUpload();
    void mcvulkanrt$stopWatchingUpload();
}
