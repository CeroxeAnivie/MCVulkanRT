package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.NativeReadLease;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticAssetView;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticDeferredUniform;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventType;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticMultiDrawPayload;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnedRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnedRangeSet;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineBindingFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderInterface;
import top.ceroxe.mcvulkanrt.semantic.SemanticStageInterfaceFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDescription;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureInput;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexAttribute;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;

/**
 * Converts one sealed G2 package into the old G3 value vocabulary at one boundary.
 *
 * <p>This is deliberately a projection, not a second capture path: every value is read from the
 * package replay callback and every payload read is checked against a package-owned lease. No
 * Minecraft object, command encoder, window pixel, or mutable G1 object enters this class.</p>
 */
final class RendererApiPackageProjection {
    private RendererApiPackageProjection() {
    }

    static Result project(SemanticFramePackage source) {
        return project(source, null);
    }

    /**
     * Extracts only resource declarations from an incremental package. This metadata pass never
     * admits draws or publishes GPU handles; it lets a later complete package refer to a resource
     * created in an earlier startup interval without weakening projection validation.
     */
    static Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> resourceFacts(SemanticFramePackage source) {
        Objects.requireNonNull(source, "source");
        Map<SemanticResourceId, SemanticResourceDescriptor> descriptors = new LinkedHashMap<>();
        Map<SemanticResourceId, Long> generations = new HashMap<>();
        try {
            source.replay((type, a, b, c, d, e, f, g, ref0, ref1) -> {
                switch (type) {
                    case BUFFER_CREATE -> descriptors.put(Projector.id(a), new SemanticResourceDescriptor.Buffer(b, c));
                    case TEXTURE_CREATE -> {
                        if (!(ref0 instanceof SemanticTextureDescription value) || !value.complete()) {
                            throw new IllegalArgumentException("texture descriptor is incomplete");
                        }
                        SemanticFormat format = SemanticFormat.valueOf(value.format());
                        descriptors.put(Projector.id(a), new SemanticResourceDescriptor.Texture(value.usage(), format,
                                value.width(), value.height(), value.depthOrLayers(), value.mipLevels(), false,
                                top.ceroxe.mcvulkanrt.semantic.SemanticTextureDimension.TEXTURE_2D, 1,
                                value.sampleCount()));
                    }
                    case TEXTURE_VIEW_CREATE -> {
                        SemanticResourceDescriptor parent = descriptors.get(Projector.id(b));
                        if (!(parent instanceof SemanticResourceDescriptor.Texture texture)) {
                            throw new IllegalArgumentException("texture view parent is unavailable");
                        }
                        SemanticTextureDescription value = ref0 instanceof SemanticTextureDescription dsc ? dsc : null;
                        int layers = value == null ? texture.layers() : value.depthOrLayers();
                        descriptors.put(Projector.id(a), new SemanticResourceDescriptor.TextureView(Projector.id(b), Projector.nonNegativeInt(c, "base mip"),
                                Projector.positiveInt(d, "mip count"), 0, layers,
                                top.ceroxe.mcvulkanrt.semantic.SemanticTextureViewDimension.TEXTURE_2D,
                                switch (texture.format().aspect()) {
                                    case COLOR -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.COLOR;
                                    case DEPTH -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.DEPTH;
                                    case STENCIL -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.STENCIL;
                                    case DEPTH_STENCIL -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.DEPTH;
                                }));
                    }
                    case SAMPLER_CREATE -> {
                        if (!(ref0 instanceof String text)) throw new IllegalArgumentException("sampler facts are absent");
                        String[] fields = text.split("/", -1);
                        if (fields.length != 4) throw new IllegalArgumentException("sampler facts are malformed");
                        descriptors.put(Projector.id(a), new SemanticResourceDescriptor.Sampler(
                                Projector.enumValue(SemanticResourceDescriptor.AddressMode.class, fields[0]),
                                Projector.enumValue(SemanticResourceDescriptor.AddressMode.class, fields[1]),
                                Projector.enumValue(SemanticResourceDescriptor.FilterMode.class, fields[2]),
                                Projector.enumValue(SemanticResourceDescriptor.FilterMode.class, fields[3]),
                                Projector.positiveInt(b, "anisotropy"), java.util.OptionalDouble.empty()));
                    }
                    case RESOURCE_GENERATION -> generations.put(Projector.id(a), b);
                    default -> { }
                }
            });
        } catch (RuntimeException invalidMetadata) {
            return Map.of();
        }
        Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> result = new LinkedHashMap<>();
        for (Map.Entry<SemanticResourceId, SemanticResourceDescriptor> entry : descriptors.entrySet()) {
            result.put(entry.getKey(), new SemanticWorldFrame.ResourceFact(entry.getKey(), entry.getValue(),
                    generations.getOrDefault(entry.getKey(), 0L)));
        }
        return Map.copyOf(result);
    }

    static Result project(SemanticFramePackage source, RendererApiResourceTable persistentResources) {
        Objects.requireNonNull(source, "source");
        Projector projector = new Projector(source, persistentResources);
        source.replay(projector::accept);
        return projector.finish();
    }

    record Result(SemanticWorldFrame frame, SemanticAssetView assets, List<String> warnings,
            Set<SemanticResourceId> closedResources, Optional<SemanticResourceId> presentedTextureView) {
        Result {
            Objects.requireNonNull(frame, "frame");
            Objects.requireNonNull(assets, "assets");
            warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
            closedResources = Set.copyOf(Objects.requireNonNull(closedResources, "closedResources"));
            presentedTextureView = Objects.requireNonNull(presentedTextureView, "presentedTextureView");
        }
    }

    private static final class Projector {
        private final SemanticFramePackage source;
        private final Map<SemanticResourceId, SemanticResourceDescriptor> descriptors = new LinkedHashMap<>();
        private final Map<SemanticResourceId, Long> generations = new HashMap<>();
        private final Map<Long, PassState> passes = new HashMap<>();
        private final List<SemanticWorldFrame.Draw> draws = new ArrayList<>();
        private final Set<RangeLease> owned = new LinkedHashSet<>();
        private final List<String> warnings = new ArrayList<>();
        private final Set<SemanticResourceId> closedResources = new HashSet<>();
        private SemanticViewState view;
        private long width;
        private long height;
        private long presentCount;
        private SemanticResourceId presentedTextureView;
        private String failure;
        private long vertexBindEvents;
        private long drawEvents;
        private long lastVertexBindPass;
        private long lastDrawPass;

