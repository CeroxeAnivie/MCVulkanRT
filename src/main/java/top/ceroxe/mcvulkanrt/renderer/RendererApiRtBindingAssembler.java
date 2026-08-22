package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.ByteRange;

/**
 * Converts one captured draw's explicit resource names into reflected RT binding values.
 *
 * <p>The helper never picks a binding by ordinal or object identity.  A provider must supply the
 * name-to-key map from its SPIR-V reflection.  Combining several draws is allowed only when the
 * resulting values are equal; differing per-draw values must be represented by an explicit
 * provider-owned material/instance buffer instead of silently selecting the last draw.</p>
 */
public final class RendererApiRtBindingAssembler {
    private RendererApiRtBindingAssembler() {
    }

    public static Map<BindingKey, List<BindingSet.Value>> fromDraw(
            SemanticWorldFrame.Draw draw,
            RendererApiRtShaderProvider.ResolvedPipeline pipeline,
            RendererApiResourceTable resources) {
        Objects.requireNonNull(draw, "draw");
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(resources, "resources");
        BindingLayout layout = pipeline.layout();
        HashMap<BindingKey, List<BindingSet.Value>> result = new HashMap<>();
        for (SemanticWorldFrame.UniformBinding uniform : draw.uniforms()) {
            BindingKey key = pipeline.bufferBindings().get(uniform.name());
            // A shader pack's reflected map is its explicit consumption set.  The built-in
            // generic geometry pack intentionally consumes no raster uniform bytes; retaining
            // those facts in G2 is still required, but forcing them into an unrelated RT ABI
            // would reject an otherwise exact frame.  Packs that need a uniform must declare it
            // and therefore still receive strict type/range validation below.
            if (key == null) continue;
            BindingLayoutEntry declaration = layout.require(key);
            if (declaration.arrayCount() > 1 && uniform.arrayElement() < 0) {
                throw new IllegalArgumentException("captured uniform has no explicit descriptor-array element: "
                        + uniform.name());
            }
            if ((!pipeline.perDrawBindings().contains(key) && declaration.arrayCount() != 1)
                    || (declaration.type() != BindingType.UNIFORM_BUFFER
                    && declaration.type() != BindingType.READ_ONLY_STORAGE_BUFFER
                    && declaration.type() != BindingType.READ_WRITE_STORAGE_BUFFER)) {
                throw new IllegalArgumentException("captured uniform maps to a non-buffer binding: " + uniform.name());
            }
            var buffer = resources.buffer(uniform.resource());
            ByteRange range = new ByteRange(uniform.offset(), uniform.length());
            buffer.requireContained(range);
            put(result, key, new BindingSet.BufferValue(buffer, range, declaration.type()));
        }
        for (SemanticWorldFrame.TextureBinding texture : draw.textures()) {
            RendererApiRtShaderProvider.ResolvedPipeline.TextureBinding mapping =
                    pipeline.textureBindings().get(texture.name());
            // See the uniform rule above: absence from the reflected RT consumption set means
            // this pack does not read the captured raster texture.  No source fact is discarded
            // from G2; it is simply not fabricated into an RT descriptor.
            if (mapping == null) continue;
            BindingLayoutEntry declaration = layout.require(mapping.texture());
            if (declaration.arrayCount() > 1 && texture.arrayElement() < 0) {
                throw new IllegalArgumentException("captured texture has no explicit descriptor-array element: "
                        + texture.name());
            }
            if (!pipeline.perDrawBindings().contains(mapping.texture()) && declaration.arrayCount() != 1) {
                throw new IllegalArgumentException("captured texture targets an undeclared RT descriptor array: "
                        + texture.name());
            }
            var view = resources.textureView(texture.textureView());
            BindingSet.Value value;
            if (declaration.type() == BindingType.COMBINED_IMAGE_SAMPLER) {
                value = new BindingSet.CombinedImageSamplerValue(view, resources.sampler(texture.sampler()));
            } else {
                value = new BindingSet.TextureValue(view, declaration.type());
                if (declaration.type() == BindingType.SAMPLED_TEXTURE) {
                    BindingKey samplerKey = mapping.sampler().orElseThrow(
                            () -> new IllegalArgumentException("texture mapping has no sampler: " + texture.name()));
                    BindingLayoutEntry sampler = layout.require(samplerKey);
                    if (!pipeline.perDrawBindings().contains(samplerKey) && sampler.arrayCount() != 1) {
                        throw new IllegalArgumentException("captured sampler targets an undeclared RT descriptor array: "
                                + texture.name());
                    }
                    BindingSet.Value samplerValue = new BindingSet.SamplerValue(resources.sampler(texture.sampler()),
                            sampler.type());
                    put(result, samplerKey, samplerValue);
                }
            }
            put(result, mapping.texture(), value);
        }
        return Map.copyOf(result);
    }

