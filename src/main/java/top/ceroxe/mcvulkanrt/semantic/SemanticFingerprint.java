package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;
import java.util.Map;

/**
 * Allocation-free, deterministic diagnostic digest for one semantic command
 * sequence. It is deliberately a fingerprint rather than a persistence format:
 * the replay validator supplies the structural proof and this digest makes a
 * changed submission immediately visible in logs and tests.
 */
final class SemanticFingerprint {
    private static final long SEED = 0x6A09E667F3BCC909L;

    private SemanticFingerprint() {
    }

    static long begin() {
        return SEED;
    }

    static long add(long current, long value) {
        long mixed = current ^ (value + 0x9E3779B97F4A7C15L
                + (current << 6) + (current >>> 2));
        mixed ^= mixed >>> 30;
        mixed *= 0xBF58476D1CE4E5B9L;
        mixed ^= mixed >>> 27;
        mixed *= 0x94D049BB133111EBL;
        return mixed ^ (mixed >>> 31);
    }

    static long addBoolean(long current, boolean value) {
        return add(current, value ? 1L : 0L);
    }

    static long addView(long current, SemanticViewState view) {
        long result = addDouble(current, view.x());
        result = addDouble(result, view.y());
        result = addDouble(result, view.z());
        result = addFloat(result, view.xRotation());
        result = addFloat(result, view.yRotation());
        result = addFloat(result, view.fieldOfView());
        result = addFloat(result, view.depthFar());
        result = addText(result, view.medium());
        result = addBoolean(result, view.detached());
        result = addObject(result, view.matrixLayout());
        float[] matrix = new float[16];
        view.copyViewMatrixTo(matrix);
        for (float value : matrix) result = addFloat(result, value);
        view.copyViewRotationTo(matrix);
        for (float value : matrix) result = addFloat(result, value);
        view.copyViewRotationProjectionTo(matrix);
        for (float value : matrix) result = addFloat(result, value);
        view.copyProjectionMatrixTo(matrix);
        for (float value : matrix) result = addFloat(result, value);
        result = addObject(result, view.depthConvention());
        result = addObject(result, view.framebufferOrigin());
        SemanticViewState.Viewport viewport = view.viewport();
        result = add(result, viewport.x());
        result = add(result, viewport.y());
        result = add(result, viewport.width());
        result = add(result, viewport.height());
        result = addDouble(result, viewport.minDepth());
        result = addDouble(result, viewport.maxDepth());
        SemanticEnvironmentState environment = view.environment();
        result = addText(result, environment.fogType());
        result = addFloat(result, environment.fogRed());
        result = addFloat(result, environment.fogGreen());
        result = addFloat(result, environment.fogBlue());
        result = addFloat(result, environment.fogAlpha());
        result = addFloat(result, environment.environmentalStart());
        result = addFloat(result, environment.environmentalEnd());
        result = addFloat(result, environment.renderDistanceStart());
        result = addFloat(result, environment.renderDistanceEnd());
        result = addFloat(result, environment.skyEnd());
        return addFloat(result, environment.cloudEnd());
    }

    static long addFloat(long current, float value) {
        return add(current, Float.floatToRawIntBits(value));
    }

    static long addDouble(long current, double value) {
        return add(current, Double.doubleToRawLongBits(value));
    }

    static long addText(long current, String value) {
        long result = add(current, value == null ? 0L : value.length());
        if (value != null) {
            for (int index = 0; index < value.length(); ++index) {
                result = add(result, value.charAt(index));
            }
        }
        return result;
    }

    static long addObject(long current, Object value) {
        if (value instanceof Enum<?> enumValue) return add(current, enumValue.ordinal());
        if (value instanceof PipelineState pipeline) return addPipeline(current, pipeline);
        return add(current, value == null ? 0L : value.hashCode());
    }

