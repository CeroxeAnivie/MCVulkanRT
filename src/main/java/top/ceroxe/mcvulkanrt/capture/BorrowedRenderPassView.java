package top.ceroxe.mcvulkanrt.capture;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.util.Map;

/**
 * Stack-scoped access to the exact state consumed by an OpenGL physical draw.
 * Implementations return Minecraft's original arrays and maps; callers must
 * finish reading them before the observer callback returns.
 */
public interface BorrowedRenderPassView {
    CompiledRenderPipeline mcvulkanrt$compiledPipeline();

    RenderPipeline mcvulkanrt$pipelineDescription();

    GpuBufferSlice[] mcvulkanrt$vertexBuffers();

    GpuBuffer mcvulkanrt$indexBuffer();

    IndexType mcvulkanrt$indexType();

    Map<String, GpuBufferSlice> mcvulkanrt$uniforms();

    Map<String, ?> mcvulkanrt$textureBindings();

    boolean mcvulkanrt$hasDepthAttachment();

    int mcvulkanrt$colorAttachmentCount();

    boolean mcvulkanrt$scissorEnabled();

    int mcvulkanrt$scissorX();

    int mcvulkanrt$scissorY();

    int mcvulkanrt$scissorWidth();

    int mcvulkanrt$scissorHeight();
}
