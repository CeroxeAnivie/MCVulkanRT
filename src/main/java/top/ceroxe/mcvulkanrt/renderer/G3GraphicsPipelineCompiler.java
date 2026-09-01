package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.BlendState;
import top.ceroxe.rt.renderer.api.ColorTargetBlendState;
import top.ceroxe.rt.renderer.api.ColorWriteMask;
import top.ceroxe.rt.renderer.api.CompareOperation;
import top.ceroxe.rt.renderer.api.DepthStencilState;
import top.ceroxe.rt.renderer.api.GraphicsPipelineState;
import top.ceroxe.rt.renderer.api.MultisampleState;
import top.ceroxe.rt.renderer.api.PrimitiveTopology;
import top.ceroxe.rt.renderer.api.RasterState;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderInterfaceType;
import top.ceroxe.rt.renderer.api.ShaderInterfaceVariable;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.VertexAttribute;
import top.ceroxe.rt.renderer.api.VertexBufferLayout;
import top.ceroxe.rt.renderer.api.VertexFormat;
import top.ceroxe.rt.renderer.api.VertexLayout;

/** Strict G2-facts to RTAPI graphics-pipeline adapter. */
final class G3GraphicsPipelineCompiler {
    private G3GraphicsPipelineCompiler() { }

    static GraphicsPipelineState compile(PipelineState source) {
        if (source == null || !source.shaders().executable()) {
            throw new IllegalArgumentException("G2 graphics pipeline has no executable shader ABI");
        }
        PipelineState.ShaderInterface contract = source.shaders().interfaceContract().orElseThrow();
        G3GraphicsShaderTranslator.Translation translated = G3GraphicsShaderTranslator.translate(
                source.shaders(), contract);
        BindingLayout layout = bindingLayout(contract);
        ShaderModule vertex = module(source.label(), ShaderStage.VERTEX, Shaderc.shaderc_vertex_shader,
                translated.vertexSource(), reflection(contract.vertexInputs(), contract.vertexOutputs(), contract, ShaderStage.VERTEX, layout));
        ShaderModule fragment = module(source.label(), ShaderStage.FRAGMENT, Shaderc.shaderc_fragment_shader,
                translated.fragmentSource(), reflection(contract.fragmentInputs(), contract.fragmentOutputs(), contract, ShaderStage.FRAGMENT, layout));
        ShaderProgram program = new ShaderProgram(id(source.label(), 0), ResourceVersion.initial(),
                ShaderProgram.Kind.GRAPHICS, List.of(vertex, fragment), layout, 0);
        GraphicsPipelineState.Builder builder = GraphicsPipelineState.builder(program)
                .vertexLayout(vertexLayout(source))
                .primitiveAssembly(topology(source.topology()), false)
                .rasterState(raster(source.raster()))
                .multisampleState(multisample(source.raster().multisample()));
        List<TextureFormat> colors = new ArrayList<>();
        List<ColorTargetBlendState> blends = new ArrayList<>();
        for (PipelineState.ColorTarget target : source.colorTargets()) {
            SemanticFormat format = target.format().orElseThrow(() ->
                    new IllegalArgumentException("unused color target is not representable in a graphics pass"));
            colors.add(textureFormat(format));
            blends.add(blend(target));
        }
        builder.colorTargets(colors, new BlendState(blends, null, 0.0, 0.0, 0.0, 0.0));
        source.depthState().ifPresent(depth -> builder.depthStencil(TextureFormat.D32_FLOAT,
                new DepthStencilState(true, depth.writeEnabled(), compare(depth.comparison()), false,
                        0.0, 1.0, false, top.ceroxe.rt.renderer.api.StencilFaceState.keep(),
                        top.ceroxe.rt.renderer.api.StencilFaceState.keep())));
        return builder.build();
    }

    private static BindingLayout bindingLayout(PipelineState.ShaderInterface contract) {
        List<BindingLayoutEntry> entries = new ArrayList<>();
        int binding = 0;
        for (PipelineState.InterfaceBinding value : contract.bindings()) {
            BindingType type = switch (value.kind()) {
                case UNIFORM_BUFFER -> BindingType.UNIFORM_BUFFER;
                case SAMPLER -> BindingType.COMBINED_IMAGE_SAMPLER;
                case TEXEL_BUFFER -> throw new IllegalArgumentException("texel-buffer graphics ABI is unsupported");
            };
            Set<ShaderStage> stages = EnumSet.noneOf(ShaderStage.class);
            if (value.stages().contains("VERTEX")) stages.add(ShaderStage.VERTEX);
            if (value.stages().contains("FRAGMENT")) stages.add(ShaderStage.FRAGMENT);
            if (stages.isEmpty()) throw new IllegalArgumentException("graphics binding has no stage visibility");
            entries.add(new BindingLayoutEntry(new BindingKey(0, binding++), type, value.arrayElements(), stages,
                    value.dynamic()));
        }
        return new BindingLayout(entries);
    }

