package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.util.IdentityHashMap;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;

/** Immutable slot descriptors for the physical buffers of one chunk-uniform ring. */
public final class SectionUniformSlices {
    private final IdentityHashMap<GpuBuffer, GpuBufferSlice[]> slotsByBuffer = new IdentityHashMap<>();

    public void write(GpuBuffer buffer, int firstBlock, int stride, ChunkSectionInfo[] uniforms, GpuBufferSlice[] result) {
        write(buffer, firstBlock, stride, uniforms.length, uniforms, null, result);
    }

    public void write(GpuBuffer buffer, int firstBlock, int stride, SectionUniformBatch batch, GpuBufferSlice[] result) {
        write(buffer, firstBlock, stride, batch.size(), null, batch, result);
    }

    private void write(GpuBuffer buffer, int firstBlock, int stride, int count, ChunkSectionInfo[] uniforms,
            SectionUniformBatch batch, GpuBufferSlice[] result) {
        // Each physical buffer has the ring's fixed capacity and alignment until resize.
        var slots = slotsByBuffer.get(buffer);
        if (slots == null) {
            slots = new GpuBufferSlice[Math.toIntExact(buffer.size() / stride)];
            slotsByBuffer.put(buffer, slots);
        }
        long offset = (long) firstBlock * stride;
        try (var view = buffer.slice(offset, (long) count * stride).map(false, true)) {
            var bytes = view.data();
            for (int i = 0; i < count; i++) {
                int slot = firstBlock + i;
                var slice = slots[slot];
                if (slice == null) slots[slot] = slice = buffer.slice((long) slot * stride, stride);
                result[i] = slice;
                bytes.position(i * stride);
                if (batch == null) uniforms[i].write(bytes);
                else batch.write(i, bytes);
            }
        }
    }
}