    static long addDescriptor(long current, SemanticResourceDescriptor descriptor) {
        long result = addObject(current, descriptor.resourceClass());
        if (descriptor instanceof SemanticResourceDescriptor.Buffer buffer) {
            result = add(result, buffer.usageBits());
            return add(result, buffer.byteSize());
        }
        if (descriptor instanceof SemanticResourceDescriptor.Texture texture) {
            result = add(result, texture.usageBits());
            result = addObject(result, texture.format());
            result = add(result, texture.width());
            result = add(result, texture.height());
            result = addObject(result, texture.dimension());
            result = add(result, texture.depth());
            result = add(result, texture.layers());
            result = add(result, texture.mipLevels());
            result = add(result, texture.sampleCount());
            return addBoolean(result, texture.cubeCompatible());
        }
        if (descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            result = addResource(result, view.texture());
            result = add(result, view.baseMipLevel());
            result = add(result, view.mipLevels());
            result = add(result, view.baseArrayLayer());
            result = add(result, view.arrayLayerCount());
            result = addObject(result, view.dimension());
            return addObject(result, view.aspect());
        }
        if (descriptor instanceof SemanticResourceDescriptor.Sampler sampler) {
            result = addObject(result, sampler.addressU());
            result = addObject(result, sampler.addressV());
            result = addObject(result, sampler.minFilter());
            result = addObject(result, sampler.magFilter());
            result = add(result, sampler.maxAnisotropy());
            result = addBoolean(result, sampler.maxLod().isPresent());
            return sampler.maxLod().isPresent() ? addDouble(result, sampler.maxLod().getAsDouble()) : result;
        }
        if (descriptor instanceof SemanticResourceDescriptor.QueryPool pool) return add(result, pool.capacity());
        return result;
    }

    static long addPipeline(long current, PipelineState pipeline) {
        long result = addText(current, pipeline.label());
        PipelineState.ShaderProgram shader = pipeline.shaders();
        result = addText(result, shader.vertexModule());
        result = addText(result, shader.fragmentModule());
        result = addText(result, shader.vertexEntryPoint());
        result = addText(result, shader.fragmentEntryPoint());
        result = addOptionalText(result, shader.vertexSource());
        result = addOptionalText(result, shader.fragmentSource());
        result = addStringMap(result, shader.values());
        result = addStringSet(result, shader.flags());
        result = add(result, shader.bindGroups().size());
        for (PipelineState.BindGroup group : shader.bindGroups()) {
            result = add(result, group.samplers().size());
            for (String sampler : group.samplers()) result = addText(result, sampler);
            result = add(result, group.uniforms().size());
            for (PipelineState.UniformBinding uniform : group.uniforms()) {
                result = addText(result, uniform.name());
                result = addObject(result, uniform.kind());
                result = addOptionalFormat(result, uniform.texelFormat());
            }
        }
        result = addBoolean(result, shader.interfaceContract().isPresent());
        if (shader.interfaceContract().isPresent()) {
            PipelineState.ShaderInterface contract = shader.interfaceContract().orElseThrow();
            result = addStageVariables(result, contract.vertexInputs());
            result = addStageVariables(result, contract.vertexOutputs());
            result = addStageVariables(result, contract.fragmentInputs());
            result = addStageVariables(result, contract.fragmentOutputs());
            result = add(result, contract.bindings().size());
            for (PipelineState.InterfaceBinding binding : contract.bindings()) {
                result = addText(result, binding.name());
                result = add(result, binding.set());
                result = add(result, binding.binding());
                result = addObject(result, binding.kind());
                result = add(result, binding.arrayElements());
                result = addBoolean(result, binding.dynamic());
                result = addStringSet(result, binding.stages());
                result = addOptionalFormat(result, binding.texelFormat());
                result = add(result, binding.byteSize());
            }
            result = add(result, contract.uniformMembers().size());
            for (PipelineState.UniformMember member : contract.uniformMembers()) {
                result = addText(result, member.blockName());
                result = addText(result, member.name());
                result = addText(result, member.typeName());
                result = add(result, member.arrayElements());
                result = add(result, member.offset());
                result = add(result, member.arrayStride());
                result = add(result, member.matrixStride());
                result = addBoolean(result, member.rowMajor());
                result = add(result, member.byteSize());
            }
            result = addBoolean(result, contract.pushConstantLayout().isPresent());
            if (contract.pushConstantLayout().isPresent()) {
                PipelineState.PushConstantLayout push = contract.pushConstantLayout().orElseThrow();
                result = add(result, push.byteSize());
                result = add(result, push.members().size());
                for (PipelineState.UniformMember member : push.members()) {
                    result = addText(result, member.blockName());
                    result = addText(result, member.name());
                    result = addText(result, member.typeName());
                    result = add(result, member.arrayElements());
                    result = add(result, member.offset());
                    result = add(result, member.arrayStride());
                    result = add(result, member.matrixStride());
                    result = addBoolean(result, member.rowMajor());
                    result = add(result, member.byteSize());
                }
            }
        }
        result = addObject(result, pipeline.topology());
        result = add(result, pipeline.vertexBindings().size());
        for (PipelineState.VertexBinding binding : pipeline.vertexBindings()) {
            result = add(result, binding.slot());
            result = addVertexLayout(result, binding.layout());
        }
        result = addObject(result, pipeline.raster().polygonMode());
        result = addBoolean(result, pipeline.raster().cullBackFaces());
        result = addObject(result, pipeline.raster().frontFace());
        result = addBoolean(result, pipeline.raster().stencil().isPresent());
        if (pipeline.raster().stencil().isPresent()) {
            PipelineState.StencilState stencil = pipeline.raster().stencil().orElseThrow();
            result = addObject(result, stencil.comparison());
            result = add(result, stencil.reference());
            result = add(result, stencil.compareMask());
            result = add(result, stencil.writeMask());
            result = addObject(result, stencil.failOperation());
            result = addObject(result, stencil.passOperation());
            result = addObject(result, stencil.depthFailOperation());
        }
        result = add(result, pipeline.raster().multisample().sampleCount());
        result = addBoolean(result, pipeline.raster().multisample().alphaToCoverage());
        result = addBoolean(result, pipeline.raster().multisample().sampleShading());
        result = add(result, pipeline.colorTargets().size());
        for (PipelineState.ColorTarget target : pipeline.colorTargets()) {
            result = addOptionalFormat(result, target.format());
            result = add(result, target.writeMask());
            result = addOptionalBlend(result, target.blend());
        }
        result = addBoolean(result, pipeline.depthState().isPresent());
        if (pipeline.depthState().isPresent()) {
            PipelineState.DepthState depth = pipeline.depthState().get();
            result = addObject(result, depth.comparison());
            result = addBoolean(result, depth.writeEnabled());
            result = addFloat(result, depth.biasScale());
            result = addFloat(result, depth.biasConstant());
        }
        return result;
    }

