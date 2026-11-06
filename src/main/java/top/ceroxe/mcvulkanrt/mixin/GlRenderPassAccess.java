package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets="com.mojang.blaze3d.opengl.GlRenderPass")
public interface GlRenderPassAccess {
    @Accessor("indexBuffer") GpuBuffer mcvulkanrt$indexBuffer();
    @Accessor("vertexBuffers") GpuBufferSlice[] mcvulkanrt$vertexBuffers();
}
