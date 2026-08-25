package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;

/** Focused executable checks for the explicit RT pack and frame assembly boundary. */
public final class RendererApiRtAssemblySelfTest {
    private RendererApiRtAssemblySelfTest() {
    }

    public static void main(String[] args) {
        RayTracingPipelineState pipeline = pipeline();
        BindingLayout layout = pipeline.program().bindingLayout();
        RendererApiRtReflectionGate.require(pipeline, layout);
        require(RendererApiRtReflectionGate.validate(pipeline, layout).accepted(),
                "complete RT reflection was rejected");

        PipelineState captured = capturedPipeline();
        RendererApiRtShaderProvider.ResolvedPipeline resolved =
                new RendererApiRtShaderProvider.ResolvedPipeline(pipeline, layout,
                        new BindingKey(0, 0), new BindingKey(0, 1),
                        new RayTracingGeometryMapper.PositionBinding(0, "Position", 0));
        RendererApiRtShaderPack pack = new RendererApiRtShaderPack.Builder("pack").add(captured, resolved).build();
        require(pack.resolve(captured).isPresent(), "content-keyed RT pack did not resolve its entry");
        require(RendererApiRtShaderPack.contentIdentity(new byte[]{1, 2}, List.of("b", "a"))
                        .equals(RendererApiRtShaderPack.contentIdentity(new byte[]{1, 2}, List.of("a", "b"))),
                "shader-pack identity is not order independent");

        BindingLayout missing = new BindingLayout(List.of(new BindingLayoutEntry(new BindingKey(0, 0),
                top.ceroxe.rt.renderer.api.BindingType.READ_WRITE_STORAGE_TEXTURE, 1,
                Set.of(ShaderStage.RAY_GENERATION), false)));
        require(!RendererApiRtReflectionGate.validate(pipeline, missing).accepted(),
                "incomplete reflected layout was accepted");

        RendererApiResourceTable resources = new RendererApiResourceTable(8);
        RendererApiRtFrameAssembler assembler = new RendererApiRtFrameAssembler(
                resources, pack,
                (draw, shader, table, assets, index) -> Optional.empty(),
                (context, table, assets) -> Optional.empty(), 8, 99L);
        SemanticViewState view = new SemanticViewState(0, 0, 0, 0, 0, 70, 1024,
                "AIR", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identity(), identity(), identity(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f,
                        0f, 1f, 0f, 1f, 1f, 1f));
        SemanticWorldFrame empty = new SemanticWorldFrame(
                1L, 1, 1, view, true, null, List.of(), Map.of(), 0L);
        top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets emptyAssets =
                new top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets(8, 1024);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.begin(empty.sequence());
        SemanticFramePackage emptyPackage = builder.seal(empty, emptyAssets);
        require(assembler.prepare(emptyPackage).isEmpty(),
                "empty captured frame entered RT assembly");
        require(assembler.lastFailure() != null, "assembly rejection was not observable");
        assembler.close();
        emptyPackage.close();
        verifyExplicitPerDrawBindings(captured);
        verifyOutputAndGeneratedResourceRetryContracts();
    }