        private Projector(SemanticFramePackage source, RendererApiResourceTable persistentResources) {
            this.source = source;
            if (persistentResources != null) {
                for (SemanticWorldFrame.ResourceFact fact : persistentResources.semanticSnapshots().values()) {
                    descriptors.put(fact.id(), fact.descriptor());
                    generations.put(fact.id(), fact.contentVersion());
                }
            }
        }

        private void accept(SemanticEventType type, long a, long b, long c, long d, long e, long f, long g,
                Object ref0, Object ref1) {
            if (failure != null) return;
            try {
                switch (type) {
                    case BUFFER_CREATE -> bufferCreate(a, b, c, ref0);
                    case TEXTURE_CREATE -> textureCreate(a, ref0);
                    case TEXTURE_VIEW_CREATE -> textureViewCreate(a, b, c, d, ref0);
                    case SAMPLER_CREATE -> samplerCreate(a, ref0, b);
                    case RESOURCE_GENERATION -> generations.put(id(a), b);
                    case RESOURCE_CLOSE -> closeResource(a);
                    case RENDER_PASS_BEGIN -> beginPass(a, ref0);
                    case RENDER_PASS_END -> { }
                    case PIPELINE_BIND -> {
                        if (!(ref1 instanceof SemanticPipelineBindingFacts binding) || !binding.complete()) {
                            throw new IllegalArgumentException("pipeline ABI is absent");
                        }
                        PassState state = pass(a);
                        if (!(ref0 instanceof Long requiredMask) || requiredMask < 0L) {
                            throw new IllegalArgumentException("pipeline vertex-input mask is absent");
                        }
                        state.pipeline = binding;
                        state.requiredVertexMask = requiredMask;
                    }
                    case VERTEX_BIND -> vertexBind(a, b, c, d, e, f, g, ref0, ref1);
                    case INDEX_BIND -> indexBind(a, b, c, e, f, ref0);
                    case UNIFORM_BIND -> uniformBind(a, ref0, ref1);
                    case DYNAMIC_UNIFORM -> dynamicUniform(a, e, f, g, ref0, ref1);
                    case TEXTURE_BIND -> textureBind(a, b, c, ref0, ref1);
                    case SCISSOR -> scissor(a, b, c, d, e, f, ref0);
                    case VIEWPORT -> {
                        nonNegativeInt(a, "viewport x");
                        nonNegativeInt(b, "viewport y");
                        positiveInt(c, "viewport width");
                        positiveInt(d, "viewport height");
                    }
                    case DIRECT_DRAW -> directDraw(a, (int)b, (int)c, (int)d, (int)e, (int)f, (int)g);
                    case MULTI_DRAW -> multiDraw(a, b, c, ref0);
                    case INDIRECT_DRAW -> indirectDraw(a, b, c, d, e, ref0);
                    case VIEW_MATRIX -> {
                        if (!(ref0 instanceof SemanticViewState state) || !state.complete()) fail("view facts are incomplete");
                        else view = state;
                    }
                    case PRESENT -> {
                        if (a <= 0L) throw new IllegalArgumentException("present texture view is absent");
                        presentedTextureView = id(a);
                        width = b;
                        height = c;
                        presentCount++;
                    }
                    default -> { }
                }
            } catch (RuntimeException error) {
                fail(type + " projection failed: " + String.valueOf(error.getMessage()));
            }
        }

        private void bufferCreate(long rawId, long usage, long size, Object payload) {
            SemanticResourceId id = id(rawId);
            if (size < 0L) throw new IllegalArgumentException("negative buffer size");
            if (usage < 0L) throw new IllegalArgumentException("negative buffer usage");
            descriptors.put(id, new SemanticResourceDescriptor.Buffer(usage, size));
            if (payload instanceof NativeReadLease lease && lease.readable() && lease.length() > 0L) {
                owned.add(new RangeLease(new SemanticContent(id, 0L, lease.length()), lease));
            }
        }

        private void textureCreate(long rawId, Object value) {
            if (!(value instanceof SemanticTextureDescription description) || !description.complete()) {
                throw new IllegalArgumentException("texture descriptor is incomplete");
            }
            SemanticFormat format = SemanticFormat.valueOf(description.format());
            SemanticTextureDescription d = description;
            descriptors.put(id(rawId), new SemanticResourceDescriptor.Texture(d.usage(), format, d.width(), d.height(),
                    d.depthOrLayers(), d.mipLevels(), false, top.ceroxe.mcvulkanrt.semantic.SemanticTextureDimension.TEXTURE_2D,
                    1, d.sampleCount()));
        }

        private void textureViewCreate(long viewId, long textureId, long baseMip, long mips, Object value) {
            SemanticResourceId texture = id(textureId);
            SemanticResourceDescriptor existing = descriptors.get(texture);
            if (!(existing instanceof SemanticResourceDescriptor.Texture sourceTexture)) {
                throw new IllegalArgumentException("texture view has no texture descriptor");
            }
            SemanticTextureDescription description = value instanceof SemanticTextureDescription d ? d : null;
            int layers = description == null ? sourceTexture.layers() : description.depthOrLayers();
            descriptors.put(id(viewId), new SemanticResourceDescriptor.TextureView(texture, nonNegativeInt(baseMip, "base mip"),
                    positiveInt(mips, "mip count"), 0, layers,
                    top.ceroxe.mcvulkanrt.semantic.SemanticTextureViewDimension.TEXTURE_2D,
                    switch (sourceTexture.format().aspect()) {
                        case COLOR -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.COLOR;
                        case DEPTH -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.DEPTH;
                        case STENCIL -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.STENCIL;
                        case DEPTH_STENCIL -> top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect.DEPTH;
                    }));
        }

