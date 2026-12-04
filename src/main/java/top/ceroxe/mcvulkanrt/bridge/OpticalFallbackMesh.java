package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.vertex.MeshData;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;

/** Original model bytes for resource-pack volumes, separate from RT receivers. */
public final class OpticalFallbackMesh {
    public static final OpticalFallbackMesh EMPTY = new OpticalFallbackMesh(new Draw[0]);

    public interface Owner {
        OpticalFallbackMesh mcvulkanrt$opticalFallback();
        default void mcvulkanrt$opticalFallback(OpticalFallbackMesh mesh) { throw new UnsupportedOperationException(); }
    }

    record Draw(byte[] vertices, byte[] indices, int count, IndexType type, MeshData.SortState transparency,
                VisibleBlockAnimations.Usage animations) {
        int indexBytes() {
            if (transparency != null) return count * type.bytes;
            return indices == null ? 0 : indices.length;
        }

        void writeIndices(ByteBuffer target, float cameraX, float cameraY, float cameraZ) {
            if (transparency != null) {
                transparency.writeSortedIndexBuffer(target.order(ByteOrder.nativeOrder()),
                        new TerrainTranslucency.Camera(cameraX, cameraY, cameraZ, RenderSettings.TERRAIN_TRANSLUCENT_SORTING.enabled()));
            } else {
                target.put(indices);
            }
        }
    }

    private final Draw[] layers;

    private OpticalFallbackMesh(Draw[] layers) { this.layers = layers; }

    public boolean isEmpty() { return layers.length == 0; }

    Draw layer(ChunkSectionLayer layer) { return layers[layer.ordinal()]; }

    public static OpticalFallbackMesh capture(SectionCompiler.Results results) {
        if (results.renderedLayers.isEmpty()) return EMPTY;
        var layers = new Draw[CompiledTerrain.LAYER_COUNT];
        results.renderedLayers.forEach((layer, mesh) -> {
            MeshData.SortState transparency = layer == ChunkSectionLayer.TRANSLUCENT ? results.transparencyState : null;
            layers[layer.ordinal()] = new Draw(copy(mesh.vertexBuffer()),
                    transparency == null ? copy(mesh.indexBuffer()) : null, mesh.drawState().indexCount(),
                    mesh.drawState().indexType(), transparency, VisibleBlockAnimations.capture(java.util.List.of(mesh)));
        });
        return new OpticalFallbackMesh(layers);
    }

    private static byte[] copy(ByteBuffer buffer) {
        if (buffer == null) return null;
        var bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        return bytes;
    }
}
