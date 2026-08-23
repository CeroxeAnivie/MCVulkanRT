package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;

/** Reverse construction check for the bundled RT shader ABI. */
public final class RendererApiBuiltinRuntimeProviderSelfTest {
    private RendererApiBuiltinRuntimeProviderSelfTest() {
    }

    public static void main(String[] args) {
        verifyCloudFaceRecordAbi();
        verifyGeneratedGeometryCopyContract();
        verifyStableGeneratedGeometryCache();
        RendererApiBuiltinRuntimeProvider provider = new RendererApiBuiltinRuntimeProvider();
        if (provider.create() == null) throw new AssertionError("built-in provider did not create a runtime plan");
        System.out.println("RendererApiBuiltinRuntimeProviderSelfTest passed");
    }

    /**
     * Verifies the consumer-facing contract, not merely provider construction: generated vertices
     * are uploaded into their ring and then copied byte-for-byte into the stable geometry arena.
     * Both transfer directions must therefore remain declared on the generated resource.
     */
    private static void verifyGeneratedGeometryCopyContract() {
        if (!RendererApiBuiltinGeneratedGeometry.GENERATED_VERTEX_USAGES.contains(BufferUsage.COPY_DESTINATION)) {
            throw new AssertionError("generated geometry ring cannot receive generated vertex bytes");
        }
        if (!RendererApiBuiltinGeneratedGeometry.GENERATED_VERTEX_USAGES.contains(BufferUsage.COPY_SOURCE)) {
            throw new AssertionError("generated geometry ring cannot feed the stable geometry arena");
        }
    }

    private static void verifyCloudFaceRecordAbi() {
        ByteBuffer bytes = ByteBuffer.wrap(new byte[] {(byte)-7, (byte)9, (byte)(5 | 16 | 64 | 128)});
        RendererApiBuiltinGeneratedGeometry.FaceRecord record =
                RendererApiBuiltinGeneratedGeometry.decodeFace(bytes);
        if (record.cellX() != -7 || record.cellZ() != 9 || record.flags() != 213 || bytes.remaining() != 0) {
            throw new AssertionError("CloudFaces three-byte R8 record was decoded incorrectly");
        }
    }

    private static void verifyStableGeneratedGeometryCache() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(8, 1 << 20);
        SemanticResourceId faces = new SemanticResourceId(700L);
        SemanticResourceId info = new SemanticResourceId(701L);
        SemanticResourceId indices = new SemanticResourceId(702L);
        assets.register(faces, new SemanticResourceDescriptor.Buffer(0L, 3L));
        assets.register(info, new SemanticResourceDescriptor.Buffer(0L, 44L));
        assets.register(indices, new SemanticResourceDescriptor.Buffer(0L, 12L));
        promote(assets, faces, ByteBuffer.wrap(new byte[] {0, 0, 0}));
        ByteBuffer infoBytes = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        infoBytes.putFloat(16, 0.0f).putFloat(20, 0.0f).putFloat(24, 0.0f)
                .putFloat(32, 1.0f).putFloat(36, 1.0f).putFloat(40, 1.0f);
        promote(assets, info, infoBytes);
        promote(assets, indices, ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN));

        RendererApiResourceTable resources = new RendererApiResourceTable(16);
        resources.register(faces, new SemanticResourceDescriptor.Buffer(0L, 3L));
        resources.register(info, new SemanticResourceDescriptor.Buffer(0L, 44L));
        resources.register(indices, new SemanticResourceDescriptor.Buffer(64L, 12L));
        resources.observeContentVersion(faces, assets.contentVersion(faces));
        resources.observeContentVersion(info, assets.contentVersion(info));
        resources.observeContentVersion(indices, assets.contentVersion(indices));

        SemanticWorldFrame.Draw draw = new SemanticWorldFrame.Draw(
                capturedCloudPipeline(), List.of(), indices, SemanticDrawState.IndexEncoding.UINT16,
                List.of(new SemanticWorldFrame.UniformBinding("CloudFaces", faces, 0L, 3L, false, -1),
                        new SemanticWorldFrame.UniformBinding("CloudInfo", info, 0L, 44L, false, -1)), List.of(),
                false, 0, 0, 0, 0, 0, 0, 6, 1, 0, true);
        RendererApiRtShaderProvider.ResolvedPipeline pipeline = resolvedPipeline();
        RendererApiBuiltinGeneratedGeometry geometry = new RendererApiBuiltinGeneratedGeometry(ignored -> true);
        geometry.beginFrame(0L);
        RayTracingGeometryMapper.MappedGeometry first = geometry.resolve(draw, pipeline, resources, assets, 0)
                .orElseThrow();
        require(first.generatedResources().getFirst().updateEveryFrame(),
                "first generated geometry frame did not request its initial upload");
        geometry.onFrameAccepted(0L);
        geometry.beginFrame(3L);
        RayTracingGeometryMapper.MappedGeometry stable = geometry.resolve(draw, pipeline, resources, assets, 0)
                .orElseThrow();
        require(!stable.generatedResources().getFirst().updateEveryFrame(),
                "stable generated geometry was uploaded again despite unchanged source versions");
        require(first.key().equals(stable.key()), "stable generated geometry changed its exact identity");
        geometry.onFrameRejected(3L);
    }

    private static void promote(OwnedSemanticAssets assets, SemanticResourceId id, ByteBuffer bytes) {
        bytes.rewind();
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(bytes)) {
            assets.promote(new SemanticContentSlice(id, 0, 0L, bytes.remaining()), borrowed);
        }
    }

    private static PipelineState capturedCloudPipeline() {
        PipelineState.ShaderProgram shaders = new PipelineState.ShaderProgram(
                "cloud-vertex", "cloud-fragment", "main", "main",
                Optional.of("CloudFaces CloudInfo gl_VertexID"), Optional.of("void main() {}"),
                Map.of(), Set.of(), List.of(), Optional.empty());
        return new PipelineState("cloud", shaders, List.of(), PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, false,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty());
    }

    private static RendererApiRtShaderProvider.ResolvedPipeline resolvedPipeline() {
        BindingKey output = new BindingKey(0, 0);
        BindingKey tlas = new BindingKey(0, 1);
        Set<ShaderStage> stages = Set.of(ShaderStage.RAY_GENERATION, ShaderStage.RAY_MISS,
                ShaderStage.RAY_CLOSEST_HIT);
        BindingLayout layout = new BindingLayout(List.of(
                new BindingLayoutEntry(output, BindingType.READ_WRITE_STORAGE_TEXTURE, 1, stages, false),
                new BindingLayoutEntry(tlas, BindingType.ACCELERATION_STRUCTURE, 1, stages, false)));
        ShaderModule raygen = module(710L, ShaderStage.RAY_GENERATION, layout);
        ShaderModule miss = module(711L, ShaderStage.RAY_MISS, layout);
        ShaderModule hit = module(712L, ShaderStage.RAY_CLOSEST_HIT, layout);
        ShaderProgram program = new ShaderProgram(new RenderResourceId(713L), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(raygen, miss, hit), layout, 0);
        RayTracingPipelineState rt = new RayTracingPipelineState(program,
                List.of(RayTracingShaderGroup.general(raygen), RayTracingShaderGroup.general(miss),
                        RayTracingShaderGroup.triangles(hit, null)), 1);
        return new RendererApiRtShaderProvider.ResolvedPipeline(rt, layout, output, tlas,
                new RayTracingGeometryMapper.PositionBinding(0, "Position", 0), Map.of(), Map.of());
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

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
