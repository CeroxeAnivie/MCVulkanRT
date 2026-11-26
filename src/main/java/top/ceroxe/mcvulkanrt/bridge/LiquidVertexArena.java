package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.IdentityHashMap;
import java.util.TreeMap;
import org.lwjgl.system.MemoryUtil;

/** Render-thread-owned vertex ranges shared by both liquid passes. */
final class LiquidVertexArena {
    private static final int STRIDE = LiquidMesh.STRIDE_FLOATS * Float.BYTES;
    private final IdentityHashMap<LiquidMesh, Range> meshes = new IdentityHashMap<>();
    private final TreeMap<Integer, Integer> free = new TreeMap<>();
    private GpuBuffer buffer;
    private int tail;

    int use(CommandEncoder encoder, LiquidMesh mesh, long frame) {
        var range = meshes.get(mesh);
        if (range == null) {
            int vertices = mesh.vertexCount();
            int offset = allocate(vertices, encoder);
            int bytes = Math.multiplyExact(vertices, STRIDE);
            var data = MemoryUtil.memAlloc(bytes);
            try {
                data.asFloatBuffer().put(mesh.vertices());
                var staged = encoder.transientMemory().uploadGpu(data, Float.BYTES, GpuBuffer.USAGE_COPY_SRC);
                encoder.copyToBuffer(staged, buffer.slice((long) offset * STRIDE, bytes));
            } finally {
                MemoryUtil.memFree(data);
            }
            range = new Range(offset, vertices);
            meshes.put(mesh, range);
        }
        range.touched = frame;
        return range.offset;
    }

    GpuBuffer buffer() { return buffer; }

    void expire(long frame) {
        var it = meshes.values().iterator();
        while (it.hasNext()) {
            var range = it.next();
            if (frame - range.touched <= 180) continue;
            release(range.offset, range.vertices);
            it.remove();
        }
        if (meshes.isEmpty()) close();
    }

    void close() {
        meshes.clear();
        free.clear();
        tail = 0;
        if (buffer != null) buffer.close();
        buffer = null;
    }

    private int allocate(int vertices, CommandEncoder encoder) {
        for (var it = free.entrySet().iterator(); it.hasNext();) {
            var span = it.next();
            int size = span.getValue();
            if (size < vertices) continue;
            int offset = span.getKey();
            it.remove();
            if (size > vertices) free.put(offset + vertices, size - vertices);
            return offset;
        }
        int offset = tail;
        int end = Math.addExact(offset, vertices);
        long required = (long) end * STRIDE;
        if (buffer == null || buffer.size() < required) {
            long capacity = Math.max(2L << 20, Long.highestOneBit(required - 1) * 2);
            var next = RenderSystem.getDevice().createBuffer(() -> "MCVulkanRT liquid mesh arena",
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_COPY_DST, capacity);
            if (buffer != null) {
                long liveBytes = (long) tail * STRIDE;
                encoder.copyToBuffer(buffer.slice(0, liveBytes), next.slice(0, liveBytes));
                buffer.close();
            }
            buffer = next;
        }
        tail = end;
        return offset;
    }

    private void release(int offset, int vertices) {
        var previous = free.lowerEntry(offset);
        if (previous != null && previous.getKey() + previous.getValue() == offset) {
            offset = previous.getKey();
            vertices += previous.getValue();
            free.remove(offset);
        }
        var next = free.ceilingEntry(offset);
        if (next != null && offset + vertices == next.getKey()) {
            vertices += next.getValue();
            free.remove(next.getKey());
        }
        if (offset + vertices == tail) tail = offset;
        else free.put(offset, vertices);
    }

    private static final class Range {
        final int offset, vertices;
        long touched;
        Range(int offset, int vertices) { this.offset = offset; this.vertices = vertices; }
    }
}
