package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import top.ceroxe.rt.renderer.api.BeginRenderPassCommand;
import top.ceroxe.rt.renderer.api.BindGraphicsPipelineCommand;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.DrawCommand;
import top.ceroxe.rt.renderer.api.GraphicsPipelineState;
import top.ceroxe.rt.renderer.api.RenderAttachment;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderPassDescriptor;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ScissorRectangle;
import top.ceroxe.rt.renderer.api.SetScissorCommand;
import top.ceroxe.rt.renderer.api.SetViewportCommand;
import top.ceroxe.rt.renderer.api.ShaderInterfaceVariable;
import top.ceroxe.rt.renderer.api.ShaderInterfaceType;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;
import top.ceroxe.rt.renderer.api.StoreOp;
import top.ceroxe.rt.renderer.api.TextureAspect;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.TextureSubresourceRange;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TextureViewDimension;
import top.ceroxe.rt.renderer.api.Viewport;

/** Native gate for the generic vertexless graphics lane used by procedural G2 draws. */
public final class G3ProceduralGraphicsApiNativeSelfTest {
    private G3ProceduralGraphicsApiNativeSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        TextureResource output = new TextureResource(new RenderResourceId(0x7700L), ResourceVersion.initial(),
                top.ceroxe.rt.renderer.api.TextureDimension.TEXTURE_2D, 64, 64, 1, 1, 1, 1,
                TextureFormat.RGBA8_UNORM, Set.of(TextureUsage.COLOR_ATTACHMENT, TextureUsage.COPY_SOURCE));
        TextureView view = new TextureView(output, TextureViewDimension.TEXTURE_2D,
                new TextureSubresourceRange(TextureAspect.COLOR, 0, 1, 0, 1));
        GraphicsPipelineState pipeline = pipeline();
        RenderPassDescriptor pass = RenderPassDescriptor.color(64, 64,
                List.of(RenderAttachment.cleared(view, StoreOp.STORE,
                        new top.ceroxe.rt.renderer.api.ClearValue.Color(0.0f, 0.0f, 0.0f, 1.0f))));
        List<RenderCommand> commands = List.of(new BeginRenderPassCommand(pass),
                new BindGraphicsPipelineCommand(pipeline),
                new SetViewportCommand(new Viewport(0.0f, 0.0f, 64.0f, 64.0f, 0.0f, 1.0f)),
                new SetScissorCommand(new ScissorRectangle(0, 0, 64, 64)),
                new DrawCommand(3, 1, 0, 0),
                new top.ceroxe.rt.renderer.api.EndRenderPassCommand());
        try (Renderer renderer = RendererBootstrap.open("vulkan-rt", RendererPreset.CPU_READBACK.configuration())) {
            if (renderer.status() != Renderer.Status.READY) {
                throw new IllegalStateException("RTAPI renderer is not ready: " + renderer.health());
            }
            var resources = renderer.submitResources(new RenderResourceTransaction(0L, List.of(), List.of(output), List.of()));
            if (resources.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
                throw new IllegalStateException("procedural output resource was rejected: " + resources);
            }
            CommandExecutionEvidence recorded = renderer.submitCommands(new RenderCommandTransaction(1L, commands));
            if (recorded.outcome() != CommandExecutionEvidence.Outcome.RECORDED) {
                throw new IllegalStateException("vertexless graphics command was rejected: " + recorded);
            }
            CommandExecutionEvidence completed = await(renderer, 1L);
            if (completed.outcome() != CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED
                    || completed.outputResource().isEmpty()
                    || !completed.outputResource().orElseThrow().equals(output.id())) {
                throw new IllegalStateException("vertexless graphics output evidence is incomplete: " + completed);
            }
            System.out.println("G3_PROCEDURAL_GRAPHICS_NATIVE_OK vertexLayout=EMPTY draw=gl_VertexIndex"
                    + " evidence=OUTPUT_PRODUCED cpuReadback=API_PENDING deviceLost=false");
        }
    }

    private static GraphicsPipelineState pipeline() {
        ShaderInterfaceType vec4 = new ShaderInterfaceType(
                ShaderInterfaceType.NumericType.FLOATING_POINT, 32, 4);
        ShaderModule vertex = module(0x7701L, ShaderStage.VERTEX,
                "#version 450\n"
                        + "void main(){ vec2 p[3]=vec2[](vec2(-0.8,-0.8),vec2(0.8,-0.8),vec2(0.0,0.8));"
                        + "gl_Position=vec4(p[gl_VertexIndex],0.0,1.0); }\n",
                List.of(), List.of(), Shaderc.shaderc_vertex_shader);
        ShaderModule fragment = module(0x7702L, ShaderStage.FRAGMENT,
                "#version 450\nlayout(location=0) out vec4 color;"
                        + "void main(){color=vec4(1.0,0.25,0.0,1.0);}\n",
                List.of(), List.of(new ShaderInterfaceVariable(0, vec4,
                        ShaderInterfaceVariable.Interpolation.SMOOTH)), Shaderc.shaderc_fragment_shader);
        ShaderProgram program = new ShaderProgram(new RenderResourceId(0x7703L), ResourceVersion.initial(),
                ShaderProgram.Kind.GRAPHICS, List.of(vertex, fragment), new BindingLayout(List.of()), 0);
        return GraphicsPipelineState.builder(program)
                .vertexLayout(top.ceroxe.rt.renderer.api.VertexLayout.empty())
                .primitiveAssembly(top.ceroxe.rt.renderer.api.PrimitiveTopology.TRIANGLE_LIST, false)
                .colorTargets(List.of(TextureFormat.RGBA8_UNORM),
                        top.ceroxe.rt.renderer.api.BlendState.replace(1))
                .build();
    }

    private static ShaderModule module(long id, ShaderStage stage, String source,
            List<ShaderInterfaceVariable> inputs, List<ShaderInterfaceVariable> outputs, int kind) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        if (compiler == 0L || options == 0L) throw new IllegalStateException("shaderc initialization failed");
        long result = 0L;
        ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false);
        ByteBuffer fileBytes = MemoryUtil.memUTF8("g3-procedural-graphics.glsl", true);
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
                    new ShaderReflection(List.of(), 0, inputs, outputs));
        } finally {
            if (result != 0L) Shaderc.shaderc_result_release(result);
            MemoryUtil.memFree(entryBytes);
            MemoryUtil.memFree(fileBytes);
            MemoryUtil.memFree(sourceBytes);
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static CommandExecutionEvidence await(Renderer renderer, long sequence) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        CommandExecutionEvidence evidence;
        do {
            evidence = renderer.commandExecutionEvidence(sequence).orElseThrow();
            if (evidence.outcome() == CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) return evidence;
            if (evidence.outcome() != CommandExecutionEvidence.Outcome.RECORDED) {
                throw new IllegalStateException("procedural graphics command failed: " + evidence);
            }
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("procedural graphics command timed out: " + evidence);
    }
}
