package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureKind;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.BindBindingSetCommand;
import top.ceroxe.rt.renderer.api.BindRayTracingPipelineCommand;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.ClearColorCommand;
import top.ceroxe.rt.renderer.api.ClearColorValue;
import top.ceroxe.rt.renderer.api.DestroyAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;
import top.ceroxe.rt.renderer.api.TextureAspect;
import top.ceroxe.rt.renderer.api.TextureDimension;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.TextureSubresourceRange;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TextureViewDimension;
import top.ceroxe.rt.renderer.api.TraceRaysCommand;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/**
 * Optional hardware gate for stage 4. It submits the exact multi-geometry BLAS/TLAS command
 * through the public 3.1.13 Renderer API; it is intentionally separate from the default checks.
 */
public final class G3MultiGeometryApiNativeSelfTest {
    private static final long SEQUENCE = 0L;
    private static final int MAX_WAIT_MILLIS = 10_000;

    private G3MultiGeometryApiNativeSelfTest() {}

    public static void main(String[] args) throws Exception {
        try (Renderer renderer = RendererBootstrap.open("vulkan-rt", RendererPreset.CPU_READBACK.configuration())) {
            if (renderer.status() != Renderer.Status.READY) {
                throw new IllegalStateException("RTAPI renderer is not ready: " + renderer.health());
            }
            BufferResource vertices = new BufferResource(new RenderResourceId(0x7400L), ResourceVersion.initial(), 512L,
                    EnumSet.of(BufferUsage.COPY_DESTINATION, BufferUsage.VERTEX,
                            BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
            BufferResource indices = new BufferResource(new RenderResourceId(0x7401L), ResourceVersion.initial(), 128L,
                    EnumSet.of(BufferUsage.COPY_DESTINATION, BufferUsage.INDEX,
                            BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
            TextureResource output = new TextureResource(new RenderResourceId(0x7404L), ResourceVersion.initial(),
                    TextureDimension.TEXTURE_2D, 16, 16, 1, 1, 1, 1, TextureFormat.RGBA8_UNORM,
                    EnumSet.of(TextureUsage.COPY_DESTINATION, TextureUsage.STORAGE_READ_WRITE, TextureUsage.COPY_SOURCE));
            TextureView outputView = new TextureView(output, TextureViewDimension.TEXTURE_2D,
                    new TextureSubresourceRange(TextureAspect.COLOR, 0, 1, 0, 1));
            requireAccepted(renderer.submitResources(new RenderResourceTransaction(0L,
                    List.of(vertices, indices), List.of(output), List.of())));

            ResourceSlice.BufferSlice vertexA = new ResourceSlice.BufferSlice(vertices, new ByteRange(0L, 36L));
            ResourceSlice.BufferSlice vertexB = new ResourceSlice.BufferSlice(vertices, new ByteRange(256L, 72L));
            ResourceSlice.BufferSlice indexA = new ResourceSlice.BufferSlice(indices, new ByteRange(0L, 12L));
            ResourceSlice.BufferSlice indexB = new ResourceSlice.BufferSlice(indices, new ByteRange(32L, 24L));
            AccelerationStructureTriangleGeometry geometryA = new AccelerationStructureTriangleGeometry(vertexA, 12, 3,
                    indexA, top.ceroxe.rt.renderer.api.AccelerationStructureIndexFormat.UINT32, 3);
            AccelerationStructureTriangleGeometry geometryB = new AccelerationStructureTriangleGeometry(vertexB, 12, 6,
                    indexB, top.ceroxe.rt.renderer.api.AccelerationStructureIndexFormat.UINT32, 6);
            List<G3MultiGeometryAbi.Segment> segments = List.of(
                    new G3MultiGeometryAbi.Segment(0L, 36L, 0L, 12L, 0, 0),
                    new G3MultiGeometryAbi.Segment(256L, 72L, 32L, 24L, 1, 1));
            AccelerationStructureResource blas = new AccelerationStructureResource(new RenderResourceId(0x7402L),
                    ResourceVersion.initial(), AccelerationStructureKind.BOTTOM_LEVEL, false);
            BuildBottomLevelAccelerationStructureCommand build = new BuildBottomLevelAccelerationStructureCommand(
                    blas, AccelerationStructureBuildMode.BUILD, List.of(geometryA, geometryB));
            G3MultiGeometryAbi.validate(build, segments);
            AccelerationStructureResource tlas = new AccelerationStructureResource(new RenderResourceId(0x7403L),
                    ResourceVersion.initial(), AccelerationStructureKind.TOP_LEVEL, false);
            BuildTopLevelAccelerationStructureCommand top = new BuildTopLevelAccelerationStructureCommand(tlas,
                    AccelerationStructureBuildMode.BUILD,
                    List.of(new AccelerationStructureInstance(blas, AffineTransform3x4.identity(), 0, 0xff, 0, true, false)));
            CommandExecutionEvidence recorded = renderer.submitCommands(new RenderCommandTransaction(SEQUENCE,
                    List.of(new ClearColorCommand(new ResourceSlice.TextureSlice(output,
                            new TextureSubresourceRange(TextureAspect.COLOR, 0, 1, 0, 1)),
                            new ClearColorValue(0.0f, 0.0f, 0.0f, 1.0f)),
                            writeVertices(vertexA), writeVertices(vertexB), writeIndices(indexA, 3),
                            writeIndices(indexB, 6), build)));
            if (recorded.outcome() != CommandExecutionEvidence.Outcome.RECORDED
                    && recorded.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED) {
                throw new IllegalStateException("multi-geometry BLAS command was rejected: " + recorded);
            }
            CommandExecutionEvidence blasCompleted = await(renderer, SEQUENCE);
            if (blasCompleted.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED
                    && blasCompleted.outcome() != CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) {
                throw new IllegalStateException("multi-geometry BLAS did not complete: " + blasCompleted);
            }
            CommandExecutionEvidence tlasRecorded = renderer.submitCommands(new RenderCommandTransaction(SEQUENCE + 1L,
                    List.of(top)));
            if (tlasRecorded.outcome() != CommandExecutionEvidence.Outcome.RECORDED
                    && tlasRecorded.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED) {
                throw new IllegalStateException("multi-geometry TLAS command was rejected: " + tlasRecorded);
            }
            CommandExecutionEvidence completed = await(renderer, SEQUENCE + 1L);
            RayTracingPipelineState pipeline = pipeline();
            BindingSet bindings = new BindingSet(pipeline.program().bindingLayout(), Map.of(
                    new BindingKey(0, 0), List.of(new BindingSet.TextureValue(outputView,
                            BindingType.READ_WRITE_STORAGE_TEXTURE)),
                    new BindingKey(0, 1), List.of(new BindingSet.AccelerationStructureValue(tlas))));
            CommandExecutionEvidence traceRecorded = renderer.submitCommands(new RenderCommandTransaction(SEQUENCE + 2L,
                    List.of(new BindRayTracingPipelineCommand(pipeline), BindBindingSetCommand.fixed(bindings),
                            new TraceRaysCommand(outputView, 16, 16, 1))));
            if (traceRecorded.outcome() != CommandExecutionEvidence.Outcome.RECORDED
                    && traceRecorded.outcome() != CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) {
                throw new IllegalStateException("multi-geometry trace was rejected: outcome=" + traceRecorded.outcome()
                        + " reason=" + traceRecorded.reason() + " detail=" + traceRecorded.detail());
            }
            CommandExecutionEvidence outputEvidence = await(renderer, SEQUENCE + 2L);
            if (outputEvidence.outcome() != CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED
                    || outputEvidence.outputResource().isEmpty()
                    || !outputEvidence.outputResource().orElseThrow().equals(output.id())) {
                throw new IllegalStateException("multi-geometry trace did not produce the exact output texture: outcome="
                        + outputEvidence.outcome() + " reason=" + outputEvidence.reason()
                        + " detail=" + outputEvidence.detail());
            }
            if (Boolean.getBoolean("mcvulkanrt.g3.stage5.native")) {
                verifyGenerationRetirementOrdering(renderer, blas, tlas, SEQUENCE + 3L);
            }
            System.out.println("G3_MULTI_GEOMETRY_API_NATIVE_OK geometries=2 abi=ranges-order-index-validated evidence="
                    + completed.outcome() + " output=" + outputEvidence.outcome());
        }
    }

    private static WriteBufferCommand writeVertices(ResourceSlice.BufferSlice destination) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(Math.toIntExact(destination.range().lengthBytes()))
                .order(ByteOrder.nativeOrder());
        int vertices = bytes.capacity() / 12;
        for (int index = 0; index < vertices; index++) {
            float x = index % 3 == 0 ? -0.75f : index % 3 == 1 ? 0.75f : 0.0f;
            float y = index % 3 == 2 ? 0.75f : -0.75f;
            bytes.putFloat(x).putFloat(y).putFloat(0.0f);
        }
        bytes.flip();
        return new WriteBufferCommand(destination, new ResourceData(bytes));
    }

    private static WriteBufferCommand writeIndices(ResourceSlice.BufferSlice destination, int vertexCount) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(Math.toIntExact(destination.range().lengthBytes()))
                .order(ByteOrder.nativeOrder());
        int count = bytes.capacity() / Integer.BYTES;
        for (int index = 0; index < count; index++) bytes.putInt(index % vertexCount);
        bytes.flip();
        return new WriteBufferCommand(destination, new ResourceData(bytes));
    }

    private static CommandExecutionEvidence await(Renderer renderer, long sequence) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMillis(MAX_WAIT_MILLIS).toNanos();
        CommandExecutionEvidence latest;
        do {
            latest = renderer.commandExecutionEvidence(sequence).orElseThrow();
            if (latest.outcome() == CommandExecutionEvidence.Outcome.GPU_COMPLETED
                    || latest.outcome() == CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) return latest;
            if (latest.outcome() != CommandExecutionEvidence.Outcome.RECORDED) {
                throw new IllegalStateException("multi-geometry command failed: " + latest);
            }
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("multi-geometry command timed out: outcome=" + latest.outcome()
                + " reason=" + latest.reason() + " detail=" + latest.detail());
    }

    /**
     * Stage 5 native gate: a BLAS named by a resident TLAS must not be destroyed until the TLAS
     * is retired. This catches an API registry that only checks same-transaction use and forgets
     * the persistent TLAS-to-BLAS dependency.
     */
    private static void verifyGenerationRetirementOrdering(Renderer renderer,
            AccelerationStructureResource blas, AccelerationStructureResource tlas, long sequence) throws Exception {
        CommandExecutionEvidence earlyBlasDestroy = renderer.submitCommands(new RenderCommandTransaction(sequence,
                List.of(new DestroyAccelerationStructureCommand(blas))));
        if (earlyBlasDestroy.outcome() != CommandExecutionEvidence.Outcome.REJECTED) {
            throw new IllegalStateException("API accepted BLAS destruction while resident TLAS still referenced it: "
                    + "outcome=" + earlyBlasDestroy.outcome() + " reason=" + earlyBlasDestroy.reason()
                    + " detail=" + earlyBlasDestroy.detail());
        }
        CommandExecutionEvidence tlasDestroy = renderer.submitCommands(new RenderCommandTransaction(sequence + 1L,
                List.of(new DestroyAccelerationStructureCommand(tlas))));
        if (tlasDestroy.outcome() != CommandExecutionEvidence.Outcome.RECORDED
                && tlasDestroy.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED) {
            throw new IllegalStateException("completed TLAS could not be retired: " + tlasDestroy);
        }
        await(renderer, sequence + 1L);
        CommandExecutionEvidence blasDestroy = renderer.submitCommands(new RenderCommandTransaction(sequence + 2L,
                List.of(new DestroyAccelerationStructureCommand(blas))));
        if (blasDestroy.outcome() != CommandExecutionEvidence.Outcome.RECORDED
                && blasDestroy.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED) {
            throw new IllegalStateException("BLAS was not reusable after TLAS retirement: " + blasDestroy);
        }
        await(renderer, sequence + 2L);
        System.out.println("G3_GENERATION_API_NATIVE_OK activeTlasDependency=true earlyBlasDestroyRejected=true"
                + " tlasRetired=true blasRetired=true");
    }

    static RayTracingPipelineState pipeline() {
        BindingLayoutEntry output = new BindingLayoutEntry(new BindingKey(0, 0),
                BindingType.READ_WRITE_STORAGE_TEXTURE, 1, java.util.Set.of(ShaderStage.RAY_GENERATION), false);
        BindingLayoutEntry scene = new BindingLayoutEntry(new BindingKey(0, 1),
                BindingType.ACCELERATION_STRUCTURE, 1, java.util.Set.of(ShaderStage.RAY_GENERATION), false);
        ShaderModule raygen = module(0x7410L, ShaderStage.RAY_GENERATION, Shaderc.shaderc_raygen_shader,
                "#version 460\n#extension GL_EXT_ray_tracing : require\n"
                        + "layout(set=0,binding=0,rgba8) uniform image2D outputImage;\n"
                        + "layout(set=0,binding=1) uniform accelerationStructureEXT scene;\n"
                        + "layout(location=0) rayPayloadEXT vec3 payload;\n"
                        + "void main(){ vec2 uv=(vec2(gl_LaunchIDEXT.xy)+vec2(0.5))/vec2(gl_LaunchSizeEXT.xy);\n"
                        + "vec3 d=normalize(vec3(uv*2.0-1.0,-1.0)); payload=vec3(0.0);\n"
                        + "traceRayEXT(scene,gl_RayFlagsOpaqueEXT,0xff,0,0,0,vec3(0.0),0.001,d,100.0,0);\n"
                        + "imageStore(outputImage,ivec2(gl_LaunchIDEXT.xy),vec4(payload,1.0)); }\n",
                List.of(output, scene));
        ShaderModule miss = module(0x7411L, ShaderStage.RAY_MISS, Shaderc.shaderc_miss_shader,
                "#version 460\n#extension GL_EXT_ray_tracing : require\n"
                        + "layout(location=0) rayPayloadInEXT vec3 payload; void main(){ payload=vec3(0.0,0.0,1.0); }\n",
                List.of());
        ShaderModule hit = module(0x7412L, ShaderStage.RAY_CLOSEST_HIT, Shaderc.shaderc_closesthit_shader,
                "#version 460\n#extension GL_EXT_ray_tracing : require\n"
                        + "layout(location=0) rayPayloadInEXT vec3 payload; hitAttributeEXT vec2 a;\n"
                        + "void main(){ payload=vec3(1.0,0.0,0.0); }\n", List.of());
        ShaderProgram program = new ShaderProgram(new RenderResourceId(0x7413L), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(raygen, miss, hit), new BindingLayout(List.of(output, scene)), 0);
        return new RayTracingPipelineState(program, List.of(RayTracingShaderGroup.general(raygen),
                RayTracingShaderGroup.general(miss), RayTracingShaderGroup.triangles(hit, null)), 1);
    }

    private static ShaderModule module(long id, ShaderStage stage, int kind, String source,
            List<BindingLayoutEntry> bindings) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        if (compiler == 0L || options == 0L) throw new IllegalStateException("shaderc initialization failed");
        long result = 0L;
        ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false);
        ByteBuffer fileBytes = MemoryUtil.memUTF8("g3-multi-geometry.glsl", true);
        ByteBuffer entryBytes = MemoryUtil.memUTF8("main", true);
        try {
            Shaderc.shaderc_compile_options_set_source_language(options, Shaderc.shaderc_source_language_glsl);
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan,
                    Shaderc.shaderc_env_version_vulkan_1_2);
            result = Shaderc.shaderc_compile_into_spv(compiler, sourceBytes, kind, fileBytes, entryBytes, options);
            if (result == 0L || Shaderc.shaderc_result_get_compilation_status(result)
                    != Shaderc.shaderc_compilation_status_success) {
                throw new IllegalStateException("shaderc compilation failed: "
                        + (result == 0L ? "null" : Shaderc.shaderc_result_get_error_message(result)));
            }
            ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result, Shaderc.shaderc_result_get_length(result))
                    .duplicate().order(ByteOrder.nativeOrder());
            return new ShaderModule(new RenderResourceId(id), ResourceVersion.initial(), stage, "main", spirv,
                    new ShaderReflection(bindings, 0));
        } finally {
            if (result != 0L) Shaderc.shaderc_result_release(result);
            MemoryUtil.memFree(entryBytes);
            MemoryUtil.memFree(fileBytes);
            MemoryUtil.memFree(sourceBytes);
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static void requireAccepted(top.ceroxe.rt.renderer.api.ResourceTransactionEvidence evidence) {
        if (evidence.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
            throw new IllegalStateException("resource transaction was rejected: " + evidence);
        }
    }
}
