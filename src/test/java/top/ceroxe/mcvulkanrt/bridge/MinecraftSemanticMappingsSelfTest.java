package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendEquation;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.platform.BlendOp;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.platform.PolygonMode;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.Optional;
import java.util.OptionalDouble;
import org.joml.Vector4f;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.RenderPassState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDimension;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureViewDimension;

/**
 * Structural oracle for the Minecraft-only edge of the semantic bridge.
 *
 * <p>This executes against the real mapped Minecraft classes, then compares
 * every meaningful output field with the source descriptor. It deliberately
 * does not open a device or submit OpenGL work.</p>
 */
public final class MinecraftSemanticMappingsSelfTest {
    private MinecraftSemanticMappingsSelfTest() {
    }

    public static void main(String[] args) {
        verifyEveryFormatRetainsItsExactName();
        verifyTextureAndSamplerDescriptors();
        verifyRenderPassAttachmentAndAreaSemantics();
        verifyAttachmentlessPassPreservesZeroViewport();
        verifyPipelineFixedFunctionAndLayoutSemantics();
        verifyEveryDepthAndBlendVariant();
        System.out.println("MINECRAFT_SEMANTIC_MAPPINGS_OK");
    }

    private static void verifyEveryFormatRetainsItsExactName() {
        for (GpuFormat format : GpuFormat.values()) {
            SemanticFormat mapped = MinecraftSemanticMappings.format(format);
            require(mapped.name().equals(format.name()), "format mapping changed " + format);
            require(mapped.byteSize() == format.blockSize(), "format byte size changed " + format);
            require(mapped.byteAlignment() == format.byteAlignment(), "format alignment changed " + format);
        }
    }

    private static void verifyTextureAndSamplerDescriptors() {
        int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING
                | GpuTexture.USAGE_CUBEMAP_COMPATIBLE;
        SemanticResourceDescriptor.Texture texture = MinecraftSemanticMappings.textureDescriptor(usage,
                GpuFormat.RGBA16_FLOAT, 64, 32, 6, 4);
        require(texture.usageBits() == Integer.toUnsignedLong(usage)
                        && texture.format() == SemanticFormat.RGBA16_FLOAT
                        && texture.width() == 64 && texture.height() == 32
                        && texture.layers() == 6 && texture.mipLevels() == 4 && texture.cubeCompatible()
                        && texture.dimension() == SemanticTextureDimension.TEXTURE_2D
                        && texture.depth() == 1 && texture.sampleCount() == 1,
                "texture descriptor lost a source field");

        SemanticResourceDescriptor.Sampler sampler = MinecraftSemanticMappings.samplerDescriptor(
                AddressMode.REPEAT, AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.LINEAR,
                8, OptionalDouble.of(4.5));
        require(sampler.addressU() == SemanticResourceDescriptor.AddressMode.REPEAT
                        && sampler.addressV() == SemanticResourceDescriptor.AddressMode.CLAMP_TO_EDGE
                        && sampler.minFilter() == SemanticResourceDescriptor.FilterMode.NEAREST
                        && sampler.magFilter() == SemanticResourceDescriptor.FilterMode.LINEAR
                        && sampler.maxAnisotropy() == 8 && sampler.maxLod().equals(OptionalDouble.of(4.5)),
                "sampler descriptor lost a source field");

        FakeTexture cube = new FakeTexture(usage, GpuFormat.RGBA8_UNORM, 32, 32, 6, 1);
        IdentityResourceTable resources = new IdentityResourceTable(1);
        SemanticResourceId cubeId = resources.add(cube);
        SemanticTextureRegion fullCubeMip = MinecraftSemanticMappings.fullTexture(cube, resources);
        require(fullCubeMip.equals(new SemanticTextureRegion(cubeId, 0, 0, 6, 0, 0, 32, 32)),
                "whole-texture clear lost cubemap layers");
        SemanticTextureRegion partialCubeMip = MinecraftSemanticMappings.textureMipLayers(
                cube, 0, 3, 5, 11, 13, resources);
        require(partialCubeMip.equals(new SemanticTextureRegion(cubeId, 0, 0, 6, 3, 5, 11, 13)),
                "regional clear lost cubemap layers");
        SemanticResourceDescriptor.TextureView cubeView = MinecraftSemanticMappings.textureViewDescriptor(
                cube, 0, 1, cubeId);
        require(cubeView.baseArrayLayer() == 0 && cubeView.arrayLayerCount() == 6
                        && cubeView.dimension() == SemanticTextureViewDimension.CUBE
                        && cubeView.aspect() == SemanticTextureAspect.COLOR && cubeView.executable(),
                "texture view lost captured shape, aspect, or layer range");
    }