    private static ShaderReflection reflection(List<PipelineState.StageVariable> inputs,
            List<PipelineState.StageVariable> outputs, PipelineState.ShaderInterface contract,
            ShaderStage stage, BindingLayout layout) {
        List<ShaderInterfaceVariable> in = variables(inputs);
        List<ShaderInterfaceVariable> out = variables(outputs);
        return new ShaderReflection(layout.entries(), 0, in, out);
    }

    private static List<ShaderInterfaceVariable> variables(List<PipelineState.StageVariable> values) {
        List<ShaderInterfaceVariable> result = new ArrayList<>();
        for (PipelineState.StageVariable value : values) {
            if (value.location() < 0 || value.name().startsWith("gl_")) continue;
            result.add(new ShaderInterfaceVariable(value.location(), interfaceType(value.format()),
                    interpolation(value.interpolation())));
        }
        return result;
    }

    private static ShaderInterfaceType interfaceType(SemanticFormat format) {
        ShaderInterfaceType.NumericType numeric = switch (format.encoding()) {
            case FLOAT, UNORM, SNORM -> ShaderInterfaceType.NumericType.FLOATING_POINT;
            case UINT, PACKED -> ShaderInterfaceType.NumericType.UNSIGNED_INTEGER;
            case SINT -> ShaderInterfaceType.NumericType.SIGNED_INTEGER;
        };
        if (format.encoding() == SemanticFormat.ComponentEncoding.PACKED) {
            throw new IllegalArgumentException("packed shader interface format is not representable");
        }
        return new ShaderInterfaceType(numeric, format.componentBits(), format.componentCount());
    }

    private static ShaderInterfaceVariable.Interpolation interpolation(PipelineState.Interpolation value) {
        return switch (value) {
            case FLAT -> ShaderInterfaceVariable.Interpolation.FLAT;
            case NOPERSPECTIVE -> ShaderInterfaceVariable.Interpolation.NO_PERSPECTIVE;
            default -> ShaderInterfaceVariable.Interpolation.SMOOTH;
        };
    }

    private static VertexLayout vertexLayout(PipelineState source) {
        List<VertexBufferLayout> buffers = new ArrayList<>();
        List<VertexAttribute> attributes = new ArrayList<>();
        for (PipelineState.VertexBinding binding : source.vertexBindings()) {
            top.ceroxe.mcvulkanrt.semantic.VertexLayout layout = binding.layout();
            buffers.add(layout.stepRate() == 0 ? VertexBufferLayout.perVertex(binding.slot(), layout.stride())
                    : VertexBufferLayout.perInstance(binding.slot(), layout.stride(), layout.stepRate()));
            for (top.ceroxe.mcvulkanrt.semantic.VertexLayout.Attribute attribute : layout.attributes()) {
                attributes.add(new VertexAttribute(attribute.column(), binding.slot(), attribute.offset(),
                        vertexFormat(attribute.format())));
            }
        }
        return new VertexLayout(buffers, attributes);
    }

    private static VertexFormat vertexFormat(SemanticFormat format) {
        String prefix = switch (format.encoding()) {
            case FLOAT -> "FLOAT";
            case UINT -> "UINT";
            case SINT -> "SINT";
            case UNORM -> "UNORM";
            case SNORM -> "SNORM";
            default -> throw new IllegalArgumentException("vertex format is not exactly representable: " + format);
        };
        String suffix = format.componentCount() == 1 ? "" : "X" + format.componentCount();
        return VertexFormat.valueOf(prefix + format.componentBits() + suffix);
    }

    private static TextureFormat textureFormat(SemanticFormat format) {
        return switch (format) {
            case R8_UNORM -> TextureFormat.R8_UNORM;
            case RG8_UNORM -> TextureFormat.RG8_UNORM;
            case RGBA8_UNORM -> TextureFormat.RGBA8_UNORM;
            case R16_FLOAT -> TextureFormat.R16_FLOAT;
            case RG16_FLOAT -> TextureFormat.RG16_FLOAT;
            case RGBA16_FLOAT -> TextureFormat.RGBA16_FLOAT;
            case R32_FLOAT -> TextureFormat.R32_FLOAT;
            case RG32_FLOAT -> TextureFormat.RG32_FLOAT;
            case RGBA32_FLOAT -> TextureFormat.RGBA32_FLOAT;
            default -> throw new IllegalArgumentException("color target format is not representable: " + format);
        };
    }

    private static ColorTargetBlendState blend(PipelineState.ColorTarget target) {
        if (target.blend().isEmpty()) return ColorTargetBlendState.replace(mask(target.writeMask()));
        PipelineState.BlendState blend = target.blend().orElseThrow();
        return new ColorTargetBlendState(true, blendFactor(blend.color().source()), blendFactor(blend.color().destination()),
                blendOperation(blend.color().operation()), blendFactor(blend.alpha().source()),
                blendFactor(blend.alpha().destination()), blendOperation(blend.alpha().operation()), mask(target.writeMask()));
    }

