package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTraceNormal;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Decodes the authoritative vanilla section buffers before Minecraft closes them.
 *
 * <p>The decoder intentionally reads semantic attributes by name rather than
 * assuming a hard-coded stride. This keeps the oracle valid when a target
 * version changes its vertex layout and turns an incompatible layout into a
 * bounded diagnostic miss instead of silently shifting every field.</p>
 */
/**
 * Shared decoder for live Minecraft compilation and the no-window vanilla
 * oracle. Both callers must derive evidence from the same transient MeshData
 * layout before the buffers are released.
 */
public final class VanillaCompiledSectionTraceCapture {
    private VanillaCompiledSectionTraceCapture() {
    }

    public static SectionRenderTrace capture(
            SectionKey key,
            Map<ChunkSectionLayer, MeshData> renderedLayers
    ) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(renderedLayers, "renderedLayers");
        List<SectionRenderTrace.Quad> quads = new ArrayList<>();
        for (Map.Entry<ChunkSectionLayer, MeshData> entry : renderedLayers.entrySet()) {
            MeshData mesh = entry.getValue();
            if (mesh != null) {
                decodeLayer(entry.getKey().ordinal(), mesh, quads);
            }
        }
        return SectionRenderTrace.vanilla(key, quads);
    }

    private static void decodeLayer(int layer, MeshData mesh, List<SectionRenderTrace.Quad> output) {
        MeshData.DrawState draw = mesh.drawState();
        if (!"QUADS".equals(draw.primitiveTopology().name()) || draw.vertexCount() % 4 != 0) {
            return;
        }
        VertexFormat format = draw.format();
        VertexFormatElement position = required(format, "Position");
        VertexFormatElement color = format.getElement("Color");
        VertexFormatElement uv0 = format.getElement("UV0");
        VertexFormatElement uv2 = format.getElement("UV2");
        int stride = format.getVertexSize();
        ByteBuffer vertices = mesh.vertexBuffer().duplicate().order(ByteOrder.nativeOrder());
        int base = vertices.position();
        long requiredBytes = (long) draw.vertexCount() * stride;
        if (stride <= 0 || requiredBytes > vertices.remaining()) {
            throw new IllegalArgumentException("vanilla section mesh has truncated vertex buffer");
        }
        for (int quad = 0; quad < draw.vertexCount() / 4; quad++) {
            int[] positions = new int[12];
            int[] uvs = unknown(8);
            int[] colors = unknown(4);
            int[] lightmaps = unknown(4);
            for (int vertex = 0; vertex < 4; vertex++) {
                int vertexBase = base + (quad * 4 + vertex) * stride;
                int positionBase = vertexBase + position.offset();
                positions[vertex * 3] = fixed(vertices.getFloat(positionBase));
                positions[vertex * 3 + 1] = fixed(vertices.getFloat(positionBase + Float.BYTES));
                positions[vertex * 3 + 2] = fixed(vertices.getFloat(positionBase + Float.BYTES * 2));
                if (color != null) {
                    colors[vertex] = vertices.getInt(vertexBase + color.offset());
                }
                if (uv0 != null) {
                    int uvBase = vertexBase + uv0.offset();
                    uvs[vertex * 2] = uv16(vertices.getFloat(uvBase));
                    uvs[vertex * 2 + 1] = uv16(vertices.getFloat(uvBase + Float.BYTES));
                }
                if (uv2 != null) {
                    int uvBase = vertexBase + uv2.offset();
                    lightmaps[vertex] = Short.toUnsignedInt(vertices.getShort(uvBase))
                            | (Short.toUnsignedInt(vertices.getShort(uvBase + Short.BYTES)) << 16);
                }
            }
            output.add(new SectionRenderTrace.Quad(
                    layer,
                    SectionRenderTrace.UNKNOWN,
                    SectionRenderTrace.UNKNOWN,
                    SectionRenderTrace.UNKNOWN,
                    positions,
                    SectionTraceNormal.fromFixedPositions(positions),
                    uvs,
                    colors,
                    lightmaps
            ));
        }
    }

    private static VertexFormatElement required(VertexFormat format, String name) {
        VertexFormatElement element = format.getElement(name);
        if (element == null) {
            throw new IllegalArgumentException("vanilla section mesh has no " + name + " attribute");
        }
        return element;
    }

    private static int fixed(float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("vanilla section mesh has non-finite position");
        }
        return Math.round(value * SectionTriangleMesh.POSITION_SCALE);
    }

    private static int uv16(float value) {
        if (!Float.isFinite(value)) {
            return SectionRenderTrace.UNKNOWN;
        }
        return Math.round(Math.max(0.0F, Math.min(1.0F, value)) * 65535.0F);
    }

    private static int[] unknown(int count) {
        int[] values = new int[count];
        java.util.Arrays.fill(values, SectionRenderTrace.UNKNOWN);
        return values;
    }
}