    /**
     * Exercises the consumer-facing lifecycle: an admitted resource whose trace was rejected
     * must be written again, while an accepted static initialization may be reused.  It also
     * proves the output image supports the exact clear used to establish local RT visibility.
     */
    private static void verifyOutputAndGeneratedResourceRetryContracts() {
        require(RendererApiRtOutputResource.create(100L, 1, 1, FrameOutputFormat.SDR_RGBA8, 0L)
                        .texture().usage().contains(top.ceroxe.rt.renderer.api.TextureUsage.COPY_DESTINATION),
                "RT output cannot be initialized by the required exact clear");
        require(RendererApiRtFrameAssembler.requiresGeneratedWrite(false, false, false),
                "new generated resource skipped its initial write");
        require(RendererApiRtFrameAssembler.requiresGeneratedWrite(true, false, false),
                "published but uninitialized generated resource skipped its retry write");
        require(!RendererApiRtFrameAssembler.requiresGeneratedWrite(true, true, false),
                "accepted static generated initialization was rewritten");
        require(RendererApiRtFrameAssembler.requiresGeneratedWrite(true, true, true),
                "dynamic generated resource skipped its required update");
        require(!RendererApiRuntime.shouldSuppressVanillaPresent(false, true, false),
                "vanilla was suppressed before the first RT frame became visible");
        require(RendererApiRuntime.shouldSuppressVanillaPresent(true, true, false),
                "failed RT world frame was allowed to expose vanilla after takeover");
        require(!RendererApiRuntime.shouldSuppressVanillaPresent(true, true, true),
                "a composed RT frame was incorrectly suppressed");
        require(!RendererApiRuntime.shouldSuppressVanillaPresent(true, false, false),
                "GUI-only host frame was incorrectly suppressed");
    }

    private static RayTracingPipelineState pipeline() {
        BindingKey output = new BindingKey(0, 0);
        BindingKey tlas = new BindingKey(0, 1);
        Set<ShaderStage> all = Set.of(ShaderStage.RAY_GENERATION, ShaderStage.RAY_MISS,
                ShaderStage.RAY_CLOSEST_HIT, ShaderStage.RAY_ANY_HIT);
        BindingLayout layout = new BindingLayout(List.of(
                new BindingLayoutEntry(output, top.ceroxe.rt.renderer.api.BindingType.READ_WRITE_STORAGE_TEXTURE,
                        1, all, false),
                new BindingLayoutEntry(tlas, top.ceroxe.rt.renderer.api.BindingType.ACCELERATION_STRUCTURE,
                        1, all, false)));
        return pipeline(layout, 1L);
    }

    private static RayTracingPipelineState pipeline(BindingLayout layout, long firstModuleId) {
        ShaderModule rgen = module(firstModuleId, ShaderStage.RAY_GENERATION, layout);
        ShaderModule miss = module(firstModuleId + 1L, ShaderStage.RAY_MISS, layout);
        ShaderModule chit = module(firstModuleId + 2L, ShaderStage.RAY_CLOSEST_HIT, layout);
        ShaderModule ahit = module(firstModuleId + 3L, ShaderStage.RAY_ANY_HIT, layout);
        ShaderProgram program = new ShaderProgram(new RenderResourceId(10), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(rgen, miss, chit, ahit), layout, 0);
        return new RayTracingPipelineState(program,
                List.of(RayTracingShaderGroup.general(rgen), RayTracingShaderGroup.triangles(chit, ahit)), 1);
    }

