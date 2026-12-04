package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPass;
import java.util.ArrayList;
import java.util.function.BiConsumer;

/** Render-thread reuse of MC's immutable section commands. Only the ordinal lives across UBO frames. */
public final class SectionDrawCommands {
    private final ArrayList<SectionUniform> uniforms = new ArrayList<>();

    private record SectionUniform(int index) implements BiConsumer<GpuBufferSlice[], RenderPass.UniformUploader> {
        @Override public void accept(GpuBufferSlice[] frame, RenderPass.UniformUploader uploader) {
            uploader.upload("ChunkSection", frame[index]);
        }
    }

    // The slice owns its command. Replacing or dropping the published slice also drops this cache entry.
    public interface Slice {
        RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$lastDraw();
        void mcvulkanrt$lastDraw(RenderPass.Draw<GpuBufferSlice[]> draw);
        RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$faceDraw(RenderPass.Draw<GpuBufferSlice[]> draw, int range, int firstQuad, int quads);
    }

    public RenderPass.Draw<GpuBufferSlice[]> resolve(Slice slice, int sectionUboIndex, int slot,
            GpuBuffer vertexBuffer, GpuBuffer indexBuffer, IndexType indexType, int firstIndex,
            int indexCount, int baseVertex) {
        while (uniforms.size() <= sectionUboIndex) uniforms.add(new SectionUniform(uniforms.size()));
        var uniform = uniforms.get(sectionUboIndex);
        var previous = slice.mcvulkanrt$lastDraw();
        if (previous != null && previous.uniformUploaderConsumer() == uniform && previous.slot() == slot
                && previous.vertexBuffer() == vertexBuffer && previous.indexBuffer() == indexBuffer
                && previous.indexType() == indexType && previous.firstIndex() == firstIndex
                && previous.indexCount() == indexCount && previous.baseVertex() == baseVertex) return previous;
        var draw = new RenderPass.Draw<GpuBufferSlice[]>(slot, vertexBuffer, indexBuffer, indexType,
                firstIndex, indexCount, baseVertex, uniform);
        slice.mcvulkanrt$lastDraw(draw);
        return draw;
    }
}