    private static long addStageVariables(long current, java.util.List<PipelineState.StageVariable> variables) {
        long result = add(current, variables.size());
        for (PipelineState.StageVariable variable : variables) {
            result = addText(result, variable.name());
            result = add(result, variable.location());
            result = addObject(result, variable.format());
            result = add(result, variable.arrayElements());
            result = addObject(result, variable.interpolation());
        }
        return result;
    }

    private static long addVertexLayout(long current, VertexLayout layout) {
        long result = add(current, layout.stride());
        result = add(result, layout.stepRate());
        result = add(result, layout.attributes().size());
        for (VertexLayout.Attribute attribute : layout.attributes()) {
            result = addText(result, attribute.name());
            result = add(result, attribute.column());
            result = add(result, attribute.offset());
            result = addObject(result, attribute.format());
        }
        return result;
    }

    private static long addOptionalText(long current, java.util.Optional<String> value) {
        return value.isPresent() ? addText(add(current, 1L), value.get()) : add(current, 0L);
    }

    private static long addOptionalFormat(long current, java.util.Optional<SemanticFormat> value) {
        return value.isPresent() ? addObject(add(current, 1L), value.get()) : add(current, 0L);
    }

    private static long addOptionalBlend(long current, java.util.Optional<PipelineState.BlendState> value) {
        if (value.isEmpty()) return add(current, 0L);
        PipelineState.BlendState blend = value.get();
        long result = add(current, 1L);
        result = addBlendEquation(result, blend.color());
        return addBlendEquation(result, blend.alpha());
    }

    private static long addBlendEquation(long current, PipelineState.BlendEquation equation) {
        long result = addObject(current, equation.source());
        result = addObject(result, equation.destination());
        return addObject(result, equation.operation());
    }

    private static long addStringMap(long current, Map<String, String> values) {
        long result = add(current, values.size());
        // Map.copyOf deliberately does not promise iteration order. Sorting
        // the keys makes the diagnostic digest stable across JVM processes and
        // keeps equivalent shader define sets replay-equivalent.
        String[] keys = values.keySet().toArray(String[]::new);
        Arrays.sort(keys);
        for (String key : keys) {
            long pair = addText(SEED, key);
            pair = addText(pair, values.get(key));
            result ^= pair + 0x9E3779B97F4A7C15L;
        }
        return result;
    }

    private static long addStringSet(long current, java.util.Set<String> values) {
        long result = add(current, values.size());
        String[] sorted = values.toArray(String[]::new);
        Arrays.sort(sorted);
        for (String value : sorted) result ^= addText(SEED, value) + 0xBF58476D1CE4E5B9L;
        return result;
    }

    static long addResource(long current, SemanticResourceId id) {
        return add(current, id == null ? 0L : id.value());
    }

