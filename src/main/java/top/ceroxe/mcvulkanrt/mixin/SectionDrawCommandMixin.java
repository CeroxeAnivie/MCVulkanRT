package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPass;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSectionBufferSlice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.bridge.SectionDrawCommands;

@Mixin(RenderSectionBufferSlice.class)
abstract class SectionDrawCommandMixin implements SectionDrawCommands.Slice {
    @Unique private RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$command;

    @Override public RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$lastDraw() { return mcvulkanrt$command; }
    @Override public void mcvulkanrt$lastDraw(RenderPass.Draw<GpuBufferSlice[]> draw) { mcvulkanrt$command = draw; }
}
