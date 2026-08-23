package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Objects;
import org.joml.Vector4fc;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.RenderPassState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDimension;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureViewDimension;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;

/** Structural Mojang-to-generic conversions. No conversion depends on a Minecraft content category. */
final class MinecraftSemanticMappings {
    private MinecraftSemanticMappings() {
    }

    static SemanticResourceDescriptor.Texture textureDescriptor(int usage, GpuFormat format, int width,
            int height, int layers, int mipLevels) {
        return new SemanticResourceDescriptor.Texture(Integer.toUnsignedLong(usage), format(format), width, height,
                layers, mipLevels, (usage & GpuTexture.USAGE_CUBEMAP_COMPATIBLE) != 0,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
    }

    static SemanticResourceDescriptor.Sampler samplerDescriptor(AddressMode addressModeU, AddressMode addressModeV,
            FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod) {
        return new SemanticResourceDescriptor.Sampler(
                SemanticResourceDescriptor.AddressMode.valueOf(addressModeU.name()),
                SemanticResourceDescriptor.AddressMode.valueOf(addressModeV.name()),
                SemanticResourceDescriptor.FilterMode.valueOf(minFilter.name()),
                SemanticResourceDescriptor.FilterMode.valueOf(magFilter.name()),
                maxAnisotropy, maxLod);
    }

    static SemanticResourceDescriptor.TextureView textureViewDescriptor(GpuTexture texture, int baseMipLevel,
            int mipLevels, SemanticResourceId textureId) {
        int layers = texture.getDepthOrLayers();
        SemanticTextureViewDimension dimension;
        if ((texture.usage() & GpuTexture.USAGE_CUBEMAP_COMPATIBLE) != 0) {
            if (layers < 6 || layers % 6 != 0) {
                throw new IllegalStateException("Cube-compatible texture has a non-cube layer count");
            }
            dimension = layers == 6 ? SemanticTextureViewDimension.CUBE : SemanticTextureViewDimension.CUBE_ARRAY;
        } else {
            dimension = layers == 1 ? SemanticTextureViewDimension.TEXTURE_2D
                    : SemanticTextureViewDimension.TEXTURE_2D_ARRAY;
        }
        return new SemanticResourceDescriptor.TextureView(textureId, baseMipLevel, mipLevels, 0, layers, dimension,
                SemanticTextureAspect.fromFormatAspect(format(texture.getFormat()).aspect()));
    }

    static RenderPassState renderPass(RenderPassDescriptor descriptor, IdentityResourceTable resources) {
        List<RenderPassState.ColorAttachment> colors = new ArrayList<>(descriptor.colorAttachments().size());
        for (RenderPassDescriptor.Attachment<Optional<Vector4fc>> attachment : descriptor.colorAttachments()) {
            if (attachment == null) {
                colors.add(RenderPassState.ColorAttachment.unused());
                continue;
            }
            Optional<Vector4fc> clear = attachment.clearValue();
            Vector4fc value = clear.orElse(null);
            colors.add(new RenderPassState.ColorAttachment(Optional.of(resources.require(attachment.textureView())),
                    Optional.of(RenderPassState.AttachmentLifecycle.singleSampledStored(clear.isPresent())),
                    value == null ? 0.0f : value.x(), value == null ? 0.0f : value.y(),
                    value == null ? 0.0f : value.z(), value == null ? 0.0f : value.w()));
        }

        Optional<RenderPassState.DepthAttachment> depth = Optional.empty();
        RenderPassDescriptor.Attachment<OptionalDouble> depthAttachment = descriptor.depthAttachment();
        if (depthAttachment != null) {
            OptionalDouble clear = depthAttachment.clearValue();
            depth = Optional.of(new RenderPassState.DepthAttachment(resources.require(depthAttachment.textureView()),
                    RenderPassState.AttachmentLifecycle.singleSampledStored(clear.isPresent()), clear.orElse(0.0)));
        }
        RenderPass.RenderArea area = descriptor.renderArea;
        if (area == null) throw new IllegalStateException("Render pass is missing its resolved render area");
        String label = descriptor.label().get();
        if (label == null) throw new IllegalStateException("Render-pass label supplier returned null");
        GpuTextureView viewportSource = null;
        for (RenderPassDescriptor.Attachment<Optional<Vector4fc>> attachment : descriptor.colorAttachments()) {
            if (attachment != null) viewportSource = attachment.textureView();
        }
        if (viewportSource == null && depthAttachment != null) viewportSource = depthAttachment.textureView();
        return new RenderPassState(label, colors, depth,
                new RenderPassState.RenderArea(area.x(), area.y(), area.width(), area.height()),
                viewportSource == null ? new RenderPassState.Viewport(0, 0, 0, 0, 0.0, 1.0)
                        : new RenderPassState.Viewport(0, 0, viewportSource.getWidth(0),
                                viewportSource.getHeight(0), 0.0, 1.0));
    }

    static PipelineState pipeline(RenderPipeline source, Optional<String> vertexSource,
            Optional<String> fragmentSource) {
        List<PipelineState.VertexBinding> vertexBindings = new ArrayList<>();
        VertexFormat[] formats = source.getVertexFormatBindings();
        if (formats == null || formats.length != 16) {
            throw new IllegalStateException("Pipeline vertex-binding array is incomplete");
        }
        for (int slot = 0; slot < formats.length; ++slot) {
            if (formats[slot] != null) {
                vertexBindings.add(new PipelineState.VertexBinding(slot, vertexLayout(formats[slot])));
            }
        }

        ColorTargetState[] sourceTargets = source.getColorTargetStates();
        if (sourceTargets == null) throw new IllegalStateException("Pipeline color-target state is missing");
        List<PipelineState.ColorTarget> colorTargets = new ArrayList<>(sourceTargets.length);
        for (ColorTargetState target : sourceTargets) {
            colorTargets.add(target == null ? PipelineState.ColorTarget.unused() : colorTarget(target));
        }

        var defines = source.getShaderDefines();
        PipelineState.ShaderProgram shaders = new PipelineState.ShaderProgram(
                source.getVertexShader().toString(), source.getFragmentShader().toString(), "main", "main",
                vertexSource, fragmentSource, defines.values(), defines.flags(),
                bindGroups(source.getBindGroupLayouts()), Optional.empty());
        return new PipelineState(source.getLocation().toString(), shaders, vertexBindings,
                PipelineState.PrimitiveTopology.valueOf(source.getPrimitiveTopology().name()),
                new PipelineState.RasterState(
                        PipelineState.PolygonMode.valueOf(source.getPolygonMode().name()), source.isCull(),
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)),
                colorTargets, Optional.ofNullable(source.getDepthStencilState()).map(
                        MinecraftSemanticMappings::depthState));
    }

