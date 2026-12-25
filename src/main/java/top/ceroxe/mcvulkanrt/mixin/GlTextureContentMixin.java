package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.opengl.GlTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.bridge.GpuTextureContent;

@Mixin(GlTexture.class)
abstract class GlTextureContentMixin implements GpuTextureContent {
    @Unique private long mcvulkanrt$contentRevision;

    @Override public long mcvulkanrt$contentRevision(){return mcvulkanrt$contentRevision;}
    @Override public void mcvulkanrt$written(){mcvulkanrt$contentRevision++;}
}
