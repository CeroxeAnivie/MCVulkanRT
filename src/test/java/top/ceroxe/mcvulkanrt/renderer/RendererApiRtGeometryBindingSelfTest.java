package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;

/** Adversarial observation of the final geometry descriptor arrays and rejection boundaries. */
public final class RendererApiRtGeometryBindingSelfTest {
    private RendererApiRtGeometryBindingSelfTest() {
    }

    public static void main(String[] args) {
        BindingKey output = new BindingKey(0, 0);
        BindingKey tlas = new BindingKey(0, 1);
        BindingKey vertexKey = new BindingKey(0, 2);
        BindingKey indexKey = new BindingKey(0, 3);
        BindingKey metadataKey = new BindingKey(0, 4);
        BindingLayout layout = layout(output, tlas, vertexKey, indexKey, metadataKey);
        RayTracingPipelineState pipeline = pipeline(layout);
        PipelineState captured = capturedPipeline();
        RendererApiRtShaderProvider.ResolvedPipeline resolved =
                new RendererApiRtShaderProvider.ResolvedPipeline(pipeline, layout, output, tlas,
                        new RayTracingGeometryMapper.PositionBinding(0, "Position", 0),
                        Map.of(), Map.of(), Set.of(),
                        new RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding(
                                vertexKey, indexKey, metadataKey));

        RendererApiResourceTable resources = new RendererApiResourceTable(16);
        SemanticResourceId vertexA = register(resources, 10L, 32L, 96L);
        SemanticResourceId vertexB = register(resources, 11L, 32L, 96L);
        SemanticResourceId indexA = register(resources, 12L, 64L, 12L);
        SemanticResourceId indexB = register(resources, 13L, 64L, 12L);
        BufferResource metadata = new BufferResource(new RenderResourceId(100L), ResourceVersion.initial(), 64L,
                EnumSet.of(BufferUsage.STORAGE_READ));
        var firstGeometry = geometry(vertexA, indexA, 10L, 12L);
        var secondGeometry = geometry(vertexB, indexB, 11L, 13L);
        var firstDraw = draw(captured, vertexA, indexA);
        var secondDraw = draw(captured, vertexB, indexB);
        var firstInput = input(0);
        var secondInput = input(1);
        BindingSet.Value metadataValue = new BindingSet.BufferValue(metadata, new ByteRange(0L, 64L),
                BindingType.READ_ONLY_STORAGE_BUFFER);
        Map<BindingKey, List<BindingSet.Value>> values = RendererApiRtBindingAssembler.assembleFrame(
                List.of(firstDraw, secondDraw), List.of(firstInput, secondInput), List.of(resolved, resolved),
                List.of(firstGeometry, secondGeometry), Map.of(metadataKey, List.of(metadataValue)), resources);

        // Observe the final descriptor output, not the internal placement maps.
        require(values.get(vertexKey).size() == 2, "vertex descriptor array was not materialized");
        require(values.get(indexKey).size() == 2, "index descriptor array was not materialized");
        require(((BindingSet.BufferValue) values.get(vertexKey).get(0)).buffer().id()
                .equals(resources.buffer(vertexA).id()), "custom index zero selected the wrong vertex source");
        require(((BindingSet.BufferValue) values.get(vertexKey).get(1)).buffer().id()
                .equals(resources.buffer(vertexB).id()), "custom index one selected the wrong vertex source");
        require(((BindingSet.BufferValue) values.get(vertexKey).get(0)).range().equals(new ByteRange(0L, 96L)),
                "vertex descriptor discarded non-position attributes");
        require(((BindingSet.BufferValue) values.get(indexKey).get(1)).range().equals(new ByteRange(0L, 12L)),
                "index descriptor range was not preserved");
        require(values.get(metadataKey).equals(List.of(metadataValue)), "provider metadata binding changed");

        expectFailure(() -> RendererApiRtBindingAssembler.assembleFrame(
                List.of(firstDraw, secondDraw), List.of(firstInput, firstInput), List.of(resolved, resolved),
                List.of(firstGeometry, secondGeometry), Map.of(metadataKey, List.of(metadataValue)), resources));
        expectFailure(() -> RendererApiRtBindingAssembler.assembleFrame(
                List.of(firstDraw, secondDraw), List.of(firstInput, secondInput), List.of(resolved, resolved),
                List.of(firstGeometry, secondGeometry), Map.of(), resources));
        System.out.println("RENDERER_API_RT_GEOMETRY_BINDINGS_OK");
    }

    private static SemanticResourceId register(RendererApiResourceTable resources, long id, long usage, long size) {
        SemanticResourceId result = new SemanticResourceId(id);
        resources.register(result, new SemanticResourceDescriptor.Buffer(usage, size));
        resources.observeContentVersion(result, 1L);
        return result;
    }

