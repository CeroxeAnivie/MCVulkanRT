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
    @Unique private RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$firstSpan;
    @Unique private RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$secondSpan;

    @Override public RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$lastDraw() { return mcvulkanrt$command; }
    @Override public void mcvulkanrt$lastDraw(RenderPass.Draw<GpuBufferSlice[]> draw) {
        mcvulkanrt$command = draw;
        mcvulkanrt$firstSpan = null;
        mcvulkanrt$secondSpan = null;
    }

    @Override public RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$faceDraw(RenderPass.Draw<GpuBufferSlice[]> draw,
            int range, int firstQuad, int quads) {
        int firstVertex = draw.baseVertex() + 4 * firstQuad;
        int count = 6 * quads;
        var previous = range == 0 ? mcvulkanrt$firstSpan : mcvulkanrt$secondSpan;
        if (previous != null && previous.baseVertex() == firstVertex && previous.indexCount() == count) return previous;
        var span = new RenderPass.Draw<>(draw.slot(), draw.vertexBuffer(), null, null, 0, count, firstVertex,
                draw.uniformUploaderConsumer());
        if (range == 0) mcvulkanrt$firstSpan = span;
        else mcvulkanrt$secondSpan = span;
        return span;
    }
}