        private void samplerCreate(long rawId, Object value, long anisotropy) {
            if (!(value instanceof String text)) throw new IllegalArgumentException("sampler facts are absent");
            String[] fields = text.split("/", -1);
            if (fields.length != 4) throw new IllegalArgumentException("sampler facts are malformed");
            descriptors.put(id(rawId), new SemanticResourceDescriptor.Sampler(
                    enumValue(SemanticResourceDescriptor.AddressMode.class, fields[0]),
                    enumValue(SemanticResourceDescriptor.AddressMode.class, fields[1]),
                    enumValue(SemanticResourceDescriptor.FilterMode.class, fields[2]),
                    enumValue(SemanticResourceDescriptor.FilterMode.class, fields[3]),
                    positiveInt(anisotropy, "anisotropy"), OptionalDouble.empty()));
        }

        private void beginPass(long rawId, Object value) {
            if (!(value instanceof top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassFacts facts) || !facts.complete()) {
                throw new IllegalArgumentException("render pass facts are incomplete");
            }
            passes.put(rawId, new PassState(rawId, facts));
        }

        private void vertexBind(long passId, long slot, long bufferId, long offset, long length, long generation,
                long packed, Object ref0, Object ref1) {
            vertexBindEvents++;
            lastVertexBindPass = passId;
            PassState state = pass(passId);
            if (bufferId == 0L) {
                state.vertices.remove((int)slot);
                return;
            }
            SemanticVertexBinding binding = ref1 instanceof SemanticVertexBinding b ? b
                    : ref0 instanceof SemanticVertexBinding b ? b : null;
            if (binding == null || !binding.complete()) throw new IllegalArgumentException("vertex ownership is absent");
            ensureBuffer(binding.declaredRange(), 32L);
            state.vertices.put((int)slot, binding);
            addOwnership(binding.ownership().segments());
        }

        private void indexBind(long passId, long bufferId, long indexType, long size, long generation, Object value) {
            PassState state = pass(passId);
            if (bufferId == 0L) {
                state.index = null;
                state.indexType = -1;
                return;
            }
            if (!(value instanceof SemanticOwnershipBinding binding) || !binding.complete()) {
                throw new IllegalArgumentException("index ownership is absent");
            }
            ensureBuffer(binding.declaredRange(), 64L);
            state.index = binding;
            state.indexType = nonNegativeInt(indexType, "index type");
            addOwnership(binding.snapshot().segments());
        }

        private void uniformBind(long passId, Object nameValue, Object value) {
            PassState state = pass(passId);
            if (!(nameValue instanceof String name) || name.isBlank()) throw new IllegalArgumentException("uniform name is absent");
            if (value == null) state.uniforms.remove(name);
            else {
                SemanticBufferRange range;
                if (value instanceof SemanticOwnershipBinding binding && binding.complete()) {
                    range = binding.declaredRange();
                    ensureBuffer(range, 128L);
                    addOwnership(binding.snapshot().segments());
                } else if (value instanceof SemanticOwnedRangeSet set && set.complete()
                        && set.coversDeclaredRange()) {
                    range = set.declaredRange();
                    ensureBuffer(range, 128L);
                    addOwnership(set.segments());
                } else if (value instanceof SemanticOwnedRange owned && owned.complete()) {
                    range = owned.range();
                    ensureBuffer(range, 128L);
                    addOwnership(new SemanticOwnedRange[] { owned });
                } else if (value instanceof SemanticDeferredUniform deferred) {
                    throw new IllegalArgumentException("G2 deferred uniform has no executable ownership binding: name="
                            + name + " buffer=" + deferred.bufferId());
                } else {
                    throw new IllegalArgumentException("G2 uniform ownership fact is unavailable: name=" + name
                            + " type=" + (value == null ? "null" : value.getClass().getName()));
                }
                state.uniforms.put(name, range);
            }
        }

        private void dynamicUniform(long passId, long bufferId, long offset, long generation,
                Object nameValue, Object value) {
            if ("NO_OP_UNIFORM".equals(value)) return;
            uniformBind(passId, nameValue, value);
        }

        private void textureBind(long passId, long textureId, long samplerId, Object nameValue, Object value) {
            PassState state = pass(passId);
            if (!(nameValue instanceof String name) || name.isBlank()) throw new IllegalArgumentException("texture name is absent");
            if (textureId == 0L && samplerId == 0L && value == null) {
                state.textures.remove(name);
                return;
            }
            if (!(value instanceof SemanticTextureInput input) || !input.complete()) {
                throw new IllegalArgumentException("texture ownership is absent");
            }
            state.textures.put(name, new SemanticWorldFrame.TextureBinding(name, id(textureId), id(samplerId), -1));
            for (NativeReadLease lease : input.leases()) if (lease != null && lease.readable()) {
                owned.add(new RangeLease(new SemanticContent(id(textureId), 0L, lease.length()), lease));
            }
        }

        private void scissor(long passId, long enabled, long x, long y, long w, long h, Object value) {
            if (!(value instanceof top.ceroxe.mcvulkanrt.semantic.SemanticScissorFacts facts) || !facts.complete()) {
                throw new IllegalArgumentException("scissor facts are incomplete");
            }
            pass(passId).scissor = facts;
        }

        private void directDraw(long passId, int baseVertex, int firstIndex, int count, int indexType,
                int instanceCount, int firstInstance) {
            addDraw(passId, baseVertex, firstIndex, count, indexType, instanceCount, firstInstance);
        }

        private void multiDraw(long passId, long count, long indexType, Object value) {
            if (!(value instanceof SemanticMultiDrawPayload payload)) throw new IllegalArgumentException("multi-draw payload is absent");
            int n = positiveInt(count, "multi-draw count");
            if (payload.counts().length != n) throw new IllegalArgumentException("multi-draw payload count differs");
            for (int i = 0; i < n; i++) addDraw(passId, payload.vertexOffsets()[i],
                    payload.firstIndexOffsets().length == 0 ? 0 : Math.toIntExact(payload.firstIndexOffsets()[i]),
                    payload.counts()[i], nonNegativeInt(indexType, "index type"), 1, 0);
        }

