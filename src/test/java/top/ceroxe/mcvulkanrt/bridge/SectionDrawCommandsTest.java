package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPass;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionDrawCommandsTest {
    static final class Slice implements SectionDrawCommands.Slice {
        RenderPass.Draw<GpuBufferSlice[]> last;
        public RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$lastDraw() { return last; }
        public void mcvulkanrt$lastDraw(RenderPass.Draw<GpuBufferSlice[]> draw) { last = draw; }
        public RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$faceDraw(RenderPass.Draw<GpuBufferSlice[]> draw,
                int range, int firstQuad, int quads) { throw new UnsupportedOperationException(); }
    }

    private static final class Buffer extends GpuBuffer {
        Buffer() { super(USAGE_VERTEX | USAGE_INDEX | USAGE_UNIFORM, 1024); }
        public void close() {}
        public boolean isClosed() { return false; }
        public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            throw new UnsupportedOperationException();
        }
    }

    @Test void reusesOnlyMatchingCommandsAndUploadsTheSuppliedFrame() {
        var cache = new SectionDrawCommands();
        var slice = new Slice();
        var vertices = new Buffer();
        var first = cache.resolve(slice, 1, 0, vertices, null, null, 0, 96, 24);
        assertSame(first, cache.resolve(slice, 1, 0, vertices, null, null, 0, 96, 24));
        var anotherLayer = cache.resolve(new Slice(), 1, 0, vertices, null, null, 0, 18, 0);
        assertSame(first.uniformUploaderConsumer(), anotherLayer.uniformUploaderConsumer());
        var moved = cache.resolve(slice, 0, 0, vertices, null, null, 0, 96, 24);
        assertNotSame(first, moved);
        var a = vertices.slice(0, 256);
        var b = vertices.slice(256, 256);
        var c = vertices.slice(512, 256);
        assertUpload(first, new GpuBufferSlice[]{a, b}, b);
        assertUpload(first, new GpuBufferSlice[]{b, c}, c);
        assertUpload(moved, new GpuBufferSlice[]{a, b}, a);
        assertNull(first.indexBuffer());
        assertNull(first.indexType());
    }

    private static void assertUpload(RenderPass.Draw<GpuBufferSlice[]> draw, GpuBufferSlice[] frame, GpuBufferSlice expected) {
        GpuBufferSlice[] output = new GpuBufferSlice[1];
        draw.uniformUploaderConsumer().accept(frame, (name, value) -> {
            assertEquals("ChunkSection", name);
            output[0] = value;
        });
        assertSame(expected, output[0]);
    }

    @Test void replacementResortAndRetirementLeaveSubmittedDrawsIntact() {
        var cache = new SectionDrawCommands();
        var slice = new Slice();
        var v = new Buffer(); var v2 = new Buffer(); var i = new Buffer(); var i2 = new Buffer();
        var original = cache.resolve(slice, 0, 0, v, i, IndexType.SHORT, 4, 24, 2);
        RenderPass.Draw<?> prior = original;
        for (var current : new RenderPass.Draw<?>[]{
                cache.resolve(slice, 0, 0, v2, i, IndexType.SHORT, 4, 24, 2),
                cache.resolve(slice, 0, 0, v2, i2, IndexType.SHORT, 4, 24, 2),
                cache.resolve(slice, 0, 0, v2, i2, IndexType.INT, 4, 24, 2),
                cache.resolve(slice, 0, 0, v2, i2, IndexType.INT, 8, 24, 2),
                cache.resolve(slice, 0, 0, v2, i2, IndexType.INT, 8, 18, 2),
                cache.resolve(slice, 0, 0, v2, i2, IndexType.INT, 8, 18, 6),
                cache.resolve(slice, 0, 1, v2, i2, IndexType.INT, 8, 18, 6)}) {
            assertNotSame(prior, current);
            prior = current;
        }
        assertSame(v, original.vertexBuffer()); assertSame(i, original.indexBuffer());
        assertEquals(IndexType.SHORT, original.indexType()); assertEquals(4, original.firstIndex());
        var replacement = cache.resolve(new Slice(), 0, 1, v2, i2, IndexType.INT, 8, 18, 6);
        assertNotSame(prior, replacement);
        assertEquals(prior, replacement);
    }
}
