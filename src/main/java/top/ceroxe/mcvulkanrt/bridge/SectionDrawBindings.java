package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.vertex.StagingBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSectionBufferSlice;

/** Immutable draw descriptors published under the dispatcher's terrain-copy lock. */
public final class SectionDrawBindings {
    // Three layers in MC 26.2. Each subset shares one array in vanilla iteration order.
    private static final ChunkSectionLayer[][] DRAWABLE_LAYERS = buildLayerSubsets();
    private final StagingBuffer staging;
    // A layer normally holds a draw. The uploader can temporarily publish its index first.
    private final Object[] layers = new Object[CompiledTerrain.LAYER_COUNT];
    private int vertexMask;

    private static ChunkSectionLayer[][] buildLayerSubsets() {
        var all = ChunkSectionLayer.values();
        var subsets = new ChunkSectionLayer[1 << all.length][];
        for (int mask = 0; mask < subsets.length; mask++) {
            var ordered = new ChunkSectionLayer[Integer.bitCount(mask)];
            int count = 0;
            for (var layer : all) {
                if ((mask & (1 << layer.ordinal())) != 0) ordered[count++] = layer;
            }
            subsets[mask] = ordered;
        }
        return subsets;
    }

    /** Iterate only. A pending index by itself has no drawable vertex slice. */
    public ChunkSectionLayer[] drawableLayers() { return DRAWABLE_LAYERS[vertexMask]; }

    public static ChunkSectionLayer[] noLayers() { return DRAWABLE_LAYERS[0]; }

    public SectionDrawBindings(StagingBuffer staging) {
        this.staging = staging;
    }

    public boolean belongsTo(StagingBuffer staging) {
        return this.staging == staging;
    }

    public RenderSectionBufferSlice draw(int layer) {
        return layers[layer] instanceof RenderSectionBufferSlice binding ? binding : null;
    }

    public void update(int layer, boolean vertex, GpuBuffer buffer, long offset) {
        Object current = layers[layer];
        if (vertex) {
            int bit = 1 << layer;
            if (buffer == null) vertexMask &= ~bit;
            else vertexMask |= bit;
            GpuBuffer indexBuffer = null;
            long indexOffset = 0;
            if (current instanceof RenderSectionBufferSlice draw) {
                indexBuffer = draw.indexBuffer();
                indexOffset = draw.indexBufferOffset();
            } else if (current instanceof PendingIndex index) {
                indexBuffer = index.buffer();
                indexOffset = index.offset();
            }
            layers[layer] = buffer != null
                    ? new RenderSectionBufferSlice(buffer, offset, indexBuffer, indexOffset)
                    : pendingIndex(indexBuffer, indexOffset);
        } else if (current instanceof RenderSectionBufferSlice draw) {
            layers[layer] = new RenderSectionBufferSlice(draw.vertexBuffer(), draw.vertexBufferOffset(), buffer, offset);
        } else {
            layers[layer] = pendingIndex(buffer, offset);
        }
    }

    private static PendingIndex pendingIndex(GpuBuffer buffer, long offset) {
        return buffer == null ? null : new PendingIndex(buffer, offset);
    }

    private record PendingIndex(GpuBuffer buffer, long offset) {}

    public interface Owner {
        SectionDrawBindings mcvulkanrt$drawBindings();

        void mcvulkanrt$drawBindings(SectionDrawBindings bindings);
    }

    public interface Dispatcher {
        StagingBuffer mcvulkanrt$stagingBuffer();
    }
}