        private void indirectDraw(long passId, long commands, long offset, long count, long indexType, Object value) {
            if (!(value instanceof long[] decoded)) throw new IllegalArgumentException("indirect draw bytes are unavailable");
            int n = positiveInt(count, "indirect count");
            int stride = indexType >= 0L ? 5 : 4;
            if (decoded.length != n * stride) throw new IllegalArgumentException("indirect payload count differs");
            for (int i = 0; i < n; i++) {
                int base = i * stride;
                int drawCount = Math.toIntExact(decoded[base]);
                int first = Math.toIntExact(decoded[base + 1]);
                int instances = Math.toIntExact(decoded[base + 2]);
                int firstInstance = Math.toIntExact(decoded[base + 3]);
                int vertex = indexType >= 0L ? Math.toIntExact(decoded[base + 4]) : 0;
                addDraw(passId, vertex, first, drawCount, indexType >= 0L ? nonNegativeInt(indexType, "index type") : -1,
                        instances, firstInstance);
            }
        }

        private void addDraw(long passId, int baseVertex, int firstIndex, int count, int indexType,
                int instances, int firstInstance) {
            drawEvents++;
            lastDrawPass = passId;
            PassState state = pass(passId);
            if (state.pipeline == null) {
                throw new IllegalArgumentException("draw state is incomplete"
                        + " [pipeline=" + (state.pipeline != null)
                        + ", vertexSlots=" + state.vertices.keySet() + "]");
            }
            PipelineState pipeline = toPipeline(state.pipeline, state.vertices);
            long capturedMask = 0L;
            for (int slot : state.vertices.keySet()) capturedMask |= 1L << slot;
            if ((state.requiredVertexMask & ~capturedMask) != 0L) {
                throw new IllegalArgumentException("draw is missing one or more required vertex buffers"
                        + " [requiredMask=" + Long.toUnsignedString(state.requiredVertexMask, 16)
                        + ", capturedMask=" + Long.toUnsignedString(capturedMask, 16) + "]");
            }
            if (state.vertices.isEmpty() && state.requiredVertexMask != 0L) {
                SemanticPipelineFacts pipelineFacts = state.pipeline.pipeline();
                throw new IllegalArgumentException("draw has no captured vertex buffers; synthetic geometry is forbidden"
                        + " [pass=" + passId + ", passes=" + passes.keySet()
                        + ", vertexBindEvents=" + vertexBindEvents + ", lastVertexBindPass=" + lastVertexBindPass
                        + ", drawEvents=" + drawEvents + ", lastDrawPass=" + lastDrawPass
                        + ", topology=" + pipelineFacts.topology()
                        + ", vertexShader=" + pipelineFacts.vertexShader()
                        + ", fragmentShader=" + pipelineFacts.fragmentShader()
                        + ", colorAttachments=" + java.util.Arrays.toString(state.facts.colorAttachmentIds())
                        + ", depthAttachment=" + state.facts.depthAttachmentId() + "]");
            }
            List<SemanticWorldFrame.BufferBinding> vertices = new ArrayList<>();
            for (Map.Entry<Integer, SemanticVertexBinding> entry : state.vertices.entrySet()) {
                SemanticBufferRange range = entry.getValue().declaredRange();
                vertices.add(new SemanticWorldFrame.BufferBinding(entry.getKey(), id(range.bufferId()), range.offset(), range.length()));
            }
            SemanticResourceId index = state.index == null ? null : id(state.index.declaredRange().bufferId());
            long indexOffset = state.index == null ? 0L : state.index.declaredRange().offset();
            long indexLength = state.index == null ? 0L : state.index.declaredRange().length();
            SemanticDrawState.IndexEncoding encoding = indexType < 0 ? null
                    : indexType == 0 ? SemanticDrawState.IndexEncoding.UINT16 : SemanticDrawState.IndexEncoding.UINT32;
            List<SemanticWorldFrame.UniformBinding> uniforms = state.uniforms.entrySet().stream().map(entry -> {
                SemanticBufferRange range = entry.getValue();
                return new SemanticWorldFrame.UniformBinding(entry.getKey(), id(range.bufferId()), range.offset(), range.length(), true, -1);
            }).toList();
            SemanticWorldFrame.Draw draw = new SemanticWorldFrame.Draw(pipeline, vertices, index, encoding, uniforms,
                    List.copyOf(state.textures.values()), state.scissor.enabled(), state.scissor.x(), state.scissor.y(),
                    state.scissor.width(), state.scissor.height(), baseVertex, firstIndex, count, instances, firstInstance,
                    encoding != null, indexOffset, indexLength);
            draws.add(draw);
        }

        private Result finish() {
            if (failure == null && !source.complete()) failure = source.firstRejectionReason();
            if (failure == null && !source.worldPackage() && !draws.isEmpty()) {
                failure = "package contains draw work outside a world interval";
            }
            if (failure == null && view == null) failure = "package has no complete view state";
            // A rejected package still needs a value object so the failure can be observed by
            // the caller. These dimensions are metadata for the rejected branch only and can
            // never reach RendererAPI because complete is false.
            int frameWidth = width > 0L ? positiveInt(width, "present width") : 1;
            int frameHeight = height > 0L ? positiveInt(height, "present height") : 1;
            boolean complete = failure == null && presentCount > 0L && !draws.isEmpty();
            SemanticWorldFrame frame = new SemanticWorldFrame(source.submitIndex(), frameWidth, frameHeight, view,
                    complete, complete ? null : failure == null ? "package has no executable draws" : failure,
                    List.copyOf(draws), Map.copyOf(resourceFacts()), 1L, 1L);
            return new Result(frame, new PackageAssetView(owned), warnings, closedResources,
                    Optional.ofNullable(presentedTextureView));
        }

        private void closeResource(long rawId) {
            SemanticResourceId resource = id(rawId);
            if (!closedResources.add(resource)) {
                throw new IllegalArgumentException("resource was closed more than once: " + resource);
            }
        }

        private Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> resourceFacts() {
            Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> result = new LinkedHashMap<>();
            for (Map.Entry<SemanticResourceId, SemanticResourceDescriptor> entry : descriptors.entrySet()) {
                result.put(entry.getKey(), new SemanticWorldFrame.ResourceFact(entry.getKey(), entry.getValue(),
                        generations.getOrDefault(entry.getKey(), 0L)));
            }
            return result;
        }

