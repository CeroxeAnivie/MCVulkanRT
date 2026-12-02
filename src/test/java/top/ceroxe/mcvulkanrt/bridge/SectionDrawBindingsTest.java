package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSectionBufferSlice;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

final class SectionDrawBindingsTest {
    @Test void layerTraversalMatchesVanillaOrderForEveryUploadCombination() {
        var bindings = new SectionDrawBindings(null);
        var vertex = new Buffer(GpuBuffer.USAGE_VERTEX);
        var index = new Buffer(GpuBuffer.USAGE_INDEX);
        var layers = ChunkSectionLayer.values();
        var encountered = new ArrayList<List<ChunkSectionLayer>>();
        var reference = new ArrayList<List<ChunkSectionLayer>>();
        for (int mask = 0; mask < 1 << layers.length; mask++) {
            for (var layer : layers) {
                int i = layer.ordinal();
                bindings.update(i, false, index, i * 4);
                bindings.update(i, true, (mask & (1 << i)) == 0 ? null : vertex, i * 16);
            }
            var expected = new ArrayList<ChunkSectionLayer>();
            for (var layer : layers) if (bindings.draw(layer.ordinal()) != null) expected.add(layer);
            reference.add(expected);
            encountered.add(List.of(bindings.drawableLayers()));
        }
        assertEquals(reference, encountered);
        assertEquals(24, reference.size() * layers.length);
        assertEquals(12, encountered.stream().mapToInt(List::size).sum());
        for (var layer : layers) bindings.update(layer.ordinal(), true, null, 0);
        assertSame(SectionDrawBindings.noLayers(), bindings.drawableLayers());
    }

    @Test
    void uploadReplacementAndRetirementMatchLiveVanillaSlices() {
        var bindings = new SectionDrawBindings(null);
        var vertices = new Buffer(GpuBuffer.USAGE_VERTEX);
        var indices = new Buffer(GpuBuffer.USAGE_INDEX);
        var sortedIndices = new Buffer(GpuBuffer.USAGE_INDEX);

        bindings.update(0, false, indices, 24);
        assertNull(bindings.draw(0));
        bindings.update(0, true, vertices, 128);
        var first = bindings.draw(0);
        assertEquals(new RenderSectionBufferSlice(vertices, 128, indices, 24), first);
        assertSame(first, bindings.draw(0));

        bindings.update(0, false, null, 0);
        assertEquals(new RenderSectionBufferSlice(vertices, 128, null, 0), bindings.draw(0));
        bindings.update(0, false, sortedIndices, 48);
        assertEquals(new RenderSectionBufferSlice(vertices, 128, sortedIndices, 48), bindings.draw(0));
        assertEquals(new RenderSectionBufferSlice(vertices, 128, indices, 24), first);

        bindings.update(1, true, vertices, 256);
        bindings.update(0, true, null, 0);
        assertNull(bindings.draw(0));
        assertEquals(new RenderSectionBufferSlice(vertices, 256, null, 0), bindings.draw(1));
        bindings.update(0, true, vertices, 512);
        assertEquals(new RenderSectionBufferSlice(vertices, 512, sortedIndices, 48), bindings.draw(0));
        bindings.update(0, false, null, 0);
        bindings.update(0, true, null, 0);
        assertNull(bindings.draw(0));
    }

    private static final class Buffer extends GpuBuffer {
        private Buffer(int usage) { super(usage, 1024); }
        @Override public boolean isClosed() { return false; }
        @Override public void close() {}
        @Override public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            throw new UnsupportedOperationException();
        }
    }
}