    /** Merges per-draw values only when they are exactly equal. */
    public static Map<BindingKey, List<BindingSet.Value>> mergeExact(
            Map<BindingKey, List<BindingSet.Value>> first,
            Map<BindingKey, List<BindingSet.Value>> second) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        HashMap<BindingKey, List<BindingSet.Value>> merged = new HashMap<>(first);
        for (Map.Entry<BindingKey, List<BindingSet.Value>> entry : second.entrySet()) {
            List<BindingSet.Value> previous = merged.putIfAbsent(entry.getKey(), entry.getValue());
            if (previous != null && !previous.equals(entry.getValue())) {
                throw new IllegalArgumentException("per-draw RT binding differs; materialize it explicitly: "
                        + entry.getKey());
            }
        }
        return Map.copyOf(merged);
    }

    /**
     * Builds the one complete RT binding set for a captured frame.
     *
     * <p>Scalar bindings retain the strict equality rule used by {@link #mergeExact}. A binding
     * is indexed by instance only when the shader pack explicitly declares it in
     * {@link RendererApiRtShaderProvider.ResolvedPipeline#perDrawBindings()}. In that case each
     * captured draw writes the descriptor slot selected by its exact RT {@code customIndex};
     * unused descriptor elements are filled from an already valid element and are outside the
     * declared instance-index domain. This prevents a texture or uniform from being selected by
     * host object identity, draw ordering, or a Minecraft content category.</p>
     */
    public static Map<BindingKey, List<BindingSet.Value>> assembleFrame(
            List<SemanticWorldFrame.Draw> draws,
            List<RendererApiRtFrameAssembler.DrawInput> drawInputs,
            List<RendererApiRtShaderProvider.ResolvedPipeline> pipelines,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> fixed,
            RendererApiResourceTable resources) {
        return assembleFrame(draws, drawInputs, pipelines, List.of(), fixed, resources);
    }

    /**
     * Builds bindings and the explicit geometry descriptor arrays for one captured frame.
     * Geometry is supplied as the already mapped BLAS input so the binding path cannot resolve a
     * second, potentially different resource range or content version.
     */
    public static Map<BindingKey, List<BindingSet.Value>> assembleFrame(
            List<SemanticWorldFrame.Draw> draws,
            List<RendererApiRtFrameAssembler.DrawInput> drawInputs,
            List<RendererApiRtShaderProvider.ResolvedPipeline> pipelines,
            List<RayTracingGeometryMapper.MappedGeometry> geometries,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> fixed,
            RendererApiResourceTable resources) {
        Objects.requireNonNull(draws, "draws");
        Objects.requireNonNull(drawInputs, "drawInputs");
        Objects.requireNonNull(pipelines, "pipelines");
        Objects.requireNonNull(geometries, "geometries");
        Objects.requireNonNull(fixed, "fixed bindings");
        Objects.requireNonNull(resources, "resources");
        if (draws.isEmpty() || draws.size() != drawInputs.size() || draws.size() != pipelines.size()
                || (!geometries.isEmpty() && geometries.size() != draws.size())) {
            throw new IllegalArgumentException("frame draw, input, and shader-pipeline counts must match and be nonzero");
        }

        RendererApiRtShaderProvider.ResolvedPipeline first = pipelines.getFirst();
        BindingLayout layout = first.layout();
        BindingKey output = first.outputBinding();
        BindingKey tlas = first.accelerationStructureBinding();
        HashSet<BindingKey> indexedBindings = new HashSet<>();
        Set<RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding> geometryAbis = new HashSet<>();
        for (RendererApiRtShaderProvider.ResolvedPipeline pipeline : pipelines) {
            Objects.requireNonNull(pipeline, "resolved pipeline");
            if (!layout.entries().equals(pipeline.layout().entries())
                    || !output.equals(pipeline.outputBinding())
                    || !tlas.equals(pipeline.accelerationStructureBinding())) {
                throw new IllegalArgumentException("frame shader-pack entries do not share one RT binding ABI");
            }
            indexedBindings.addAll(pipeline.perDrawBindings());
            pipeline.geometryBinding().ifPresent(binding -> {
                geometryAbis.add(binding);
                BindingLayoutEntry vertex = layout.require(binding.vertexBuffer());
                BindingLayoutEntry index = layout.require(binding.indexBuffer());
                if (vertex.arrayCount() > 1) indexedBindings.add(binding.vertexBuffer());
                if (index.arrayCount() > 1) indexedBindings.add(binding.indexBuffer());
            });
        }
        if (geometryAbis.size() > 1) throw new IllegalArgumentException("frame geometry ABI differs between draws");
        if (!geometryAbis.isEmpty() != !geometries.isEmpty()) {
            throw new IllegalArgumentException("geometry shader ABI and mapped geometry must be supplied together");
        }
        // Only vertex/index descriptors are assembled from captured draws. The metadata buffer
        // is provider-owned and is intentionally supplied through the fixed binding map.
        Set<BindingKey> geometryKeys = new HashSet<>();
        if (!geometryAbis.isEmpty()) {
            RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding geometry = geometryAbis.iterator().next();
            if (layout.require(geometry.vertexBuffer()).arrayCount() > 1) geometryKeys.add(geometry.vertexBuffer());
            if (layout.require(geometry.indexBuffer()).arrayCount() > 1) geometryKeys.add(geometry.indexBuffer());
        }

        HashMap<BindingKey, List<BindingSet.Value>> result = copyFixed(layout, output, tlas, geometryKeys, fixed);
        // A captured frame whose RT ABI has no per-draw descriptors is structurally static.  Do
        // not walk every draw and allocate one temporary map per draw merely to rediscover that
        // the provider-owned fixed set is unchanged.  The reflected layout and fixed values are
        // still validated in full, so this is a proof-preserving fast path, not a missing-binding
        // fallback.
        boolean frameIndependent = indexedBindings.isEmpty();
        for (RendererApiRtShaderProvider.ResolvedPipeline pipeline : pipelines) {
            if (!pipeline.bufferBindings().isEmpty() || !pipeline.textureBindings().isEmpty()
                    || !pipeline.perDrawBindings().isEmpty()) {
                frameIndependent = false;
                break;
            }
        }
        if (frameIndependent) {
            for (BindingLayoutEntry declaration : layout.entries()) {
                BindingKey key = declaration.key();
                if (key.equals(output) || key.equals(tlas)) continue;
                List<BindingSet.Value> values = result.get(key);
                if (values == null || values.size() != declaration.arrayCount()) {
                    throw new IllegalArgumentException("RT fixed binding is incomplete: " + key);
                }
            }
            return Map.copyOf(result);
        }

        HashMap<BindingKey, Map<Integer, BindingSet.Value>> indexed = new HashMap<>();
        for (int index = 0; index < draws.size(); ++index) {
            Map<BindingKey, List<BindingSet.Value>> draw = fromDraw(draws.get(index), pipelines.get(index), resources);
            int customIndex = drawInputs.get(index).customIndex();
            for (Map.Entry<BindingKey, List<BindingSet.Value>> entry : draw.entrySet()) {
                BindingKey key = entry.getKey();
                if (key.equals(output) || key.equals(tlas)) {
                    throw new IllegalArgumentException("captured draw attempts to supply a reserved RT binding: " + key);
                }
                BindingLayoutEntry declaration = layout.require(key);
                List<BindingSet.Value> values = entry.getValue();
                if (values.size() != 1) {
                    throw new IllegalArgumentException("captured draw binding must describe exactly one source value: " + key);
                }
                BindingSet.Value value = values.getFirst();
                if (value.type() != declaration.type()) {
                    throw new IllegalArgumentException("captured draw binding type differs from RT ABI: " + key);
                }
                if (indexedBindings.contains(key)) {
                    int arrayIndex = explicitArrayElement(draws.get(index), pipelines.get(index), key);
                    if (arrayIndex < 0 || arrayIndex >= declaration.arrayCount()) {
                        throw new IllegalArgumentException("RT customIndex exceeds declared descriptor array: " + key);
                    }
                    Map<Integer, BindingSet.Value> slots = indexed.computeIfAbsent(key, ignored -> new HashMap<>());
                    BindingSet.Value previous = slots.putIfAbsent(arrayIndex, value);
                    if (previous != null && !previous.equals(value)) {
                        throw new IllegalArgumentException("two draws require different descriptor values at one explicit array element: "
                                + key + "[" + arrayIndex + "]");
                    }
                    continue;
                }
                if (declaration.arrayCount() != 1) {
                    throw new IllegalArgumentException("captured descriptor array is not explicitly declared per-draw: " + key);
                }
                List<BindingSet.Value> previous = result.putIfAbsent(key, List.of(value));
                if (previous != null && !previous.equals(List.of(value))) {
                    throw new IllegalArgumentException("per-draw RT binding differs; shader pack must declare an indexed ABI: "
                            + key);
                }
            }
            if (!geometryAbis.isEmpty()) {
                RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding geometryAbi =
                        geometryAbis.iterator().next();
                if (layout.require(geometryAbi.vertexBuffer()).arrayCount() > 1) {
                    addGeometryBinding(result, indexed, layout, geometryAbi.vertexBuffer(),
                            geometries.get(index).shaderGeometry().vertices(), drawInputs.get(index).customIndex(),
                            indexedBindings);
                }
                if (layout.require(geometryAbi.indexBuffer()).arrayCount() > 1) {
                    var indexSlice = geometries.get(index).geometry().indices().orElse(null);
                    addGeometryBinding(result, indexed, layout, geometryAbi.indexBuffer(),
                            indexSlice == null ? geometries.get(index).shaderGeometry().vertices() : indexSlice,
                            drawInputs.get(index).customIndex(), indexedBindings);
                }
            }
        }

        for (BindingLayoutEntry declaration : layout.entries()) {
            BindingKey key = declaration.key();
            if (key.equals(output) || key.equals(tlas)) continue;
            if (!indexedBindings.contains(key)) {
                List<BindingSet.Value> values = result.get(key);
                if (values == null) throw new IllegalArgumentException("RT binding is not supplied: " + key);
                if (values.size() != declaration.arrayCount()) {
                    throw new IllegalArgumentException("RT fixed binding array differs from its declared size: " + key);
                }
                continue;
            }
            ArrayList<BindingSet.Value> values = initialArray(result.remove(key), declaration);
            Map<Integer, BindingSet.Value> slots = indexed.get(key);
            if (slots != null) slots.forEach((slot, value) -> values.set(slot, value));
            BindingSet.Value fallback = values.stream().filter(Objects::nonNull).findFirst().orElseThrow(() ->
                    new IllegalArgumentException("per-draw RT binding has no captured descriptor value: " + key));
            for (int slot = 0; slot < values.size(); ++slot) {
                if (values.get(slot) == null) values.set(slot, fallback);
            }
            result.put(key, List.copyOf(values));
        }
        return Map.copyOf(result);
    }

    private static HashMap<BindingKey, List<BindingSet.Value>> copyFixed(BindingLayout layout,
            BindingKey output, BindingKey tlas, Set<BindingKey> geometryKeys,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> fixed) {
        HashMap<BindingKey, List<BindingSet.Value>> result = new HashMap<>();
        for (Map.Entry<BindingKey, ? extends List<? extends BindingSet.Value>> entry : fixed.entrySet()) {
            BindingKey key = Objects.requireNonNull(entry.getKey(), "fixed binding key");
            if (key.equals(output) || key.equals(tlas) || geometryKeys.contains(key)) {
                throw new IllegalArgumentException("fixed bindings cannot replace RT output or TLAS: " + key);
            }
            BindingLayoutEntry declaration = layout.require(key);
            List<? extends BindingSet.Value> source = Objects.requireNonNull(entry.getValue(), "fixed binding values");
            if (source.size() != declaration.arrayCount()) {
                throw new IllegalArgumentException("fixed binding array differs from its declared size: " + key);
            }
            ArrayList<BindingSet.Value> copied = new ArrayList<>(source.size());
            for (BindingSet.Value value : source) {
                BindingSet.Value checked = Objects.requireNonNull(value, "fixed binding value");
                if (checked.type() != declaration.type()) {
                    throw new IllegalArgumentException("fixed binding type differs from RT ABI: " + key);
                }
                copied.add(checked);
            }
            result.put(key, List.copyOf(copied));
        }
        return result;
    }

    private static int explicitArrayElement(SemanticWorldFrame.Draw draw,
            RendererApiRtShaderProvider.ResolvedPipeline pipeline, BindingKey key) {
        for (SemanticWorldFrame.UniformBinding value : draw.uniforms()) {
            if (key.equals(pipeline.bufferBindings().get(value.name()))) return value.arrayElement();
        }
        for (SemanticWorldFrame.TextureBinding value : draw.textures()) {
            RendererApiRtShaderProvider.ResolvedPipeline.TextureBinding mapping =
                    pipeline.textureBindings().get(value.name());
            if (mapping != null && key.equals(mapping.texture())) return value.arrayElement();
        }
        return -1;
    }

    private static void addGeometryBinding(HashMap<BindingKey, List<BindingSet.Value>> result,
            HashMap<BindingKey, Map<Integer, BindingSet.Value>> indexed, BindingLayout layout,
            BindingKey key, top.ceroxe.rt.renderer.api.ResourceSlice.BufferSlice slice, int customIndex,
            Set<BindingKey> indexedBindings) {
        BindingLayoutEntry declaration = layout.require(key);
        if (declaration.type() != BindingType.READ_ONLY_STORAGE_BUFFER) {
            throw new IllegalArgumentException("geometry binding is not a read-only storage buffer: " + key);
        }
        BindingSet.Value value = new BindingSet.BufferValue(slice.resource(), slice.range(), declaration.type());
        if (indexedBindings.contains(key)) {
            if (customIndex < 0 || customIndex >= declaration.arrayCount()) {
                throw new IllegalArgumentException("geometry custom index exceeds descriptor capacity: " + key);
            }
            Map<Integer, BindingSet.Value> slots = indexed.computeIfAbsent(key, ignored -> new HashMap<>());
            BindingSet.Value previous = slots.putIfAbsent(customIndex, value);
            if (previous != null && !previous.equals(value)) {
                throw new IllegalArgumentException("one geometry custom index maps to different buffer ranges: " + key);
            }
            return;
        }
        if (declaration.arrayCount() != 1) {
            throw new IllegalArgumentException("geometry descriptor array is not indexed by customIndex: " + key);
        }
        List<BindingSet.Value> previous = result.putIfAbsent(key, List.of(value));
        if (previous != null && !previous.equals(List.of(value))) {
            throw new IllegalArgumentException("scalar geometry binding differs between captured draws: " + key);
        }
    }

    private static ArrayList<BindingSet.Value> initialArray(List<BindingSet.Value> fixed,
            BindingLayoutEntry declaration) {
        ArrayList<BindingSet.Value> values = new ArrayList<>(declaration.arrayCount());
        if (fixed == null) {
            for (int index = 0; index < declaration.arrayCount(); ++index) values.add(null);
            return values;
        }
        if (fixed.size() != declaration.arrayCount()) {
            throw new IllegalArgumentException("fixed per-draw binding array differs from its declared size: "
                    + declaration.key());
        }
        values.addAll(fixed);
        return values;
    }

    private static void put(Map<BindingKey, List<BindingSet.Value>> values, BindingKey key,
            BindingSet.Value value) {
        List<BindingSet.Value> previous = values.putIfAbsent(key, List.of(value));
        if (previous != null && !previous.equals(List.of(value))) {
            throw new IllegalArgumentException("captured draw maps two values to one RT binding: " + key);
        }
    }
}