        private PassState pass(long id) {
            PassState state = passes.get(id);
            if (state == null) throw new IllegalArgumentException("unknown render pass: " + id);
            return state;
        }

        private void addOwnership(SemanticOwnedRange[] ranges) {
            for (SemanticOwnedRange range : ranges) if (range != null && range.complete()) {
                owned.add(new RangeLease(new SemanticContent(id(range.range().bufferId()), range.range().offset(), range.range().length()), range.lease()));
            }
        }

        /**
         * Resource descriptors are G2 facts, not values that a consumer may infer from a binding.
         * A package referring to an earlier resource must carry its descriptor in the package's
         * resource table; otherwise the projection fails closed.
         */
        private void ensureBuffer(SemanticBufferRange range, long usageBit) {
            SemanticResourceId resource = id(range.bufferId());
            long requiredSize;
            try {
                requiredSize = Math.addExact(range.offset(), range.length());
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("inferred buffer range overflows");
            }
            SemanticResourceDescriptor current = descriptors.get(resource);
            if (current == null) {
                throw new IllegalArgumentException("G2 package has no buffer descriptor for owned binding id="
                        + resource.value());
            } else if (!(current instanceof SemanticResourceDescriptor.Buffer buffer)) {
                throw new IllegalArgumentException("owned binding refers to non-buffer resource: " + resource);
            } else if (buffer.byteSize() < requiredSize) {
                throw new IllegalArgumentException("G2 buffer descriptor is smaller than owned binding id="
                        + resource.value() + " descriptorSize=" + buffer.byteSize()
                        + " requiredSize=" + requiredSize);
            }
            generations.merge(resource, range.generation(), Math::max);
        }

        private void fail(String reason) {
            if (failure == null) failure = reason == null || reason.isBlank() ? "G3 package projection rejected" : reason;
        }

        private void warn(String reason) {
            if (warnings.size() < 8) warnings.add(reason);
        }

        private static PipelineState toPipeline(SemanticPipelineBindingFacts binding,
                Map<Integer, SemanticVertexBinding> vertices) {
            SemanticPipelineFacts facts = binding.pipeline();
            SemanticShaderInterface shaderFacts = binding.shaderInterface();
            if (shaderFacts == null || !shaderFacts.complete()) {
                throw new IllegalArgumentException("linked shader reflection is incomplete");
            }
            Map<String, Integer> attributeLocations = new HashMap<>();
            String[] reflectedNames = shaderFacts.attributeNames();
            int[] reflectedLocations = shaderFacts.attributeLocations();
            if (reflectedNames.length != reflectedLocations.length) {
                throw new IllegalArgumentException("linked vertex attribute reflection is misaligned");
            }
            for (int index = 0; index < reflectedNames.length; index++) {
                String name = reflectedNames[index];
                int location = reflectedLocations[index];
                if (name == null || name.isBlank() || location < -1) {
                    throw new IllegalArgumentException("linked vertex attribute reflection contains invalid name/location");
                }
                // OpenGL reports inactive linked attributes with location=-1. They remain
                // descriptive ABI records but cannot contribute a vertex fetch location.
                if (location >= 0 && attributeLocations.putIfAbsent(name, location) != null) {
                    throw new IllegalArgumentException("linked vertex attribute reflection contains duplicate active name: "
                            + name);
                }
            }
            List<PipelineState.VertexBinding> vertexBindings = new ArrayList<>();
            for (Map.Entry<Integer, SemanticVertexBinding> entry : vertices.entrySet()) {
                SemanticVertexBinding source = entry.getValue();
                List<VertexLayout.Attribute> attributes = new ArrayList<>();
                for (SemanticVertexAttribute attribute : source.attributes()) {
                    Integer location = attributeLocations.get(attribute.name());
                    if (location == null) {
                        // Vertex formats may contain inactive attributes. They have no linked
                        // location and must not be presented to Vulkan as a guessed location;
                        // omit them while retaining every active reflected attribute.
                        continue;
                    }
                    attributes.add(new VertexLayout.Attribute(attribute.name(), location, attribute.offset(),
                            SemanticFormat.valueOf(attribute.format())));
                }
                if (attributes.isEmpty() && !attributeLocations.isEmpty()) {
                    throw new IllegalArgumentException("vertex binding has no active linked attributes");
                }
                vertexBindings.add(new PipelineState.VertexBinding(entry.getKey(),
                        new VertexLayout(source.stride(), source.stepRate(), attributes)));
            }
            vertexBindings.sort(java.util.Comparator.comparingInt(PipelineState.VertexBinding::slot));
            PipelineState.ShaderProgram shader = new PipelineState.ShaderProgram(
                    facts.vertexShader(), facts.fragmentShader(), "main", "main",
                    Optional.ofNullable(binding.vertexSource()), Optional.ofNullable(binding.fragmentSource()),
                    Map.of(), java.util.Set.of(), List.of(), Optional.of(shaderInterface(binding.shaderInterface(), binding.stageInterface())));
            List<PipelineState.ColorTarget> colors = new ArrayList<>();
            for (var target : facts.colorTargets()) {
                if ("UNUSED".equals(target.format())) {
                    colors.add(PipelineState.ColorTarget.unused());
                } else {
                    colors.add(new PipelineState.ColorTarget(Optional.of(SemanticFormat.valueOf(target.format())),
                            target.writeMask(), blend(target.blend())));
                }
            }
            Optional<PipelineState.DepthState> depth = "NONE".equals(facts.depthTest())
                    ? Optional.empty()
                    : Optional.of(new PipelineState.DepthState(
                            compareOperation(facts.depthTest()), facts.depthWrite(),
                            facts.depthBiasScale(), facts.depthBiasConstant()));
            return new PipelineState(facts.location(), shader,
                    vertexBindings, enumValue(PipelineState.PrimitiveTopology.class, facts.topology()),
                    new PipelineState.RasterState(enumValue(PipelineState.PolygonMode.class, facts.polygonMode()),
                    facts.cull(), enumValue(PipelineState.FrontFace.class, facts.frontFace()),
                    stencil(facts.stencil()), new PipelineState.MultisampleState(facts.sampleCount(),
                            facts.alphaToCoverage(), facts.sampleShading())), colors, depth);
        }