    private static ColorWriteMask mask(int bits) {
        java.util.EnumSet<ColorWriteMask.Component> components = java.util.EnumSet.noneOf(ColorWriteMask.Component.class);
        if ((bits & 1) != 0) components.add(ColorWriteMask.Component.RED);
        if ((bits & 2) != 0) components.add(ColorWriteMask.Component.GREEN);
        if ((bits & 4) != 0) components.add(ColorWriteMask.Component.BLUE);
        if ((bits & 8) != 0) components.add(ColorWriteMask.Component.ALPHA);
        return new ColorWriteMask(components);
    }

    private static top.ceroxe.rt.renderer.api.BlendFactor blendFactor(PipelineState.BlendFactor value) {
        return top.ceroxe.rt.renderer.api.BlendFactor.valueOf(value.name());
    }

    private static top.ceroxe.rt.renderer.api.BlendOperation blendOperation(PipelineState.BlendOperation value) {
        return top.ceroxe.rt.renderer.api.BlendOperation.valueOf(value.name());
    }

    private static CompareOperation compare(PipelineState.CompareOperation value) {
        return CompareOperation.valueOf(value.name());
    }

    private static PrimitiveTopology topology(PipelineState.PrimitiveTopology value) {
        return switch (value) {
            case TRIANGLES, QUADS -> PrimitiveTopology.TRIANGLE_LIST;
            case LINES, DEBUG_LINES -> PrimitiveTopology.LINE_LIST;
            case DEBUG_LINE_STRIP -> PrimitiveTopology.LINE_STRIP;
            case POINTS -> PrimitiveTopology.POINT_LIST;
            case TRIANGLE_STRIP -> PrimitiveTopology.TRIANGLE_STRIP;
            case TRIANGLE_FAN -> PrimitiveTopology.TRIANGLE_FAN;
        };
    }

    private static RasterState raster(PipelineState.RasterState value) {
        return new RasterState(false, false,
                value.polygonMode() == PipelineState.PolygonMode.WIREFRAME ? RasterState.PolygonMode.LINE
                        : RasterState.PolygonMode.FILL,
                value.cullBackFaces() ? RasterState.CullMode.BACK : RasterState.CullMode.NONE,
                value.frontFace() == PipelineState.FrontFace.CLOCKWISE ? RasterState.FrontFace.CLOCKWISE
                        : RasterState.FrontFace.COUNTER_CLOCKWISE,
                false, value.stencil().isPresent() ? value.stencil().orElseThrow().reference() : 0.0,
                0.0, value.stencil().isPresent() ? value.stencil().orElseThrow().reference() : 0.0, 1.0);
    }

    private static MultisampleState multisample(PipelineState.MultisampleState value) {
        return MultisampleState.allSamples(value.sampleCount());
    }

    private static RenderResourceId id(String label, long salt) {
        return new RenderResourceId(0x6f30_0000_0000_0000L | (label.hashCode() & 0x0000_ffff_ffff_ffffL) ^ salt);
    }

    private static ShaderModule module(String label, ShaderStage stage, int kind, String source,
            ShaderReflection reflection) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        if (compiler == 0L || options == 0L) throw new IllegalStateException("shaderc initialization failed");
        long result = 0L;
        ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false);
        ByteBuffer fileBytes = MemoryUtil.memUTF8("mcvulkanrt-g3-graphics.glsl", true);
        ByteBuffer entryBytes = MemoryUtil.memUTF8("main", true);
        try {
            Shaderc.shaderc_compile_options_set_source_language(options, Shaderc.shaderc_source_language_glsl);
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan,
                    Shaderc.shaderc_env_version_vulkan_1_2);
            result = Shaderc.shaderc_compile_into_spv(compiler, sourceBytes, kind, fileBytes, entryBytes, options);
            if (result == 0L || Shaderc.shaderc_result_get_compilation_status(result)
                    != Shaderc.shaderc_compilation_status_success) {
                throw new IllegalArgumentException("G2 graphics GLSL compilation failed: "
                        + (result == 0L ? "null" : Shaderc.shaderc_result_get_error_message(result)));
            }
            ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result, Shaderc.shaderc_result_get_length(result))
                    .duplicate().order(ByteOrder.nativeOrder());
            return new ShaderModule(id(label, stage.ordinal() + 1L), ResourceVersion.initial(), stage, "main", spirv,
                    reflection);
        } finally {
            if (result != 0L) Shaderc.shaderc_result_release(result);
            MemoryUtil.memFree(entryBytes);
            MemoryUtil.memFree(fileBytes);
            MemoryUtil.memFree(sourceBytes);
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}
