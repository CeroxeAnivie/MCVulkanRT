package top.ceroxe.mcvulkanrt.capture;

import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;

/** Stack-scoped view of one resolved texture/sampler pair. */
public interface BorrowedTextureBindingView {
    GpuTextureView mcvulkanrt$textureView();

    GpuSampler mcvulkanrt$sampler();
}