        private static Optional<PipelineState.StencilState> stencil(String value) {
            if (value == null || value.isBlank() || "UNKNOWN".equals(value)) {
                throw new IllegalArgumentException("captured stencil state is unavailable");
            }
            if ("DISABLED".equals(value)) return Optional.empty();
            String[] fields = value.split("\\|", -1);
            if (fields.length != 7) throw new IllegalArgumentException("captured stencil state is malformed");
            return Optional.of(new PipelineState.StencilState(
                    compareOperation(fields[0]), boundedByte(fields[1], "stencil reference"),
                    boundedByte(fields[2], "stencil compare mask"), boundedByte(fields[3], "stencil write mask"),
                    enumValue(PipelineState.StencilOperation.class, fields[4]),
                    enumValue(PipelineState.StencilOperation.class, fields[5]),
                    enumValue(PipelineState.StencilOperation.class, fields[6])));
        }

        private static int boundedByte(String value, String name) {
            try {
                int parsed = Integer.parseInt(value);
                if (parsed < 0 || parsed > 255) throw new NumberFormatException();
                return parsed;
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException(name + " is out of bounds", invalid);
            }
        }

        /** Preserve linked G2 reflection at the G3 boundary instead of replacing it with an empty
         * placeholder. Unknown GL types remain descriptive omissions; admission stays fail-closed
         * on the captured vertex layout and never invents geometry. */
        private static PipelineState.ShaderInterface shaderInterface(SemanticShaderInterface source,
                SemanticStageInterfaceFacts linked) {
            if (source == null || !source.complete()) {
                throw new IllegalArgumentException("linked shader reflection is incomplete");
            }
            List<PipelineState.StageVariable> vertexInputs = stageVariables(source.attributeNames(),
                    source.attributeLocations(), source.attributeTypes(), fill(source.attributeNames().length, 0));
            List<PipelineState.StageVariable> fragmentOutputs = stageVariables(source.stageOutputNames(),
                    source.stageOutputLocations(), source.stageOutputTypes(), source.stageOutputInterpolation());
            if (linked == null || !linked.complete()) throw new IllegalArgumentException("linked stage ABI is incomplete");
            List<PipelineState.StageVariable> varyings = stageVariables(linked.names(), linked.locations(),
                    typeCodes(linked.types()), linked.interpolation());
            List<PipelineState.InterfaceBinding> bindings = new ArrayList<>();
            String[] blockNames = source.uniformBlockNames();
            int[] blockSizes = source.uniformBlockSizes();
            for (int index = 0; index < blockNames.length; index++) {
                bindings.add(new PipelineState.InterfaceBinding(blockNames[index], 0, index,
                        PipelineState.UniformKind.UNIFORM_BUFFER, 1, false,
                        java.util.Set.of("VERTEX", "FRAGMENT"), Optional.empty(), blockSizes[index]));
            }
            String[] uniformNames = source.uniformNames();
            int[] uniformTypes = source.uniformTypes();
            int[] uniformBlocks = source.uniformBlockIndices();
            int binding = blockNames.length;
            for (int index = 0; index < uniformNames.length; index++) {
                if (uniformBlocks[index] >= 0) continue;
                PipelineState.UniformKind kind = uniformKind(uniformTypes[index]);
                if (kind == null || kind != PipelineState.UniformKind.SAMPLER) {
                    throw new IllegalArgumentException("non-sampler standalone uniform has no captured binding contract: type="
                            + uniformTypes[index] + " name=" + uniformNames[index]);
                }
                bindings.add(new PipelineState.InterfaceBinding(uniformNames[index], 0, binding++, kind, 1,
                        false, java.util.Set.of("VERTEX", "FRAGMENT"), Optional.empty(),
                        0));
            }
            List<PipelineState.UniformMember> members = new ArrayList<>();
            int[] offsets = source.uniformOffsets();
            int[] strides = source.uniformArrayStrides();
            int[] matrixStrides = source.uniformMatrixStrides();
            int[] rowMajor = source.uniformRowMajor();
            int[] arraySizes = source.uniformArraySizes();
            int[] elementSizes = source.uniformElementSizes();
            for (int index = 0; index < uniformNames.length; index++) {
                int block = uniformBlocks[index];
                if (block < 0) continue;
                members.add(new PipelineState.UniformMember(blockNames[block], uniformNames[index],
                        glTypeName(uniformTypes[index]), Math.max(1, arraySizes[index]),
                        offsets[index], Math.max(0, strides[index]), Math.max(0, matrixStrides[index]),
                        rowMajor[index] != 0, Math.max(1, elementSizes[index])));
            }
            return new PipelineState.ShaderInterface(vertexInputs, varyings, varyings, fragmentOutputs,
                    bindings, members, Optional.empty());
        }

        private static int[] typeCodes(String[] names) {
            int[] result = new int[names.length];
            for (int index = 0; index < names.length; index++) result[index] = glTypeCode(names[index]);
            return result;
        }

        private static int glTypeCode(String type) {
            return switch (type) {
                case "float" -> 5126;
                case "vec2" -> 35664;
                case "vec3" -> 35665;
                case "vec4" -> 35666;
                case "int" -> 5124;
                case "ivec2" -> 35667;
                case "ivec3" -> 35668;
                case "ivec4" -> 35669;
                case "uint" -> 5125;
                case "uvec2" -> 36294;
                case "uvec3" -> 36295;
                case "uvec4" -> 36296;
                default -> -1;
            };
        }

        private static PipelineState.UniformKind uniformKind(int type) {
            return switch (type) {
                case 35678, 35680, 35679, 36289, 36290, 36291, 36292, 36293,
                        35682, 35683, 35685, 35686, 35687, 35688, 35689,
                        36304, 36305, 36306, 36307, 36308, 36309, 36310, 36311,
                        37128, 37129, 37130, 37131, 37132, 37133 -> PipelineState.UniformKind.SAMPLER;
                case 5126, 35664, 35665, 35666, 5124, 35667, 35668, 35669,
                        5125, 36294, 36295, 36296, 35674, 35675, 35676 -> null;
                default -> null;
            };
        }

