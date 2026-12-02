package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.blaze3d.vertex.TlsfAllocator.Allocation;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import java.util.IdentityHashMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/** Mirrors vanilla allocation ownership into retained draw descriptors, before the upload callback. */
public final class ChunkAllocationBindings extends IdentityHashMap<Object, Allocation> {
    private final UberGpuBuffer<?> heap;
    private final StagingBuffer staging;
    private final int layer;
    private final boolean vertex;

    public ChunkAllocationBindings(UberGpuBuffer<?> heap, StagingBuffer staging, int layer, boolean vertex) {
        this.heap = heap;
        this.staging = staging;
        this.layer = layer;
        this.vertex = vertex;
    }

    @Override
    public Allocation put(Object key, Allocation allocation) {
        Allocation previous = super.put(key, allocation);
        if (key instanceof SectionDrawBindings.Owner owner) {
            SectionDrawBindings bindings = owner.mcvulkanrt$drawBindings();
            if (bindings == null) {
                bindings = new SectionDrawBindings(staging);
                owner.mcvulkanrt$drawBindings(bindings);
            }
            if (bindings.belongsTo(staging)) {
                bindings.update(layer, vertex, heap.getGpuBuffer(allocation), allocation.getOffsetFromHeap());
            }
        }
        return previous;
    }

    @Override
    public Allocation remove(Object key) {
        Allocation previous = super.remove(key);
        if (previous != null) unpublish(key);
        return previous;
    }

    @Override
    public void clear() {
        for (Object key : keySet()) unpublish(key);
        super.clear();
    }

    private void unpublish(Object key) {
        if (key instanceof SectionDrawBindings.Owner owner) {
            SectionDrawBindings bindings = owner.mcvulkanrt$drawBindings();
            if (bindings != null && bindings.belongsTo(staging)) bindings.update(layer, vertex, null, 0);
        }
    }

    public interface Attachment {
        void mcvulkanrt$trackDrawBindings(StagingBuffer staging, ChunkSectionLayer layer, int usage);
    }
}