    static PipelineState withShaderInterface(PipelineState source, PipelineState.ShaderInterface shaderInterface) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(shaderInterface, "shaderInterface");
        PipelineState.ShaderProgram shaders = source.shaders();
        PipelineState.ShaderProgram enriched = new PipelineState.ShaderProgram(
                shaders.vertexModule(), shaders.fragmentModule(), shaders.vertexEntryPoint(),
                shaders.fragmentEntryPoint(), shaders.vertexSource(), shaders.fragmentSource(),
                shaders.values(), shaders.flags(), shaders.bindGroups(), Optional.of(shaderInterface));
        return new PipelineState(source.label(), enriched, source.vertexBindings(), source.topology(),
                source.raster(), source.colorTargets(), source.depthState());
    }

    static SemanticTextureRegion fullTexture(GpuTexture texture, IdentityResourceTable resources) {
        return textureMipLayers(texture, 0, 0, 0, texture.getWidth(0), texture.getHeight(0), resources);
    }

    /**
     * OpenGL whole-texture clear commands attach mip zero as a layered image.
     * Preserve every affected layer rather than silently modeling a cubemap
     * clear as a write to its first face only.
     */
    static SemanticTextureRegion textureMipLayers(GpuTexture texture, int mipLevel, int x, int y,
            int width, int height, IdentityResourceTable resources) {
        return new SemanticTextureRegion(resources.require(texture), mipLevel, 0, texture.getDepthOrLayers(),
                x, y, width, height);
    }

    static SemanticTextureRegion textureRegion(GpuTexture texture, int mipLevel, int layer, int x, int y,
            int width, int height, IdentityResourceTable resources) {
        return new SemanticTextureRegion(resources.require(texture), mipLevel, layer, 1, x, y, width, height);
    }

    static SemanticFormat format(GpuFormat source) {
        return SemanticFormat.valueOf(source.name());
    }

    private static VertexLayout vertexLayout(VertexFormat source) {
        List<VertexLayout.Attribute> attributes = new ArrayList<>(source.getElements().size());
        Map<String, Integer> nextColumn = new HashMap<>();
        for (VertexFormatElement element : source.getElements()) {
            int column = nextColumn.getOrDefault(element.name(), 0);
            nextColumn.put(element.name(), column + 1);
            attributes.add(new VertexLayout.Attribute(element.name(), column, element.offset(),
                    format(element.format())));
        }
        return new VertexLayout(source.getVertexSize(), source.getStepRate(), attributes);
    }

    private static List<PipelineState.BindGroup> bindGroups(List<BindGroupLayout> sourceGroups) {
        List<PipelineState.BindGroup> groups = new ArrayList<>(sourceGroups.size());
        for (BindGroupLayout source : sourceGroups) {
            List<PipelineState.UniformBinding> uniforms = new ArrayList<>(source.getUniforms().size());
            for (BindGroupLayout.UniformDescription uniform : source.getUniforms()) {
                PipelineState.UniformKind kind = PipelineState.UniformKind.valueOf(uniform.type().name());
                uniforms.add(new PipelineState.UniformBinding(uniform.name(), kind,
                        Optional.ofNullable(uniform.gpuFormat()).map(MinecraftSemanticMappings::format)));
            }
            groups.add(new PipelineState.BindGroup(source.getSamplers(), uniforms));
        }
        return groups;
    }

    private static PipelineState.ColorTarget colorTarget(ColorTargetState source) {
        return new PipelineState.ColorTarget(Optional.of(format(source.format())), source.writeMask(),
                source.blendFunction().map(MinecraftSemanticMappings::blendState));
    }

    private static PipelineState.BlendState blendState(BlendFunction source) {
        return new PipelineState.BlendState(blendEquation(source.color()), blendEquation(source.alpha()));
    }

    private static PipelineState.BlendEquation blendEquation(
            com.mojang.blaze3d.pipeline.BlendEquation source) {
        return new PipelineState.BlendEquation(blendFactor(source.sourceFactor()),
                blendFactor(source.destFactor()), blendOperation(source.op()));
    }

    private static PipelineState.BlendFactor blendFactor(com.mojang.blaze3d.platform.BlendFactor source) {
        return switch (source) {
            case CONSTANT_ALPHA -> PipelineState.BlendFactor.CONSTANT_ALPHA;
            case CONSTANT_COLOR -> PipelineState.BlendFactor.CONSTANT_COLOR;
            case DST_ALPHA -> PipelineState.BlendFactor.DESTINATION_ALPHA;
            case DST_COLOR -> PipelineState.BlendFactor.DESTINATION_COLOR;
            case ONE -> PipelineState.BlendFactor.ONE;
            case ONE_MINUS_CONSTANT_ALPHA -> PipelineState.BlendFactor.ONE_MINUS_CONSTANT_ALPHA;
            case ONE_MINUS_CONSTANT_COLOR -> PipelineState.BlendFactor.ONE_MINUS_CONSTANT_COLOR;
            case ONE_MINUS_DST_ALPHA -> PipelineState.BlendFactor.ONE_MINUS_DESTINATION_ALPHA;
            case ONE_MINUS_DST_COLOR -> PipelineState.BlendFactor.ONE_MINUS_DESTINATION_COLOR;
            case ONE_MINUS_SRC_ALPHA -> PipelineState.BlendFactor.ONE_MINUS_SOURCE_ALPHA;
            case ONE_MINUS_SRC_COLOR -> PipelineState.BlendFactor.ONE_MINUS_SOURCE_COLOR;
            case SRC_ALPHA -> PipelineState.BlendFactor.SOURCE_ALPHA;
            case SRC_ALPHA_SATURATE -> PipelineState.BlendFactor.SOURCE_ALPHA_SATURATE;
            case SRC_COLOR -> PipelineState.BlendFactor.SOURCE_COLOR;
            case ZERO -> PipelineState.BlendFactor.ZERO;
        };
    }

    private static PipelineState.BlendOperation blendOperation(com.mojang.blaze3d.platform.BlendOp source) {
        return switch (source) {
            case ADD -> PipelineState.BlendOperation.ADD;
            case SUBTRACT -> PipelineState.BlendOperation.SUBTRACT;
            case REVERSE_SUBTRACT -> PipelineState.BlendOperation.REVERSE_SUBTRACT;
            case MIN -> PipelineState.BlendOperation.MINIMUM;
            case MAX -> PipelineState.BlendOperation.MAXIMUM;
        };
    }

    private static PipelineState.DepthState depthState(DepthStencilState source) {
        PipelineState.CompareOperation comparison = switch (source.depthTest()) {
            case ALWAYS_PASS -> PipelineState.CompareOperation.ALWAYS;
            case LESS_THAN -> PipelineState.CompareOperation.LESS;
            case LESS_THAN_OR_EQUAL -> PipelineState.CompareOperation.LESS_OR_EQUAL;
            case EQUAL -> PipelineState.CompareOperation.EQUAL;
            case NOT_EQUAL -> PipelineState.CompareOperation.NOT_EQUAL;
            case GREATER_THAN_OR_EQUAL -> PipelineState.CompareOperation.GREATER_OR_EQUAL;
            case GREATER_THAN -> PipelineState.CompareOperation.GREATER;
            case NEVER_PASS -> PipelineState.CompareOperation.NEVER;
        };
        return new PipelineState.DepthState(comparison, source.writeDepth(), source.depthBiasScaleFactor(),
                source.depthBiasConstant());
    }
}