        private static int elementSize(int type) {
            return switch (type) {
                case 5126, 5124, 5125 -> 4;
                case 35664, 35667, 36294 -> 8;
                case 35665, 35668, 36295 -> 12;
                case 35666, 35669, 36296 -> 16;
                case 35674, 35675, 35676 -> 16 * (type == 35674 ? 2 : type == 35675 ? 3 : 4);
                default -> throw new IllegalArgumentException("unsupported reflected element type: " + type);
            };
        }

        private static String glTypeName(int type) {
            return switch (type) {
                case 5126 -> "float";
                case 35664 -> "vec2";
                case 35665 -> "vec3";
                case 35666 -> "vec4";
                case 5124 -> "int";
                case 35667 -> "ivec2";
                case 35668 -> "ivec3";
                case 35669 -> "ivec4";
                case 5125 -> "uint";
                case 36294 -> "uvec2";
                case 36295 -> "uvec3";
                case 36296 -> "uvec4";
                case 35674 -> "mat2";
                case 35675 -> "mat3";
                case 35676 -> "mat4";
                default -> throw new IllegalArgumentException("unsupported reflected uniform type: " + type);
            };
        }

        private static List<PipelineState.StageVariable> stageVariables(String[] names, int[] locations,
                int[] types, int[] interpolation) {
            List<PipelineState.StageVariable> result = new ArrayList<>();
            for (int index = 0; index < names.length; index++) {
                SemanticFormat format = formatForGlType(types[index]);
                if (format == null) throw new IllegalArgumentException("unsupported reflected stage type: "
                        + types[index] + " name=" + names[index]);
                int qualifier = interpolation[index];
                // GLSL requires integer user varyings to use flat interpolation.
                // Some drivers omit the qualifier bit from the non-separable
                // program reflection even though the linked type makes the
                // rule unambiguous; normalize that fact without project-specific
                // shader knowledge.
                boolean integer = format.encoding() == SemanticFormat.ComponentEncoding.SINT
                        || format.encoding() == SemanticFormat.ComponentEncoding.UINT;
                PipelineState.Interpolation mode = integer ? PipelineState.Interpolation.FLAT
                        : qualifier == 1 ? PipelineState.Interpolation.FLAT
                        : qualifier == 2 ? PipelineState.Interpolation.NOPERSPECTIVE
                        : (qualifier & 4) != 0 ? PipelineState.Interpolation.CENTROID
                        : (qualifier & 8) != 0 ? PipelineState.Interpolation.SAMPLE
                        : PipelineState.Interpolation.SMOOTH;
                result.add(new PipelineState.StageVariable(names[index], locations[index], format, 1, mode));
            }
            return List.copyOf(result);
        }

        private static SemanticFormat formatForGlType(int type) {
            return switch (type) {
                case 5126 -> SemanticFormat.R32_FLOAT;
                case 35664 -> SemanticFormat.RG32_FLOAT;
                case 35665 -> SemanticFormat.RGB32_FLOAT;
                case 35666 -> SemanticFormat.RGBA32_FLOAT;
                case 5124 -> SemanticFormat.R32_SINT;
                case 35667 -> SemanticFormat.RG32_SINT;
                case 35668 -> SemanticFormat.RGB32_SINT;
                case 35669 -> SemanticFormat.RGBA32_SINT;
                case 5125 -> SemanticFormat.R32_UINT;
                case 36294 -> SemanticFormat.RG32_UINT;
                case 36295 -> SemanticFormat.RGB32_UINT;
                case 36296 -> SemanticFormat.RGBA32_UINT;
                default -> null;
            };
        }

        private static int[] fill(int length, int value) {
            int[] result = new int[length];
            java.util.Arrays.fill(result, value);
            return result;
        }

        /**
         * Minecraft records the complete linked blend function as a stable record string in the
         * G2 package.  Parse that value at the G3 boundary so alpha, additive, minimum/maximum,
         * and constant-factor pipelines retain their captured ABI instead of being rejected or
         * silently treated as replacement output.
         */
        private static Optional<PipelineState.BlendState> blend(String value) {
            if (value == null || value.isBlank() || "NONE".equals(value)) return Optional.empty();
            String color = equation(value, "color=");
            String alpha = equation(value, "alpha=");
            return Optional.of(new PipelineState.BlendState(parseEquation(color), parseEquation(alpha)));
        }

        private static String equation(String value, String field) {
            int start = value.indexOf(field + "BlendEquation[");
            if (start < 0) throw new IllegalArgumentException("blend equation is missing " + field);
            start += field.length() + "BlendEquation[".length();
            int end = value.indexOf(']', start);
            if (end < 0) throw new IllegalArgumentException("blend equation is malformed " + field);
            return value.substring(start, end);
        }

        private static PipelineState.BlendEquation parseEquation(String value) {
            return new PipelineState.BlendEquation(
                    parseFactor(value, "sourceFactor="), parseFactor(value, "destFactor="),
                    parseOperation(value));
        }

        private static PipelineState.BlendFactor parseFactor(String value, String field) {
            String token = token(value, field);
            return switch (token) {
                case "SRC_COLOR" -> PipelineState.BlendFactor.SOURCE_COLOR;
                case "DST_COLOR" -> PipelineState.BlendFactor.DESTINATION_COLOR;
                case "SRC_ALPHA" -> PipelineState.BlendFactor.SOURCE_ALPHA;
                case "DST_ALPHA" -> PipelineState.BlendFactor.DESTINATION_ALPHA;
                case "ONE_MINUS_SRC_COLOR" -> PipelineState.BlendFactor.ONE_MINUS_SOURCE_COLOR;
                case "ONE_MINUS_DST_COLOR" -> PipelineState.BlendFactor.ONE_MINUS_DESTINATION_COLOR;
                case "ONE_MINUS_SRC_ALPHA" -> PipelineState.BlendFactor.ONE_MINUS_SOURCE_ALPHA;
                case "ONE_MINUS_DST_ALPHA" -> PipelineState.BlendFactor.ONE_MINUS_DESTINATION_ALPHA;
                case "CONSTANT_COLOR" -> PipelineState.BlendFactor.CONSTANT_COLOR;
                case "ONE_MINUS_CONSTANT_COLOR" -> PipelineState.BlendFactor.ONE_MINUS_CONSTANT_COLOR;
                case "CONSTANT_ALPHA" -> PipelineState.BlendFactor.CONSTANT_ALPHA;
                case "ONE_MINUS_CONSTANT_ALPHA" -> PipelineState.BlendFactor.ONE_MINUS_CONSTANT_ALPHA;
                case "SRC_ALPHA_SATURATE" -> PipelineState.BlendFactor.SOURCE_ALPHA_SATURATE;
                case "ZERO" -> PipelineState.BlendFactor.ZERO;
                case "ONE" -> PipelineState.BlendFactor.ONE;
                default -> throw new IllegalArgumentException("unsupported captured blend factor: " + token);
            };
        }

