package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlSampler;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.capture.BorrowedTextureBindingView;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlRenderPass$TextureViewAndSampler", remap = false)
public abstract class MCVulkanRTTextureBindingMixin implements BorrowedTextureBindingView {
    @Shadow public abstract GlTextureView view();
    @Shadow public abstract GlSampler sampler();

    @Override
    public GpuTextureView mcvulkanrt$textureView() {
        return view();
    }

    @Override
    public GpuSampler mcvulkanrt$sampler() {
        return sampler();
    }
}