    private static void verifyRenderPassAttachmentAndAreaSemantics() {
        FakeTexture colorTexture = new FakeTexture(GpuTexture.USAGE_RENDER_ATTACHMENT,
                GpuFormat.RGBA8_UNORM, 64, 32, 1, 1);
        FakeTexture depthTexture = new FakeTexture(GpuTexture.USAGE_RENDER_ATTACHMENT,
                GpuFormat.D32_FLOAT, 64, 32, 1, 1);
        FakeTextureView colorView = new FakeTextureView(colorTexture, 0, 1);
        FakeTextureView depthView = new FakeTextureView(depthTexture, 0, 1);
        IdentityResourceTable resources = new IdentityResourceTable(4);
        SemanticResourceId colorId = resources.add(colorTexture);
        SemanticResourceId depthId = resources.add(depthTexture);
        SemanticResourceId colorViewId = resources.add(colorView);
        SemanticResourceId depthViewId = resources.add(depthView);
        require(!colorId.equals(depthId), "resource identity aliases distinct textures");

        RenderPassDescriptor descriptor = RenderPassDescriptor.create(() -> "mapping-oracle")
                .withColorAttachment(colorView, Optional.of(new Vector4f(0.1f, 0.2f, 0.3f, 0.4f)))
                .withUnusedColorAttachment()
                .withDepthAttachment(depthView, OptionalDouble.of(0.75))
                .withRenderArea(new RenderPass.RenderArea(3, 5, 29, 17));
        RenderPassState mapped = MinecraftSemanticMappings.renderPass(descriptor, resources);
        require(mapped.label().equals("mapping-oracle") && mapped.colorAttachments().size() == 2,
                "render pass label or attachment count changed");
        RenderPassState.ColorAttachment color = mapped.colorAttachments().getFirst();
        require(color.textureView().equals(Optional.of(colorViewId)) && color.clear()
                        && color.red() == 0.1f && color.green() == 0.2f && color.blue() == 0.3f
                        && color.alpha() == 0.4f,
                "color attachment semantics changed");
        RenderPassState.AttachmentLifecycle colorLifecycle = color.lifecycle().orElseThrow();
        require(colorLifecycle.loadOperation() == RenderPassState.LoadOperation.CLEAR
                        && colorLifecycle.storeOperation() == RenderPassState.StoreOperation.STORE
                        && colorLifecycle.resolveTextureView().isEmpty() && colorLifecycle.sampleCount() == 1,
                "color attachment lifecycle changed");
        require(mapped.colorAttachments().get(1).equals(RenderPassState.ColorAttachment.unused()),
                "unused color attachment changed");
        RenderPassState.DepthAttachment depth = mapped.depthAttachment().orElseThrow();
        require(depth.textureView().equals(depthViewId) && depth.clear() && depth.depth() == 0.75,
                "depth attachment semantics changed");
        require(depth.lifecycle().loadOperation() == RenderPassState.LoadOperation.CLEAR
                        && depth.lifecycle().storeOperation() == RenderPassState.StoreOperation.STORE
                        && depth.lifecycle().resolveTextureView().isEmpty() && depth.lifecycle().sampleCount() == 1,
                "depth attachment lifecycle changed");
        require(mapped.area().equals(new RenderPassState.RenderArea(3, 5, 29, 17)),
                "render area semantics changed");
        require(mapped.viewport().equals(new RenderPassState.Viewport(0, 0, 64, 32, 0.0, 1.0)),
                "attachment-derived viewport semantics changed");
        SemanticTextureRegion full = MinecraftSemanticMappings.fullTexture(colorTexture, resources);
        require(full.equals(new SemanticTextureRegion(colorId, 0, 0, 1, 0, 0, 64, 32)),
                "full texture mapping changed");
    }