        private static PipelineState.BlendOperation parseOperation(String value) {
            return switch (token(value, "op=")) {
                case "ADD" -> PipelineState.BlendOperation.ADD;
                case "SUBTRACT" -> PipelineState.BlendOperation.SUBTRACT;
                case "REVERSE_SUBTRACT" -> PipelineState.BlendOperation.REVERSE_SUBTRACT;
                case "MIN", "MINIMUM" -> PipelineState.BlendOperation.MINIMUM;
                case "MAX", "MAXIMUM" -> PipelineState.BlendOperation.MAXIMUM;
                default -> throw new IllegalArgumentException("unsupported captured blend operation");
            };
        }

        private static PipelineState.CompareOperation compareOperation(String value) {
            return switch (value.trim()) {
                case "LESS_THAN_OR_EQUAL" -> PipelineState.CompareOperation.LESS_OR_EQUAL;
                case "GREATER_THAN_OR_EQUAL" -> PipelineState.CompareOperation.GREATER_OR_EQUAL;
                default -> enumValue(PipelineState.CompareOperation.class, value);
            };
        }

        private static String token(String value, String field) {
            int start = value.indexOf(field);
            if (start < 0) throw new IllegalArgumentException("blend field is missing " + field);
            start += field.length();
            int end = value.indexOf(',', start);
            if (end < 0) end = value.length();
            String token = value.substring(start, end).trim();
            if (token.isEmpty()) throw new IllegalArgumentException("blend field is empty " + field);
            return token;
        }

        private static SemanticResourceId id(long value) { return new SemanticResourceId(value); }
        private static int nonNegativeInt(long value, String name) {
            if (value < 0L || value > Integer.MAX_VALUE) throw new IllegalArgumentException(name + " is out of bounds");
            return (int)value;
        }
        private static int positiveInt(long value, String name) {
            int result = nonNegativeInt(value, name);
            if (result <= 0) throw new IllegalArgumentException(name + " must be positive");
            return result;
        }
        private static <E extends Enum<E>> E enumValue(Class<E> type, String value) {
            return Enum.valueOf(type, value.trim());
        }
    }

    private static final class PassState {
        private final long id;
        private final top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassFacts facts;
        private SemanticPipelineBindingFacts pipeline;
        private long requiredVertexMask = -1L;
        private final Map<Integer, SemanticVertexBinding> vertices = new HashMap<>();
        private SemanticOwnershipBinding index;
        private int indexType = -1;
        private final Map<String, SemanticWorldFrame.TextureBinding> textures = new LinkedHashMap<>();
        private final Map<String, SemanticBufferRange> uniforms = new LinkedHashMap<>();
        private top.ceroxe.mcvulkanrt.semantic.SemanticScissorFacts scissor =
                new top.ceroxe.mcvulkanrt.semantic.SemanticScissorFacts(false, 0, 0, 0, 0);

        private PassState(long id, top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassFacts facts) {
            this.id = id;
            this.facts = facts;
        }
    }

    private record SemanticContent(SemanticResourceId resource, long offset, long length) {
    }

    private record RangeLease(SemanticContent content, NativeReadLease lease) {
    }

    private static final class PackageAssetView implements SemanticAssetView {
        private final List<RangeLease> ranges;

        private PackageAssetView(Collection<RangeLease> ranges) {
            this.ranges = List.copyOf(ranges);
        }

        @Override
        public long ownedBytes() {
            long total = 0L;
            for (RangeLease range : ranges) total = Math.addExact(total, range.lease.length());
            return total;
        }

        @Override
        public boolean hasKnownContent(top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice source) {
            if (source == null || source.length() < 0L) return false;
            long end;
            try { end = Math.addExact(source.offset(), source.length()); } catch (ArithmeticException overflow) { return false; }
            for (RangeLease range : ranges) {
                if (range.content.resource().equals(source.resource()) && source.plane() == 0
                        && range.lease.readable() && range.content.offset() <= source.offset()
                        && end <= range.content.offset() + range.content.length()) return true;
            }
            return false;
        }

        @Override
        public void readKnown(top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice source, ByteBuffer destination) {
            Objects.requireNonNull(destination, "destination");
            if (source.length() > Integer.MAX_VALUE || destination.remaining() < source.length()
                    || !hasKnownContent(source)) throw new IllegalStateException("package does not own requested bytes: " + source);
            for (RangeLease range : ranges) {
                if (!range.content.resource().equals(source.resource()) || source.plane() != 0) continue;
                if (range.content.offset() <= source.offset()
                        && source.offset() + source.length() <= range.content.offset() + range.content.length()) {
                    ByteBuffer input = range.lease.openReadOnly();
                    input.position(Math.toIntExact(source.offset() - range.content.offset()));
                    input.limit(input.position() + Math.toIntExact(source.length()));
                    destination.put(input);
                    return;
                }
            }
            throw new IllegalStateException("package ownership changed while reading: " + source);
        }

        @Override
        public int readIntKnown(top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice source, long relativeOffset,
                ByteOrder order) {
            if (relativeOffset < 0L || relativeOffset > source.length() - Integer.BYTES) throw new IllegalArgumentException("integer exceeds slice");
            ByteBuffer bytes = ByteBuffer.allocate(Integer.BYTES).order(order);
            readKnown(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(source.resource(), source.plane(),
                    Math.addExact(source.offset(), relativeOffset), Integer.BYTES), bytes);
            return bytes.flip().order(order).getInt();
        }
    }
}
