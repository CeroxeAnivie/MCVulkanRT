package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.Optional;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.ShaderStage;

/**
 * Supplies an independently compiled RT program for captured generic input.
 *
 * <p>The provider is the explicit boundary for shader translation. The capture layer may pass
 * retained source and reflection facts to an implementation, but this contract never treats a
 * raster GLSL module as a ray-generation or hit shader. A missing provider result keeps the frame
 * unavailable instead of substituting a placeholder program.</p>
 */
@FunctionalInterface
public interface RendererApiRtShaderProvider {
    Optional<ResolvedPipeline> resolve(PipelineState capturedPipeline);

    record ResolvedPipeline(RayTracingPipelineState pipeline, BindingLayout layout,
            BindingKey outputBinding, BindingKey accelerationStructureBinding,
            RayTracingGeometryMapper.PositionBinding positionBinding,
            Map<String, BindingKey> bufferBindings,
            Map<String, TextureBinding> textureBindings,
            Set<BindingKey> perDrawBindings,
            Optional<GeometryBinding> geometryBinding,
            int shaderBindingTableRecordOffset) {
        public ResolvedPipeline {
            pipeline = Objects.requireNonNull(pipeline, "pipeline");
            layout = Objects.requireNonNull(layout, "layout");
            outputBinding = Objects.requireNonNull(outputBinding, "outputBinding");
            accelerationStructureBinding = Objects.requireNonNull(accelerationStructureBinding,
                    "accelerationStructureBinding");
            positionBinding = Objects.requireNonNull(positionBinding, "positionBinding");
            bufferBindings = Map.copyOf(Objects.requireNonNull(bufferBindings, "bufferBindings"));
            textureBindings = Map.copyOf(Objects.requireNonNull(textureBindings, "textureBindings"));
            perDrawBindings = Set.copyOf(Objects.requireNonNull(perDrawBindings, "perDrawBindings"));
            geometryBinding = Objects.requireNonNull(geometryBinding, "geometryBinding");
            if (shaderBindingTableRecordOffset < 0 || shaderBindingTableRecordOffset > 0x00ff_ffff) {
                throw new IllegalArgumentException("invalid RT hit-group SBT record offset");
            }
            if (!pipeline.program().bindingLayout().entries().equals(layout.entries())) {
                throw new IllegalArgumentException("RT pipeline and provider layout differ");
            }
            Set<BindingKey> capturedBindings = new HashSet<>();
            for (Map.Entry<String, BindingKey> entry : bufferBindings.entrySet()) {
                requireName(entry.getKey());
                capturedBindings.add(Objects.requireNonNull(entry.getValue(), "buffer binding key"));
                requireCaptured(layout, entry.getValue(), perDrawBindings.contains(entry.getValue()), BindingType.UNIFORM_BUFFER,
                        BindingType.READ_ONLY_STORAGE_BUFFER, BindingType.READ_WRITE_STORAGE_BUFFER);
            }
            for (Map.Entry<String, TextureBinding> entry : textureBindings.entrySet()) {
                requireName(entry.getKey());
                Objects.requireNonNull(entry.getValue(), "texture binding");
                capturedBindings.add(entry.getValue().texture());
                entry.getValue().sampler().ifPresent(capturedBindings::add);
                requireTextureMapping(layout, entry.getValue(), perDrawBindings);
            }
            if (geometryBinding.isPresent()) {
                requireGeometryMapping(layout, geometryBinding.orElseThrow(), outputBinding,
                        accelerationStructureBinding, bufferBindings, textureBindings, perDrawBindings);
            }
            require(layout, outputBinding, BindingType.READ_WRITE_STORAGE_TEXTURE);
            require(layout, accelerationStructureBinding, BindingType.ACCELERATION_STRUCTURE);
            if (outputBinding.equals(accelerationStructureBinding)) {
                throw new IllegalArgumentException("RT output and TLAS bindings must differ");
            }
            for (BindingKey key : perDrawBindings) {
                if (key.equals(outputBinding) || key.equals(accelerationStructureBinding)) {
                    throw new IllegalArgumentException("reserved RT binding cannot be per-draw: " + key);
                }
                BindingLayoutEntry declaration = layout.require(key);
                if (declaration.arrayCount() < 1) {
                    throw new IllegalArgumentException("per-draw RT binding has no descriptor capacity: " + key);
                }
                if (!capturedBindings.contains(key)) {
                    throw new IllegalArgumentException("per-draw RT binding has no captured source mapping: " + key);
                }
            }
        }

        private static void require(BindingLayout layout, BindingKey key, BindingType... types) {
            BindingLayoutEntry entry = layout.require(key);
            if (entry.arrayCount() != 1 || java.util.Arrays.stream(types).noneMatch(entry.type()::equals)) {
                throw new IllegalArgumentException("invalid reserved RT binding: " + key);
            }
        }

        private static void requireCaptured(BindingLayout layout, BindingKey key, boolean perDraw,
                BindingType... types) {
            BindingLayoutEntry entry = layout.require(key);
            if ((!perDraw && entry.arrayCount() != 1) || java.util.Arrays.stream(types).noneMatch(entry.type()::equals)) {
                throw new IllegalArgumentException("invalid captured RT binding: " + key);
            }
        }

        private static void requireTextureMapping(BindingLayout layout, TextureBinding binding,
                Set<BindingKey> perDrawBindings) {
            BindingLayoutEntry texture = layout.require(binding.texture());
            if ((!perDrawBindings.contains(binding.texture()) && texture.arrayCount() != 1)
                    || (texture.type() != BindingType.SAMPLED_TEXTURE
                    && texture.type() != BindingType.READ_ONLY_STORAGE_TEXTURE
                    && texture.type() != BindingType.READ_WRITE_STORAGE_TEXTURE
                    && texture.type() != BindingType.COMBINED_IMAGE_SAMPLER)) {
                throw new IllegalArgumentException("invalid RT texture binding: " + binding.texture());
            }
            binding.sampler().ifPresent(key -> requireCaptured(layout, key, perDrawBindings.contains(key),
                    BindingType.SAMPLER, BindingType.COMPARISON_SAMPLER));
            if (texture.type() == BindingType.COMBINED_IMAGE_SAMPLER && binding.sampler().isPresent()) {
                throw new IllegalArgumentException("combined image sampler must not have a separate sampler binding");
            }
            if (texture.type() == BindingType.SAMPLED_TEXTURE && binding.sampler().isEmpty()) {
                throw new IllegalArgumentException("sampled texture requires an explicit sampler binding");
            }
        }

        private static void requireGeometryMapping(BindingLayout layout, GeometryBinding binding,
                BindingKey output, BindingKey tlas, Map<String, BindingKey> buffers,
                Map<String, TextureBinding> textures, Set<BindingKey> perDrawBindings) {
            BindingKey vertex = binding.vertexBuffer();
            BindingKey index = binding.indexBuffer();
            BindingKey metadata = binding.metadataBuffer();
            if (vertex.equals(index) || vertex.equals(metadata) || index.equals(metadata)
                    || vertex.equals(output) || vertex.equals(tlas)
                    || index.equals(output) || index.equals(tlas)
                    || metadata.equals(output) || metadata.equals(tlas)) {
                throw new IllegalArgumentException("geometry bindings collide with one another or a reserved RT binding");
            }
            if (buffers.containsValue(vertex) || buffers.containsValue(index) || buffers.containsValue(metadata)
                    || textures.values().stream().anyMatch(value -> {
                        if (value.texture().equals(vertex) || value.texture().equals(index)
                                || value.texture().equals(metadata)) return true;
                        return value.sampler().map(sampler -> sampler.equals(vertex) || sampler.equals(index)
                                || sampler.equals(metadata)).orElse(false);
                    })) {
                throw new IllegalArgumentException("geometry binding is also mapped as captured shader input");
            }
            if (perDrawBindings.contains(vertex) || perDrawBindings.contains(index)
                    || perDrawBindings.contains(metadata)) {
                throw new IllegalArgumentException("geometry bindings are not generic captured descriptor arrays");
            }
            requireGeometryBuffer(layout, vertex, true);
            requireGeometryBuffer(layout, index, true);
            requireGeometryBuffer(layout, metadata, false);
        }

        private static void requireGeometryBuffer(BindingLayout layout, BindingKey key, boolean arrayAllowed) {
            BindingLayoutEntry entry = layout.require(key);
            if (entry.type() != BindingType.READ_ONLY_STORAGE_BUFFER
                    || (!arrayAllowed && entry.arrayCount() != 1) || entry.arrayCount() < 1
                    || !entry.visibleStages().contains(ShaderStage.RAY_CLOSEST_HIT)) {
                throw new IllegalArgumentException("geometry binding must be a read-only storage buffer: " + key);
            }
        }

        private static void requireName(String name) {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("RT binding name is blank");
        }

        /** Explicit texture/sampler association retained from the provider's reflected ABI. */
        record TextureBinding(BindingKey texture, Optional<BindingKey> sampler) {
            TextureBinding {
                texture = Objects.requireNonNull(texture, "texture");
                sampler = Objects.requireNonNull(sampler, "sampler");
            }

            public TextureBinding(BindingKey texture) {
                this(texture, Optional.empty());
            }
        }

        /** Compatibility constructor for providers that only expose a position and reserved bindings. */
        public ResolvedPipeline(RayTracingPipelineState pipeline, BindingLayout layout,
                BindingKey outputBinding, BindingKey accelerationStructureBinding,
                RayTracingGeometryMapper.PositionBinding positionBinding,
                Map<String, BindingKey> bufferBindings,
                Map<String, TextureBinding> textureBindings) {
            this(pipeline, layout, outputBinding, accelerationStructureBinding, positionBinding,
                    bufferBindings, textureBindings, Set.of(), Optional.empty(), 0);
        }

        /** Compatibility constructor for providers without the explicit geometry ABI. */
        public ResolvedPipeline(RayTracingPipelineState pipeline, BindingLayout layout,
                BindingKey outputBinding, BindingKey accelerationStructureBinding,
                RayTracingGeometryMapper.PositionBinding positionBinding,
                Map<String, BindingKey> bufferBindings,
                Map<String, TextureBinding> textureBindings,
                Set<BindingKey> perDrawBindings) {
            this(pipeline, layout, outputBinding, accelerationStructureBinding, positionBinding,
                    bufferBindings, textureBindings, perDrawBindings, Optional.empty(), 0);
        }

        /** Compatibility constructor for providers that only expose a position and reserved bindings. */
        public ResolvedPipeline(RayTracingPipelineState pipeline, BindingLayout layout,
                BindingKey outputBinding, BindingKey accelerationStructureBinding,
                RayTracingGeometryMapper.PositionBinding positionBinding) {
            this(pipeline, layout, outputBinding, accelerationStructureBinding, positionBinding,
                    Map.of(), Map.of(), Set.of(), Optional.empty(), 0);
        }

        /** Provider constructor for a complete generic vertex/index/metadata RT ABI. */
        public ResolvedPipeline(RayTracingPipelineState pipeline, BindingLayout layout,
                BindingKey outputBinding, BindingKey accelerationStructureBinding,
                RayTracingGeometryMapper.PositionBinding positionBinding,
                Map<String, BindingKey> bufferBindings,
                Map<String, TextureBinding> textureBindings,
                Set<BindingKey> perDrawBindings, GeometryBinding geometryBinding) {
            this(pipeline, layout, outputBinding, accelerationStructureBinding, positionBinding,
                    bufferBindings, textureBindings, perDrawBindings, Optional.of(geometryBinding), 0);
        }

        /** Provider constructor selecting one hit group in a shared RT pipeline. */
        public ResolvedPipeline(RayTracingPipelineState pipeline, BindingLayout layout,
                BindingKey outputBinding, BindingKey accelerationStructureBinding,
                RayTracingGeometryMapper.PositionBinding positionBinding,
                Map<String, BindingKey> bufferBindings,
                Map<String, TextureBinding> textureBindings,
                Set<BindingKey> perDrawBindings, GeometryBinding geometryBinding,
                int shaderBindingTableRecordOffset) {
            this(pipeline, layout, outputBinding, accelerationStructureBinding, positionBinding,
                    bufferBindings, textureBindings, perDrawBindings, Optional.of(geometryBinding),
                    shaderBindingTableRecordOffset);
        }

        /** Explicit binding triplet consumed by the closest-hit shader. */
        public record GeometryBinding(BindingKey vertexBuffer, BindingKey indexBuffer, BindingKey metadataBuffer) {
            public GeometryBinding {
                vertexBuffer = Objects.requireNonNull(vertexBuffer, "vertexBuffer");
                indexBuffer = Objects.requireNonNull(indexBuffer, "indexBuffer");
                metadataBuffer = Objects.requireNonNull(metadataBuffer, "metadataBuffer");
            }
        }
    }
}