    private static void verifyPipelineFixedFunctionAndLayoutSemantics() {
        VertexFormat layout = VertexFormat.builder(1)
                .addAttribute("Position", GpuFormat.R32_FLOAT, 3)
                .addAttribute("Color", GpuFormat.RGBA8_UNORM)
                .build();
        BindGroupLayout bindings = BindGroupLayout.builder()
                .withSampler("Atlas")
                .withUniform("Frame", UniformType.UNIFORM_BUFFER)
                .withUniform("Lookup", UniformType.TEXEL_BUFFER, GpuFormat.RG16_FLOAT)
                .build();
        BlendFunction blend = new BlendFunction(
                new BlendEquation(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA, BlendOp.ADD),
                new BlendEquation(BlendFactor.ONE, BlendFactor.ZERO, BlendOp.REVERSE_SUBTRACT));
        RenderPipeline source = basePipeline()
                .withShaderDefine("FOG", 2)
                .withShaderDefine("ALPHA_TEST")
                .withBindGroupLayout(bindings)
                .withVertexBinding(2, layout)
                .withColorTargetState(0, new ColorTargetState(Optional.of(blend), GpuFormat.RGBA16_FLOAT, 0xB))
                .withUnusedColorTargetState(1)
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true, 1.5f, -2.0f))
                .withPolygonMode(PolygonMode.WIREFRAME)
                .withCull(false)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLE_STRIP)
                .build();
        PipelineState mapped = MinecraftSemanticMappings.pipeline(source, Optional.of("vertex executable"),
                Optional.of("fragment executable"));

        require(mapped.label().equals(source.getLocation().toString())
                        && mapped.topology() == PipelineState.PrimitiveTopology.TRIANGLE_STRIP
                        && mapped.raster().polygonMode() == PipelineState.PolygonMode.WIREFRAME
                        && !mapped.raster().cullBackFaces(),
                "pipeline raster semantics changed");
        require(mapped.shaders().vertexModule().equals(source.getVertexShader().toString())
                        && mapped.shaders().fragmentModule().equals(source.getFragmentShader().toString())
                        && mapped.shaders().vertexEntryPoint().equals("main")
                        && mapped.shaders().fragmentEntryPoint().equals("main")
                        && mapped.shaders().vertexSource().equals(Optional.of("vertex executable"))
                        && mapped.shaders().fragmentSource().equals(Optional.of("fragment executable"))
                        && mapped.shaders().values().equals(source.getShaderDefines().values())
                        && mapped.shaders().flags().equals(source.getShaderDefines().flags()),
                "pipeline shader identity or defines changed");
        require(mapped.shaders().reflectionStatus()
                        == PipelineState.ShaderProgram.ReflectionStatus.DEFERRED_FROM_RETAINED_SOURCE,
                "retained shader interface was not explicitly marked for generic reflection");
        require(mapped.vertexBindings().size() == 1 && mapped.vertexBindings().getFirst().slot() == 2,
                "vertex binding slot changed");
        var mappedLayout = mapped.vertexBindings().getFirst().layout();
        require(mappedLayout.stride() == layout.getVertexSize() && mappedLayout.stepRate() == 1
                        && mappedLayout.attributes().size() == 4
                        && mappedLayout.attributes().get(0).name().equals("Position")
                        && mappedLayout.attributes().get(2).column() == 2
                        && mappedLayout.attributes().get(3).name().equals("Color"),
                "vertex layout changed");
        require(mapped.shaders().bindGroups().size() == 1
                        && mapped.shaders().bindGroups().getFirst().samplers().equals(java.util.List.of("Atlas"))
                        && mapped.shaders().bindGroups().getFirst().uniforms().size() == 2
                        && mapped.shaders().bindGroups().getFirst().uniforms().get(1).texelFormat()
                                .equals(Optional.of(SemanticFormat.RG16_FLOAT)),
                "bind-group semantics changed");
        PipelineState.ColorTarget target = mapped.colorTargets().getFirst();
        require(target.format().equals(Optional.of(SemanticFormat.RGBA16_FLOAT)) && target.writeMask() == 0xB
                        && target.blend().orElseThrow().alpha().operation()
                                == PipelineState.BlendOperation.REVERSE_SUBTRACT
                        && mapped.colorTargets().get(1).equals(PipelineState.ColorTarget.unused()),
                "color-target semantics changed");
        PipelineState.DepthState depth = mapped.depthState().orElseThrow();
        require(depth.comparison() == PipelineState.CompareOperation.GREATER_OR_EQUAL && depth.writeEnabled()
                        && depth.biasScale() == 1.5f && depth.biasConstant() == -2.0f,
                "depth semantics changed");
    }

    private static void verifyAttachmentlessPassPreservesZeroViewport() {
        RenderPassDescriptor descriptor = RenderPassDescriptor.create(() -> "attachmentless")
                .withRenderArea(new RenderPass.RenderArea(0, 0, 1, 1));
        RenderPassState mapped = MinecraftSemanticMappings.renderPass(descriptor, new IdentityResourceTable(1));
        require(mapped.colorAttachments().isEmpty() && mapped.depthAttachment().isEmpty()
                        && mapped.viewport().equals(new RenderPassState.Viewport(0, 0, 0, 0, 0.0, 1.0)),
                "attachmentless pass did not preserve the source zero viewport");
    }

    private static void verifyEveryDepthAndBlendVariant() {
        for (CompareOp value : CompareOp.values()) {
            PipelineState.DepthState mapped = MinecraftSemanticMappings.pipeline(basePipeline()
                    .withDepthStencilState(new DepthStencilState(value, false))
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .build(), Optional.of("vertex executable"), Optional.of("fragment executable"))
                    .depthState().orElseThrow();
            require(mapped.comparison() == expectedComparison(value), "depth comparison changed " + value);
        }
        for (BlendFactor value : BlendFactor.values()) {
            BlendFunction blend = new BlendFunction(value, BlendFactor.ONE, BlendOp.MAX);
            PipelineState.BlendEquation mapped = MinecraftSemanticMappings.pipeline(basePipeline()
                    .withColorTargetState(new ColorTargetState(Optional.of(blend), GpuFormat.RGBA8_UNORM, 0xF))
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .build(), Optional.of("vertex executable"), Optional.of("fragment executable"))
                    .colorTargets().getFirst().blend().orElseThrow().color();
            require(mapped.source() == expectedFactor(value) && mapped.destination() == PipelineState.BlendFactor.ONE
                            && mapped.operation() == PipelineState.BlendOperation.MAXIMUM,
                    "blend factor changed " + value);
        }
    }

    private static RenderPipeline.Builder basePipeline() {
        return RenderPipeline.builder()
                .withLocation("mapping_oracle")
                .withVertexShader("mapping_vertex")
                .withFragmentShader("mapping_fragment");
    }

    private static PipelineState.CompareOperation expectedComparison(CompareOp source) {
        return switch (source) {
            case ALWAYS_PASS -> PipelineState.CompareOperation.ALWAYS;
            case LESS_THAN -> PipelineState.CompareOperation.LESS;
            case LESS_THAN_OR_EQUAL -> PipelineState.CompareOperation.LESS_OR_EQUAL;
            case EQUAL -> PipelineState.CompareOperation.EQUAL;
            case NOT_EQUAL -> PipelineState.CompareOperation.NOT_EQUAL;
            case GREATER_THAN_OR_EQUAL -> PipelineState.CompareOperation.GREATER_OR_EQUAL;
            case GREATER_THAN -> PipelineState.CompareOperation.GREATER;
            case NEVER_PASS -> PipelineState.CompareOperation.NEVER;
        };
    }

    private static PipelineState.BlendFactor expectedFactor(BlendFactor source) {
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

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeTexture extends GpuTexture {
        private boolean closed;

        private FakeTexture(int usage, GpuFormat format, int width, int height, int layers, int mipLevels) {
            super(usage, "mapping-oracle", format, width, height, layers, mipLevels);
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }

    private static final class FakeTextureView extends GpuTextureView {
        private boolean closed;

        private FakeTextureView(GpuTexture texture, int baseMipLevel, int mipLevels) {
            super(texture, baseMipLevel, mipLevels);
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }
}
