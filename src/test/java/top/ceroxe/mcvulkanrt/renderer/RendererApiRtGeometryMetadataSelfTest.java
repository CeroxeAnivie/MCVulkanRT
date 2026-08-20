package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteOrder;
import java.util.EnumSet;
import java.util.List;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/** Executable checks for the exact hit-shader geometry metadata ABI. */
public final class RendererApiRtGeometryMetadataSelfTest {
    private RendererApiRtGeometryMetadataSelfTest() {
    }

    public static void main(String[] args) {
        BufferResource vertex = new BufferResource(new RenderResourceId(11L), ResourceVersion.initial(), 96L,
                EnumSet.of(BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
        BufferResource index = new BufferResource(new RenderResourceId(12L), ResourceVersion.initial(), 12L,
                EnumSet.of(BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
        var position = new RayTracingGeometryMapper.PositionBinding(0, "Position", 0);
        var geometry = new AccelerationStructureTriangleGeometry(
                new ResourceSlice.BufferSlice(vertex, new ByteRange(24L, 36L)), 12, 3,
                new ResourceSlice.BufferSlice(index, new ByteRange(0L, 12L)),
                top.ceroxe.rt.renderer.api.AccelerationStructureIndexFormat.UINT32, 3);
        var key = new RayTracingGeometryMapper.GeometryKey(new SemanticResourceId(1L), 1L, 24L, 36L,
                new SemanticResourceId(2L), 1L, 0L, 12L, SemanticDrawState.IndexEncoding.UINT32,
                12, 3, 3, 0, position);
        var mapped = new RayTracingGeometryMapper.MappedGeometry(key, geometry,
                new RayTracingGeometryMapper.ShaderGeometry(
                        new ResourceSlice.BufferSlice(vertex, new ByteRange(0L, 96L)), 24L));
        var input = new RendererApiRtFrameAssembler.DrawInput(identity(), 3, 0xff, 0, false, false);
        var encoded = RendererApiRtGeometryMetadata.encode(List.of(mapped), List.of(input), 8)
                .order(ByteOrder.LITTLE_ENDIAN);
        int offset = 3 * RendererApiRtGeometryMetadata.RECORD_BYTES;
        require(encoded.getInt(offset) == 12, "vertex stride was not encoded");
        require(encoded.getInt(offset + 4) == 3, "vertex count was not encoded");
        require(encoded.getInt(offset + 8) == 3, "index count was not encoded");
        require(encoded.getInt(offset + 12) == RendererApiRtGeometryMetadata.INDEX_UINT32,
                "index encoding was not encoded");
        require(encoded.getLong(offset + 16) == 24L, "position offset was not encoded");
        require(encoded.getLong(offset + 24) == 96L, "full shader vertex range was not encoded");
        require(encoded.getLong(offset + 32) == 12L, "index range was not encoded");
        expectFailure(() -> RendererApiRtGeometryMetadata.encode(List.of(mapped), List.of(input), 3));
        System.out.println("RENDERER_API_RT_GEOMETRY_METADATA_OK");
    }

    private static top.ceroxe.rt.renderer.api.AffineTransform3x4 identity() {
        return new top.ceroxe.rt.renderer.api.AffineTransform3x4(
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f);
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("geometry metadata capacity failure was accepted");
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
