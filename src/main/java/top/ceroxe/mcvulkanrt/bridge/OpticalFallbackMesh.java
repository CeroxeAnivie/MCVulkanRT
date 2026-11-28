package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;

/** Original model bytes for resource-pack volumes, separate from RT receivers. */
public final class OpticalFallbackMesh {
    public static final OpticalFallbackMesh EMPTY = new OpticalFallbackMesh(new Draw[0]);

    public interface Owner {
        OpticalFallbackMesh mcvulkanrt$opticalFallback();
        default void mcvulkanrt$opticalFallback(OpticalFallbackMesh mesh) { throw new UnsupportedOperationException(); }
    }

    record Draw(byte[] vertices, byte[] indices, int count, IndexType type) {}

    private final Draw[] layers;

    private OpticalFallbackMesh(Draw[] layers) { this.layers = layers; }

    public boolean isEmpty() { return layers.length == 0; }

    Draw layer(ChunkSectionLayer layer) { return layers[layer.ordinal()]; }

    public static OpticalFallbackMesh capture(SectionCompiler.Results results) {
        if (results.renderedLayers.isEmpty()) return EMPTY;
        var layers = new Draw[CompiledTerrain.LAYER_COUNT];
        results.renderedLayers.forEach((layer, mesh) -> layers[layer.ordinal()] = new Draw(
                copy(mesh.vertexBuffer()), copy(mesh.indexBuffer()), mesh.drawState().indexCount(), mesh.drawState().indexType()));
        return new OpticalFallbackMesh(layers);
    }

    private static byte[] copy(ByteBuffer buffer) {
        if (buffer == null) return null;
        var bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        return bytes;
    }
}