    private static ShaderModule module(long id, ShaderStage stage, BindingLayout layout) {
        Set<ShaderStage> visible = Set.of(stage);
        ShaderReflection reflection = new ShaderReflection(layout.entries().stream().map(entry ->
                new BindingLayoutEntry(entry.key(), entry.type(), entry.arrayCount(), visible,
                        entry.dynamicOffset())).toList(), 0);
        ByteBuffer bytes = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder());
        bytes.putInt(RendererApiSpirvModuleLoader.SPIRV_MAGIC).putInt(0).putInt(0).putInt(0).putInt(0).flip();
        return new ShaderModule(new RenderResourceId(id), ResourceVersion.initial(), stage, "main", bytes, reflection);
    }

    private static void verifyExplicitPerDrawBindings(PipelineState captured) {
        BindingKey output = new BindingKey(0, 0);
        BindingKey tlas = new BindingKey(0, 1);
        BindingKey transform = new BindingKey(0, 2);
        Set<ShaderStage> all = Set.of(ShaderStage.RAY_GENERATION, ShaderStage.RAY_MISS,
                ShaderStage.RAY_CLOSEST_HIT, ShaderStage.RAY_ANY_HIT);
        BindingLayout layout = new BindingLayout(List.of(
                new BindingLayoutEntry(output, top.ceroxe.rt.renderer.api.BindingType.READ_WRITE_STORAGE_TEXTURE,
                        1, all, false),
                new BindingLayoutEntry(tlas, top.ceroxe.rt.renderer.api.BindingType.ACCELERATION_STRUCTURE,
                        1, all, false),
                new BindingLayoutEntry(transform, top.ceroxe.rt.renderer.api.BindingType.UNIFORM_BUFFER,
                        2, all, false)));
        RendererApiRtShaderProvider.ResolvedPipeline resolved =
                new RendererApiRtShaderProvider.ResolvedPipeline(pipeline(layout, 20L), layout, output, tlas,
                        new RayTracingGeometryMapper.PositionBinding(0, "Position", 0),
                        Map.of("Transform", transform), Map.of(), Set.of(transform));
        RendererApiResourceTable resources = new RendererApiResourceTable(4);
        SemanticResourceId first = new SemanticResourceId(101L);
        SemanticResourceId second = new SemanticResourceId(102L);
        resources.register(first, new SemanticResourceDescriptor.Buffer(256L, 64L));
        resources.register(second, new SemanticResourceDescriptor.Buffer(256L, 64L));
        SemanticWorldFrame.Draw firstDraw = draw(captured, first, 1);
        SemanticWorldFrame.Draw secondDraw = draw(captured, second, 0);
        RendererApiRtFrameAssembler.DrawInput firstInput = input(1);
        RendererApiRtFrameAssembler.DrawInput secondInput = input(0);
        Map<BindingKey, List<BindingSet.Value>> bindings = RendererApiRtBindingAssembler.assembleFrame(
                List.of(firstDraw, secondDraw), List.of(firstInput, secondInput), List.of(resolved, resolved),
                Map.of(), resources);
        List<BindingSet.Value> values = bindings.get(transform);
        require(values.size() == 2, "per-draw descriptor array size changed");
        require(((BindingSet.BufferValue)values.get(0)).buffer().id().equals(resources.buffer(second).id())
                        && ((BindingSet.BufferValue)values.get(1)).buffer().id().equals(resources.buffer(first).id()),
                "per-draw descriptor values were not placed by explicit RT customIndex");
        expectFailure(() -> new RendererApiRtShaderProvider.ResolvedPipeline(pipeline(layout, 40L), layout,
                output, tlas, new RayTracingGeometryMapper.PositionBinding(0, "Position", 0),
                Map.of("Transform", transform), Map.of()));
    }

    private static SemanticWorldFrame.Draw draw(PipelineState pipeline, SemanticResourceId transform,
            int arrayElement) {
        return new SemanticWorldFrame.Draw(pipeline, List.of(), null, null,
                List.of(new SemanticWorldFrame.UniformBinding("Transform", transform, 0L, 64L, false, arrayElement)), List.of(),
                false, 0, 0, 0, 0, 0, 0, 3, 1, 0, false);
    }

    private static RendererApiRtFrameAssembler.DrawInput input(int customIndex) {
        return new RendererApiRtFrameAssembler.DrawInput(new AffineTransform3x4(
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f), customIndex, 0xff, 2, false, false);
    }

    private static PipelineState capturedPipeline() {
        PipelineState.ShaderProgram shaders = new PipelineState.ShaderProgram(
                "captured-vertex", "captured-fragment", "main", "main", Optional.of("void main() {}"),
                Optional.of("void main() {}"), Map.of(), Set.of(), List.of(),
                Optional.of(new PipelineState.ShaderInterface(List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), Optional.empty())));
        return new PipelineState("captured", shaders,
                List.of(new PipelineState.VertexBinding(0, new VertexLayout(12, 0,
                        List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGB32_FLOAT))))),
                PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, false,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty());
    }

    private static float[] identity() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("descriptor array was accepted without an explicit per-draw ABI declaration");
    }
}
