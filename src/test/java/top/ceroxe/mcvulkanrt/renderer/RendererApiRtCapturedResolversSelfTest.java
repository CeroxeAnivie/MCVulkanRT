package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;

/** Verifies transform extraction is explicit, exact, and fail-closed for unknown bytes. */
public final class RendererApiRtCapturedResolversSelfTest {
    private RendererApiRtCapturedResolversSelfTest() {
    }

    public static void main(String[] args) {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 256);
        SemanticResourceId uniformId = new SemanticResourceId(7L);
        assets.register(uniformId, new SemanticResourceDescriptor.Buffer(0L, 64L));
        ByteBuffer matrix = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        float[] values = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 0, 0, 0, 1};
        for (float value : values) matrix.putFloat(value);
        matrix.flip();
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(matrix)) {
            assets.promote(new SemanticContentSlice(uniformId, 0, 0, 64), borrowed);
        }
        SemanticWorldFrame.Draw draw = draw(uniformId);
        var resolver = RendererApiRtCapturedResolvers.drawInputs(new RendererApiRtCapturedResolvers.TransformSpec(
                "Transform", 0L, RendererApiRtCapturedResolvers.MatrixEncoding.ROW_MAJOR_4X4,
                RendererApiRtCapturedResolvers.ByteOrderMode.LITTLE_ENDIAN, 0xff, 2, false, false));
        var input = resolver.resolve(draw, resolvedPipeline(4), null, assets, 3).orElseThrow();
        AffineTransform3x4 transform = input.transform();
        require(transform.m00() == 1.0f && transform.m03() == 4.0f
                        && transform.m20() == 9.0f && transform.m23() == 12.0f,
                "row-major transform was not decoded exactly");
        require(input.shaderBindingTableRecordOffset() == 6,
                "pack hit-group offset was not added to the configured SBT base");
        OwnedSemanticAssets unknown = new OwnedSemanticAssets(4, 256);
        unknown.register(uniformId, new SemanticResourceDescriptor.Buffer(0L, 64L));
        expectFailureContaining(() -> resolver.resolve(draw, resolvedPipeline(4), null, unknown, 0),
                "matrix bytes are not owned");
        expectFailure(() -> new RendererApiRtCapturedResolvers.TransformSpec(
                "Transform", 0L, RendererApiRtCapturedResolvers.MatrixEncoding.ROW_MAJOR_4X4,
                RendererApiRtCapturedResolvers.ByteOrderMode.LITTLE_ENDIAN, 0x100, 0, false, false));
        new RendererApiRtCapturedResolvers.FrameSpec(900L, 3, FrameOutputFormat.SDR_RGBA8, Map.of(), () -> true);
        float[] viewMatrix = identity();
        viewMatrix[0] = 2.0f;
        viewMatrix[5] = 3.0f;
        viewMatrix[10] = 4.0f;
        SemanticEnvironmentState environment = new SemanticEnvironmentState("WATER", 0.1f, 0.2f, 0.3f, 0.4f,
                1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f);
        SemanticViewState view = new SemanticViewState(1.0, 2.0, 3.0, 4.0f, 5.0f, 70.0f, 1024.0f,
                "AIR", false, viewMatrix, SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identity(), identity(), identity(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                environment);
        ByteBuffer framePayload = RendererApiRtFramePayloads.cameraStateV3(view);
        require(framePayload.remaining() == RendererApiRtFramePayloads.CAMERA_STATE_V3_BYTES,
                "frame payload size is not stable");
        require(framePayload.order() == ByteOrder.LITTLE_ENDIAN && framePayload.getFloat(40) == 2.0f
                        && framePayload.getFloat(60) == 3.0f && framePayload.getFloat(80) == 4.0f,
                "complete view matrix was not encoded at the canonical payload offset");
        require(framePayload.getInt(296) == SemanticViewState.MatrixLayout.COLUMN_MAJOR.ordinal(),
                "matrix layout was not encoded");
        int fogTypeLengthOffset = 384;
        require(framePayload.getInt(fogTypeLengthOffset) == "WATER".getBytes(StandardCharsets.UTF_8).length,
                "fog type length was not encoded");
        int fogValuesOffset = fogTypeLengthOffset + 4 + "WATER".getBytes(StandardCharsets.UTF_8).length;
        require(framePayload.getFloat(fogValuesOffset) == 0.1f
                        && framePayload.getFloat(fogValuesOffset + 16) == 1.0f
                        && framePayload.getFloat(fogValuesOffset + 20) == 2.0f
                        && framePayload.getFloat(fogValuesOffset + 28) == 4.0f
                        && framePayload.getFloat(fogValuesOffset + 32) == 5.0f
                        && framePayload.getFloat(fogValuesOffset + 36) == 6.0f,
                "fog/environment facts were not encoded in the frame payload");
        var metadataGeneration = ResourceGenerationKey.of(
                RendererApiRtFrameDataResource.create(0x7ffe_0000L, ResourceVersion.initial(), 64).buffer());
        var replacementGeneration = ResourceGenerationKey.of(
                RendererApiRtFrameDataResource.create(0x7ffe_0000L, new ResourceVersion(1L), 128).buffer());
        require(!metadataGeneration.equals(replacementGeneration),
                "metadata replacement reused the retired resource generation");
        var arenaGeneration = ResourceGenerationKey.of(
                RendererApiRtGeometryArena.createBuffer(0x7ffb_0000L, ResourceVersion.initial(), 64));
        var arenaReplacement = ResourceGenerationKey.of(
                RendererApiRtGeometryArena.createBuffer(0x7ffb_0000L, new ResourceVersion(1L), 128));
        require(!arenaGeneration.equals(arenaReplacement),
                "geometry arena replacement reused the retired resource generation");
        System.out.println("RENDERER_API_RT_CAPTURED_RESOLVERS_OK");
    }

    private static SemanticWorldFrame.Draw draw(SemanticResourceId uniformId) {
        return new SemanticWorldFrame.Draw(capturedPipeline(), List.of(), null, null,
                List.of(new SemanticWorldFrame.UniformBinding("Transform", uniformId, 0L, 64L, false, -1)), List.of(),
                false, 0, 0, 0, 0, 0, 0, 3, 1, 0, false);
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

    private static RendererApiRtShaderProvider.ResolvedPipeline resolvedPipeline(int hitGroupOffset) {
        BindingKey output = new BindingKey(0, 0);
        BindingKey tlas = new BindingKey(0, 1);
        Set<ShaderStage> stages = Set.of(ShaderStage.RAY_GENERATION, ShaderStage.RAY_MISS,
                ShaderStage.RAY_CLOSEST_HIT);
        BindingLayout layout = new BindingLayout(List.of(
                new BindingLayoutEntry(output, BindingType.READ_WRITE_STORAGE_TEXTURE, 1, stages, false),
                new BindingLayoutEntry(tlas, BindingType.ACCELERATION_STRUCTURE, 1, stages, false)));
        ShaderModule raygen = module(101L, ShaderStage.RAY_GENERATION, layout);
        ShaderModule miss = module(102L, ShaderStage.RAY_MISS, layout);
        ShaderModule hit = module(103L, ShaderStage.RAY_CLOSEST_HIT, layout);
        ShaderProgram program = new ShaderProgram(new RenderResourceId(104L), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(raygen, miss, hit), layout, 0);
        RayTracingPipelineState pipeline = new RayTracingPipelineState(program,
                List.of(RayTracingShaderGroup.general(raygen), RayTracingShaderGroup.general(miss),
                        RayTracingShaderGroup.triangles(hit, null)), 1);
        return new RendererApiRtShaderProvider.ResolvedPipeline(pipeline, layout, output, tlas,
                new RayTracingGeometryMapper.PositionBinding(0, "Position", 0), Map.of(), Map.of(), Set.of(),
                Optional.empty(), hitGroupOffset);
    }

    private static ShaderModule module(long id, ShaderStage stage, BindingLayout layout) {
        ByteBuffer spirv = ByteBuffer.allocate(20).order(ByteOrder.nativeOrder());
        spirv.putInt(RendererApiSpirvModuleLoader.SPIRV_MAGIC).putInt(0).putInt(0).putInt(0).putInt(0).flip();
        List<BindingLayoutEntry> visible = layout.entries().stream()
                .filter(entry -> entry.visibleStages().contains(stage))
                .map(entry -> new BindingLayoutEntry(entry.key(), entry.type(), entry.arrayCount(), Set.of(stage),
                        entry.dynamicOffset())).toList();
        return new ShaderModule(new RenderResourceId(id), ResourceVersion.initial(), stage, "main", spirv,
                new ShaderReflection(visible, 0));
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("invalid resolver specification was accepted");
    }

    private static void expectFailureContaining(Runnable action, String expectedDetail) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage() != null && expected.getMessage().contains(expectedDetail),
                    "resolver failure omitted its bounded root-cause detail: " + expected.getMessage());
            return;
        }
        throw new AssertionError("unknown transform bytes were accepted");
    }

    private static float[] identity() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