    private static RayTracingGeometryMapper.MappedGeometry geometry(SemanticResourceId vertex,
            SemanticResourceId index, long vertexApiId, long indexApiId) {
        BufferResource vertexResource = new BufferResource(new RenderResourceId(vertexApiId), ResourceVersion.initial(),
                96L, EnumSet.of(BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT, BufferUsage.STORAGE_READ));
        BufferResource indexResource = new BufferResource(new RenderResourceId(indexApiId), ResourceVersion.initial(),
                12L, EnumSet.of(BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT, BufferUsage.STORAGE_READ));
        var positions = new ResourceSlice.BufferSlice(vertexResource, new ByteRange(24L, 36L));
        var indices = new ResourceSlice.BufferSlice(indexResource, new ByteRange(0L, 12L));
        var triangle = new AccelerationStructureTriangleGeometry(positions, 12, 3, indices,
                top.ceroxe.rt.renderer.api.AccelerationStructureIndexFormat.UINT32, 3);
        var position = new RayTracingGeometryMapper.PositionBinding(0, "Position", 0);
        var key = new RayTracingGeometryMapper.GeometryKey(vertex, 1L, 24L, 36L, index, 1L, 0L, 12L,
                SemanticDrawState.IndexEncoding.UINT32, 12, 3, 3, 0, position);
        return new RayTracingGeometryMapper.MappedGeometry(key, triangle,
                new RayTracingGeometryMapper.ShaderGeometry(
                        new ResourceSlice.BufferSlice(vertexResource, new ByteRange(0L, 96L)), 24L));
    }

    private static SemanticWorldFrame.Draw draw(PipelineState pipeline, SemanticResourceId vertex,
            SemanticResourceId index) {
        return new SemanticWorldFrame.Draw(pipeline,
                List.of(new SemanticWorldFrame.BufferBinding(0, vertex, 0L, 96L)), index,
                SemanticDrawState.IndexEncoding.UINT32, List.of(), List.of(), false,
                0, 0, 0, 0, 0, 0, 3, 1, 0, true);
    }

    private static RendererApiRtFrameAssembler.DrawInput input(int customIndex) {
        return new RendererApiRtFrameAssembler.DrawInput(
                new top.ceroxe.rt.renderer.api.AffineTransform3x4(
                        1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f,
                        0.0f, 0.0f, 1.0f, 0.0f), customIndex, 0xff, 0, false, false);
    }

    private static BindingLayout layout(BindingKey output, BindingKey tlas, BindingKey vertex,
            BindingKey index, BindingKey metadata) {
        Set<ShaderStage> hit = Set.of(ShaderStage.RAY_CLOSEST_HIT);
        Set<ShaderStage> all = Set.of(ShaderStage.RAY_GENERATION, ShaderStage.RAY_MISS,
                ShaderStage.RAY_CLOSEST_HIT);
        return new BindingLayout(List.of(
                new BindingLayoutEntry(output, BindingType.READ_WRITE_STORAGE_TEXTURE, 1, all, false),
                new BindingLayoutEntry(tlas, BindingType.ACCELERATION_STRUCTURE, 1, all, false),
                new BindingLayoutEntry(vertex, BindingType.READ_ONLY_STORAGE_BUFFER, 2, hit, false),
                new BindingLayoutEntry(index, BindingType.READ_ONLY_STORAGE_BUFFER, 2, hit, false),
                new BindingLayoutEntry(metadata, BindingType.READ_ONLY_STORAGE_BUFFER, 1, hit, false)));
    }

    private static RayTracingPipelineState pipeline(BindingLayout layout) {
        ShaderModule raygen = module(1L, ShaderStage.RAY_GENERATION, layout);
        ShaderModule miss = module(2L, ShaderStage.RAY_MISS, layout);
        ShaderModule closest = module(3L, ShaderStage.RAY_CLOSEST_HIT, layout);
        ShaderProgram program = new ShaderProgram(new RenderResourceId(20L), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(raygen, miss, closest), layout, 0);
        return new RayTracingPipelineState(program,
                List.of(RayTracingShaderGroup.general(raygen), RayTracingShaderGroup.general(miss),
                        RayTracingShaderGroup.triangles(closest, null)), 1);
    }

    private static ShaderModule module(long id, ShaderStage stage, BindingLayout layout) {
        ByteBuffer spirv = ByteBuffer.allocate(20).order(ByteOrder.nativeOrder());
        spirv.putInt(RendererApiSpirvModuleLoader.SPIRV_MAGIC).putInt(0).putInt(0).putInt(0).putInt(0).flip();
        List<BindingLayoutEntry> visible = layout.entries().stream()
                .filter(entry -> entry.visibleStages().contains(stage)).map(entry ->
                        new BindingLayoutEntry(entry.key(), entry.type(), entry.arrayCount(), Set.of(stage),
                                entry.dynamicOffset())).toList();
        return new ShaderModule(new RenderResourceId(id), ResourceVersion.initial(), stage, "main", spirv,
                new ShaderReflection(visible, 0));
    }

    private static PipelineState capturedPipeline() {
        PipelineState.ShaderProgram shaders = new PipelineState.ShaderProgram(
                "captured-vertex", "captured-fragment", "main", "main", Optional.of("void main() {}"),
                Optional.of("void main() {}"), Map.of(), Set.of(), List.of(), Optional.empty());
        return new PipelineState("captured", shaders,
                List.of(new PipelineState.VertexBinding(0, new VertexLayout(12, 0,
                        List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGB32_FLOAT))))),
                PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, false,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty());
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("geometry binding rejection boundary was not enforced");
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