    static long addBufferSlice(long current, SemanticBufferSlice slice) {
        long result = addResource(current, slice.buffer());
        result = add(result, slice.offset());
        return add(result, slice.length());
    }

    static long addContentSlice(long current, SemanticContentSlice slice) {
        long result = addResource(current, slice.resource());
        result = add(result, slice.plane());
        result = add(result, slice.offset());
        return add(result, slice.length());
    }

    static long addTextureRegion(long current, SemanticTextureRegion region) {
        long result = addResource(current, region.texture());
        result = add(result, region.mipLevel());
        result = add(result, region.layer());
        result = add(result, region.layerCount());
        result = add(result, region.x());
        result = add(result, region.y());
        result = add(result, region.width());
        return add(result, region.height());
    }

    static long addBytes(long current, BorrowedByteWindow source, boolean includeBytes) {
        long result = add(current, source.length());
        if (!includeBytes) return result;
        for (int index = 0; index < source.length(); ++index) {
            result = add(result, source.get(index) & 0xFFL);
        }
        return result;
    }

    static long addPass(long current, RenderPassState pass) {
        long result = addText(current, pass.label());
        result = add(result, pass.colorAttachments().size());
        for (RenderPassState.ColorAttachment attachment : pass.colorAttachments()) {
            result = addBoolean(result, attachment.textureView().isPresent());
            if (attachment.textureView().isPresent()) result = addResource(result, attachment.textureView().get());
            result = addOptionalAttachmentLifecycle(result, attachment.lifecycle());
            result = addFloat(result, attachment.red());
            result = addFloat(result, attachment.green());
            result = addFloat(result, attachment.blue());
            result = addFloat(result, attachment.alpha());
        }
        result = addBoolean(result, pass.depthAttachment().isPresent());
        if (pass.depthAttachment().isPresent()) {
            RenderPassState.DepthAttachment depth = pass.depthAttachment().get();
            result = addResource(result, depth.textureView());
            result = addAttachmentLifecycle(result, depth.lifecycle());
            result = addDouble(result, depth.depth());
        }
        RenderPassState.RenderArea area = pass.area();
        result = add(result, area.x());
        result = add(result, area.y());
        result = add(result, area.width());
        result = add(result, area.height());
        RenderPassState.Viewport viewport = pass.viewport();
        result = add(result, viewport.x());
        result = add(result, viewport.y());
        result = add(result, viewport.width());
        result = add(result, viewport.height());
        result = addDouble(result, viewport.minDepth());
        return addDouble(result, viewport.maxDepth());
    }

    private static long addOptionalAttachmentLifecycle(long current,
            java.util.Optional<RenderPassState.AttachmentLifecycle> value) {
        return value.isPresent() ? addAttachmentLifecycle(add(current, 1L), value.get()) : add(current, 0L);
    }

    private static long addAttachmentLifecycle(long current, RenderPassState.AttachmentLifecycle lifecycle) {
        long result = addObject(current, lifecycle.loadOperation());
        result = addObject(result, lifecycle.storeOperation());
        result = addBoolean(result, lifecycle.resolveTextureView().isPresent());
        if (lifecycle.resolveTextureView().isPresent()) {
            result = addResource(result, lifecycle.resolveTextureView().get());
        }
        return add(result, lifecycle.sampleCount());
    }

    static long addDrawState(long current, SemanticDrawState state) {
        long result = addObject(current, state.pipeline());
        result = add(result, state.vertexBufferCount());
        for (int index = 0; index < state.vertexBufferCount(); ++index) {
            result = add(result, state.vertexBufferSlot(index));
            result = addResource(result, state.vertexBufferResource(index));
            result = add(result, state.vertexBufferOffset(index));
            result = add(result, state.vertexBufferLength(index));
        }
        result = addResource(result, state.indexBuffer());
        result = addObject(result, state.indexEncoding());
        result = add(result, state.uniformCount());
        for (int index = 0; index < state.uniformCount(); ++index) {
            result = addText(result, state.uniformName(index));
            result = addResource(result, state.uniformResource(index));
            result = add(result, state.uniformOffset(index));
            result = add(result, state.uniformLength(index));
        }
        result = add(result, state.textureCount());
        for (int index = 0; index < state.textureCount(); ++index) {
            result = addText(result, state.textureName(index));
            result = addResource(result, state.textureView(index));
            result = addResource(result, state.sampler(index));
        }
        result = addBoolean(result, state.scissorEnabled());
        result = add(result, state.scissorX());
        result = add(result, state.scissorY());
        result = add(result, state.scissorWidth());
        return add(result, state.scissorHeight());
    }
}
