package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import top.ceroxe.mcvulkanrt.semantic.SemanticAssetView;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.ClearColorCommand;
import top.ceroxe.rt.renderer.api.ClearColorValue;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;

/**
 * Generic resolver factories for a capture-backed RT provider.
 *
 * <p>The resolver never names a Minecraft object category.  The shader-pack declares how a
 * captured uniform becomes an affine instance transform, while the frame resolver combines only
 * reflected binding keys and provider-owned output slots.  Unknown bytes, unsupported matrix
 * layouts, conflicting draw bindings, and output-slot reuse are rejected rather than replaced by
 * identity data.</p>
 */
public final class RendererApiRtCapturedResolvers {
    private RendererApiRtCapturedResolvers() {
    }

    public static RendererApiRtFrameAssembler.DrawInputResolver drawInputs(TransformSpec spec) {
        return drawInputs(spec, List.of());
    }

    /**
     * Resolves an affine instance transform and optional pre-matrix translation from the same
     * captured uniform record. A translation is an ABI fact supplied by the shader pack; it is
     * not inferred from a Minecraft object category.
     */
    public static RendererApiRtFrameAssembler.DrawInputResolver drawInputs(TransformSpec spec,
            List<TranslationSpec> translations) {
        Objects.requireNonNull(spec, "transform spec");
        List<TranslationSpec> translationSpecs = List.copyOf(Objects.requireNonNull(translations, "translations"));
        return new DrawInputResolverImpl(spec, translationSpecs);
    }

    /**
     * Render-thread-confined resolver.  Matrix and translation bytes are copied into reusable
     * scratch buffers because the ownership boundary is synchronous; retaining one buffer here is
     * safe and removes two short-lived allocations per transformed draw without retaining any G1
     * object or changing the captured byte contract.
     */
    private static final class DrawInputResolverImpl implements RendererApiRtFrameAssembler.DrawInputResolver {
        private final TransformSpec spec;
        private final List<TranslationSpec> translations;
        private final ByteBuffer matrixScratch;
        private final ByteBuffer translationScratch;
        /** One bounded entry per physical draw index; replaces the old per-frame matrix decode. */
        private final Map<Integer, CachedInput> cachedInputs = new HashMap<>();

        private DrawInputResolverImpl(TransformSpec spec, List<TranslationSpec> translations) {
            this.spec = spec;
            this.translations = translations;
            this.matrixScratch = ByteBuffer.allocate(spec.encoding().byteSize()).order(spec.byteOrder().order());
            int translationBytes = translations.stream().mapToInt(TranslationSpec::byteSize).max().orElse(0);
            this.translationScratch = ByteBuffer.allocate(Math.max(1, translationBytes));
        }

        @Override
        public Optional<RendererApiRtFrameAssembler.DrawInput> resolve(
                SemanticWorldFrame.Draw draw,
                RendererApiRtShaderProvider.ResolvedPipeline pipeline,
                RendererApiResourceTable resources, SemanticAssetView assets, int drawIndex) {
            Objects.requireNonNull(pipeline, "resolved pipeline");
            for (var uniform : draw.uniforms()) {
                if (!matchesTransformName(spec.uniformName(), uniform.name())) continue;
                long offset = Math.addExact(uniform.offset(), spec.byteOffset());
                long required = spec.encoding().byteSize();
                if (spec.byteOffset() > uniform.length() || required > uniform.length() - spec.byteOffset()) {
                    throw new IllegalArgumentException("transform uniform " + uniform.name()
                            + " is shorter than its declared matrix slice: uniformOffset=" + uniform.offset()
                            + " uniformLength=" + uniform.length() + " matrixOffset=" + spec.byteOffset()
                        + " matrixBytes=" + required);
                }
                // Isolated resolver tests may exercise byte decoding with only the ownership
                // store. Without a resource table there is no safe invalidation key, so decode
                // synchronously but deliberately skip retention for that call.
                long contentVersion = resources == null ? -1L : resources.contentVersion(uniform.resource());
                CacheKey cacheKey = new CacheKey(draw.pipeline().hashCode(), uniform.name(),
                        uniform.resource(), uniform.offset(), uniform.length(), contentVersion,
                        pipeline.shaderBindingTableRecordOffset());
                CachedInput cached = cachedInputs.get(drawIndex);
                if (cached != null && cached.key().equals(cacheKey)) return Optional.of(cached.input());
                SemanticContentSlice slice = new SemanticContentSlice(uniform.resource(), 0, offset, required);
                matrixScratch.clear();
                try {
                    assets.readKnown(slice, matrixScratch);
                } catch (IllegalStateException failure) {
                    throw new IllegalArgumentException("transform uniform " + uniform.name()
                            + " matrix bytes are not owned: " + slice, failure);
                }
                matrixScratch.flip();
                AffineTransform3x4 transform = spec.encoding().read(matrixScratch);
                for (TranslationSpec translationSpec : translations) {
                    if (!translationSpec.uniformName().equals(uniform.name())) continue;
                    long translationOffset = Math.addExact(uniform.offset(), translationSpec.byteOffset());
                    if (translationSpec.byteOffset() > uniform.length()
                            || translationSpec.byteSize() > uniform.length() - translationSpec.byteOffset()) {
                        throw new IllegalArgumentException("transform uniform " + uniform.name()
                                + " is shorter than its declared translation slice: uniformOffset="
                                + uniform.offset() + " uniformLength=" + uniform.length()
                                + " translationOffset=" + translationSpec.byteOffset()
                                + " translationBytes=" + translationSpec.byteSize());
                    }
                    SemanticContentSlice translationSlice = new SemanticContentSlice(uniform.resource(), 0,
                            translationOffset, translationSpec.byteSize());
                    translationScratch.clear();
                    try {
                        assets.readKnown(translationSlice, translationScratch);
                    } catch (IllegalStateException failure) {
                        throw new IllegalArgumentException("transform uniform " + uniform.name()
                                + " translation bytes are not owned: " + translationSlice, failure);
                    }
                    translationScratch.flip();
                    ByteBuffer ordered = translationScratch.order(translationSpec.byteOrder().order());
                    transform = translationSpec.apply(transform, ordered);
                    break;
                }
                RendererApiRtFrameAssembler.DrawInput result = new RendererApiRtFrameAssembler.DrawInput(
                        transform, drawIndex, spec.visibilityMask(),
                        Math.addExact(spec.shaderBindingTableRecordOffset(),
                                pipeline.shaderBindingTableRecordOffset()),
                        spec.forceOpaque(), spec.forceNoOpaque());
                // Resource content versions are the invalidation boundary.  A changed UBO is
                // decoded once for this draw and the immutable RT instance input is reused on
                // later captures; no captured buffer or borrowed view is retained.
                if (contentVersion >= 0L && cachedInputs.size() >= 262_144 && !cachedInputs.containsKey(drawIndex)) {
                    cachedInputs.clear();
                }
                if (contentVersion >= 0L) cachedInputs.put(drawIndex, new CachedInput(cacheKey, result));
                return Optional.of(result);
            }
            return Optional.empty();
        }

        private record CacheKey(int pipelineHash, String uniformName,
                top.ceroxe.mcvulkanrt.semantic.SemanticResourceId resource,
                long offset, long length, long contentVersion, int pipelineRecordOffset) {
        }

        private record CachedInput(CacheKey key, RendererApiRtFrameAssembler.DrawInput input) {
        }
    }

    private static boolean matchesTransformName(String configured, String actual) {
        if (!"*".equals(configured)) return configured.equals(actual);
        return actual.equals("DynamicTransforms") || actual.equals("ChunkSection")
                || actual.equals("ModelViewMat");
    }

    /**
     * Creates a frame resolver with a bounded output ring and exact binding merging.
     *
     * <p>Each slot is created once at a fixed extent/format. A slot can be reused only after the
     * caller's completion predicate proves that its previous trace is no longer in flight and the
     * configured ring distance has elapsed. Resize or format changes fail closed until the
     * provider is rebuilt, preventing an unbounded generation/history cache.</p>
     */
    public static RendererApiRtFrameAssembler.FrameInputResolver frameInputs(FrameSpec spec) {
        Objects.requireNonNull(spec, "frame spec");
        return new FrameResolver(spec);
    }

    public record TransformSpec(String uniformName, long byteOffset, MatrixEncoding encoding,
            ByteOrderMode byteOrder, int visibilityMask, int shaderBindingTableRecordOffset,
            boolean forceOpaque, boolean forceNoOpaque) {
        public TransformSpec {
            if (uniformName == null || uniformName.isBlank() || byteOffset < 0L) {
                throw new IllegalArgumentException("invalid transform uniform specification");
            }
            encoding = Objects.requireNonNull(encoding, "encoding");
            byteOrder = Objects.requireNonNull(byteOrder, "byteOrder");
            if (visibilityMask < 0 || visibilityMask > 0xff || shaderBindingTableRecordOffset < 0) {
                throw new IllegalArgumentException("invalid transform instance metadata");
            }
            if (forceOpaque && forceNoOpaque) throw new IllegalArgumentException("opaque flags conflict");
        }
    }

    /** A std140 vec3 translation that is applied before the resolved affine matrix. */
    public record TranslationSpec(String uniformName, long byteOffset, TranslationEncoding encoding,
            ByteOrderMode byteOrder) {
        public TranslationSpec {
            if (uniformName == null || uniformName.isBlank() || byteOffset < 0L) {
                throw new IllegalArgumentException("invalid translation uniform specification");
            }
            encoding = Objects.requireNonNull(encoding, "encoding");
            byteOrder = Objects.requireNonNull(byteOrder, "byteOrder");
        }

        int byteSize() {
            return 12;
        }

        AffineTransform3x4 apply(AffineTransform3x4 transform, ByteBuffer bytes) {
            float x;
            float y;
            float z;
            if (encoding == TranslationEncoding.FLOAT3) {
                x = bytes.getFloat(0);
                y = bytes.getFloat(4);
                z = bytes.getFloat(8);
            } else {
                x = bytes.getInt(0);
                y = bytes.getInt(4);
                z = bytes.getInt(8);
            }
            return new AffineTransform3x4(transform.m00(), transform.m01(), transform.m02(),
                    Math.fma(transform.m00(), x, Math.fma(transform.m01(), y,
                            Math.fma(transform.m02(), z, transform.m03()))),
                    transform.m10(), transform.m11(), transform.m12(),
                    Math.fma(transform.m10(), x, Math.fma(transform.m11(), y,
                            Math.fma(transform.m12(), z, transform.m13()))),
                    transform.m20(), transform.m21(), transform.m22(),
                    Math.fma(transform.m20(), x, Math.fma(transform.m21(), y,
                            Math.fma(transform.m22(), z, transform.m23()))));
        }
    }

    public enum TranslationEncoding {
        FLOAT3,
        INT3
    }

    public record FrameSpec(long outputResourceBaseId, int outputRingSize, FrameOutputFormat format,
            Map<BindingKey, List<BindingSet.Value>> fixedBindings,
            BooleanSupplier previousTraceComplete, Optional<FrameDataSpec> frameData,
            Optional<GeometryDataSpec> geometryData) {
        public FrameSpec {
            if (outputResourceBaseId < 0L || outputRingSize < 2 || outputRingSize > 8) {
                throw new IllegalArgumentException("invalid bounded RT output ring");
            }
            format = Objects.requireNonNull(format, "format");
            fixedBindings = copyBindings(fixedBindings);
            previousTraceComplete = Objects.requireNonNull(previousTraceComplete, "previousTraceComplete");
            frameData = Objects.requireNonNull(frameData, "frameData");
            geometryData = Objects.requireNonNull(geometryData, "geometryData");
        }

        public FrameSpec(long outputResourceBaseId, int outputRingSize, FrameOutputFormat format,
                Map<BindingKey, List<BindingSet.Value>> fixedBindings,
                BooleanSupplier previousTraceComplete) {
            this(outputResourceBaseId, outputRingSize, format, fixedBindings, previousTraceComplete,
                    Optional.empty(), Optional.empty());
        }

        public FrameSpec withPreviousTraceComplete(BooleanSupplier probe) {
            return new FrameSpec(outputResourceBaseId, outputRingSize, format, fixedBindings,
                    Objects.requireNonNull(probe, "previousTraceComplete"), frameData, geometryData);
        }

        public FrameSpec(long outputResourceBaseId, int outputRingSize, FrameOutputFormat format,
                Map<BindingKey, List<BindingSet.Value>> fixedBindings,
                BooleanSupplier previousTraceComplete, Optional<FrameDataSpec> frameData) {
            this(outputResourceBaseId, outputRingSize, format, fixedBindings, previousTraceComplete,
                    frameData, Optional.empty());
        }

        private static Map<BindingKey, List<BindingSet.Value>> copyBindings(
                Map<BindingKey, List<BindingSet.Value>> source) {
            Objects.requireNonNull(source, "fixedBindings");
            Map<BindingKey, List<BindingSet.Value>> copied = new HashMap<>();
            source.forEach((key, values) -> copied.put(Objects.requireNonNull(key, "fixed binding key"),
                    List.copyOf(Objects.requireNonNull(values, "fixed binding values"))));
            return Map.copyOf(copied);
        }
    }

    /**
     * Explicit provider-owned frame payload contract. The encoder owns the RT shader ABI; the
     * host supplies only the camera/environment record captured for this exact world interval.
     */
    public record FrameDataSpec(BindingKey binding, long resourceBaseId, int byteSize,
            FrameDataEncoder encoder) {
        public FrameDataSpec {
            binding = Objects.requireNonNull(binding, "frame-data binding");
            if (resourceBaseId < 0L || byteSize <= 0 || byteSize > (1 << 20)) {
                throw new IllegalArgumentException("invalid bounded RT frame-data resource specification");
            }
            encoder = Objects.requireNonNull(encoder, "frame-data encoder");
        }
    }

    /** Provider-owned ring buffer carrying exact per-instance geometry decode facts. */
    public record GeometryDataSpec(BindingKey binding, long resourceBaseId, int maximumRecords,
            long vertexArenaResourceBaseId, long indexArenaResourceBaseId) {
        public GeometryDataSpec {
            binding = Objects.requireNonNull(binding, "geometry-data binding");
            if (resourceBaseId < 0L || maximumRecords <= 0 || maximumRecords > (1 << 18)
                    || vertexArenaResourceBaseId < 0L || indexArenaResourceBaseId < 0L) {
                throw new IllegalArgumentException("invalid bounded RT geometry-data resource specification");
            }
            Math.multiplyExact(maximumRecords, RendererApiRtGeometryMetadata.RECORD_BYTES);
        }

        public GeometryDataSpec(BindingKey binding, long resourceBaseId, int maximumRecords) {
            this(binding, resourceBaseId, maximumRecords,
                    Math.addExact(resourceBaseId, 0x0010_0000L),
                    Math.addExact(resourceBaseId, 0x0020_0000L));
        }

        public int byteSize() {
            return Math.multiplyExact(maximumRecords, RendererApiRtGeometryMetadata.RECORD_BYTES);
        }
    }

    @FunctionalInterface
    public interface FrameDataEncoder {
        ByteBuffer encode(SemanticViewState view);
    }

    public enum ByteOrderMode {
        LITTLE_ENDIAN(ByteOrder.LITTLE_ENDIAN),
        BIG_ENDIAN(ByteOrder.BIG_ENDIAN),
        NATIVE_ORDER(ByteOrder.nativeOrder());

        private final ByteOrder order;

        ByteOrderMode(ByteOrder order) {
            this.order = order;
        }

        ByteOrder order() {
            return order;
        }
    }

    public enum MatrixEncoding {
        /** Four-by-four values in row-major order; the last row must be present and is ignored. */
        ROW_MAJOR_4X4(64) {
            @Override
            AffineTransform3x4 read(ByteBuffer value) {
                return new AffineTransform3x4(value.getFloat(0), value.getFloat(4), value.getFloat(8), value.getFloat(12),
                        value.getFloat(16), value.getFloat(20), value.getFloat(24), value.getFloat(28),
                        value.getFloat(32), value.getFloat(36), value.getFloat(40), value.getFloat(44));
            }
        },
        /** Four-by-four values in column-major order, as used by the OpenGL uniform ABI. */
        COLUMN_MAJOR_4X4(64) {
            @Override
            AffineTransform3x4 read(ByteBuffer value) {
                return new AffineTransform3x4(value.getFloat(0), value.getFloat(16), value.getFloat(32), value.getFloat(48),
                        value.getFloat(4), value.getFloat(20), value.getFloat(36), value.getFloat(52),
                        value.getFloat(8), value.getFloat(24), value.getFloat(40), value.getFloat(56));
            }
        },
        /** Three-by-four values already laid out as the API's twelve row-major floats. */
        ROW_MAJOR_3X4(48) {
            @Override
            AffineTransform3x4 read(ByteBuffer value) {
                return new AffineTransform3x4(value.getFloat(0), value.getFloat(4), value.getFloat(8), value.getFloat(12),
                        value.getFloat(16), value.getFloat(20), value.getFloat(24), value.getFloat(28),
                        value.getFloat(32), value.getFloat(36), value.getFloat(40), value.getFloat(44));
            }
        };

        private final int byteSize;

        MatrixEncoding(int byteSize) {
            this.byteSize = byteSize;
        }

        public int byteSize() {
            return byteSize;
        }

        abstract AffineTransform3x4 read(ByteBuffer value);
    }

    private static final class FrameResolver implements RendererApiRtFrameAssembler.FrameInputResolver {
        private final FrameSpec spec;
        private final RendererApiRtOutputResource.Output[] slots;
        private final RendererApiRtFrameDataResource.Output[] frameDataSlots;
        private final RendererApiRtFrameDataResource.Output[] geometryDataSlots;
        private final RendererApiRtGeometryArena.Frame[] geometryArenaSlots;
        private final GeometryMetadataState[] geometryMetadataStates;
        private final long[] lastUsedSequence;
        private int width = -1;
        private int height = -1;
        private long lastSequence = -1L;
        private long acceptedSceneRevision;
        private Reservation pending;

        private FrameResolver(FrameSpec spec) {
            this.spec = spec;
            this.slots = new RendererApiRtOutputResource.Output[spec.outputRingSize()];
            this.frameDataSlots = spec.frameData().isPresent()
                    ? new RendererApiRtFrameDataResource.Output[spec.outputRingSize()] : null;
            this.geometryDataSlots = spec.geometryData().isPresent()
                    ? new RendererApiRtFrameDataResource.Output[spec.outputRingSize()] : null;
            this.geometryArenaSlots = spec.geometryData().isPresent()
                    ? new RendererApiRtGeometryArena.Frame[spec.outputRingSize()] : null;
            this.geometryMetadataStates = spec.geometryData().isPresent()
                    ? new GeometryMetadataState[spec.outputRingSize()] : null;
            this.lastUsedSequence = new long[spec.outputRingSize()];
            java.util.Arrays.fill(lastUsedSequence, -1L);
        }

        @Override
        public synchronized void synchronizeRenderer(RendererDiagnostics diagnostics) {
            RendererDiagnostics checked = Objects.requireNonNull(diagnostics, "renderer diagnostics");
            long revision = checked.latestAcceptedSceneRevision();
            if (revision < 0L) {
                throw new IllegalArgumentException("renderer accepted scene revision must not be negative");
            }
            acceptedSceneRevision = revision;
        }

        @Override
        public synchronized Optional<RendererApiRtFrameAssembler.FrameInput> resolve(
                RendererApiRtFrameAssembler.FrameContext context,
                RendererApiResourceTable resources, SemanticAssetView assets) {
            RendererApiRtFrameAssembler.FrameContext checked = Objects.requireNonNull(context, "frame context");
            SemanticWorldFrame frame = checked.frame();
            Objects.requireNonNull(frame, "frame");
            Objects.requireNonNull(resources, "resources");
            Objects.requireNonNull(assets, "assets");
            if (pending != null) return Optional.empty();
            if (lastSequence >= frame.sequence()) return Optional.empty();
            // The first frame has no predecessor to wait for. Every later frame must be admitted
            // only when the host has proved that the previous trace is no longer in flight.
            boolean previousTraceComplete = lastSequence < 0L || spec.previousTraceComplete().getAsBoolean();
            int resolvedWidth;
            int resolvedHeight;
            if (width < 0) {
                resolvedWidth = frame.width();
                resolvedHeight = frame.height();
            } else {
                if (width != frame.width() || height != frame.height()) return Optional.empty();
                resolvedWidth = width;
                resolvedHeight = height;
            }
            int slotIndex = Math.toIntExact(frame.sequence() % slots.length);
            long previous = lastUsedSequence[slotIndex];
            if (previous >= 0L && frame.sequence() - previous < slots.length) return Optional.empty();
            RendererApiRtOutputResource.Output output = slots[slotIndex];
            ArrayList<BufferResource> newBuffers = new ArrayList<>(2);
            ArrayList<TextureResource> newTextures = new ArrayList<>(1);
            ArrayList<top.ceroxe.rt.renderer.api.ResourceGenerationKey> retirements = new ArrayList<>();
            if (output == null) {
                long id = Math.addExact(spec.outputResourceBaseId(), slotIndex);
                output = RendererApiRtOutputResource.create(id, resolvedWidth, resolvedHeight, spec.format(),
                        frame.sequence());
                newTextures.add(output.texture());
            }
            Map<BindingKey, List<BindingSet.Value>> bindings = spec.fixedBindings();
            ArrayList<RenderCommand> preTrace = new ArrayList<>(2);
            // A newly published storage image is accepted but has no defined contents.  Clear it
            // in this exact RT transaction so binding it as READ_WRITE_STORAGE_TEXTURE has a
            // local visibility edge without pretending a previous GPU submission completed.
            preTrace.add(new ClearColorCommand(new ResourceSlice.TextureSlice(output.view().texture(),
                    output.view().range()), new ClearColorValue(0.0f, 0.0f, 0.0f, 1.0f)));
            RendererApiRtFrameDataResource.Output frameData = null;
            if (spec.frameData().isPresent()) {
                FrameDataSpec dataSpec = spec.frameData().orElseThrow();
                RendererApiRtShaderProvider.ResolvedPipeline pipeline = checked.pipelines().getFirst();
                BindingLayoutEntry declaration = pipeline.layout().require(dataSpec.binding());
                if (declaration.arrayCount() != 1 || (declaration.type() != BindingType.UNIFORM_BUFFER
                        && declaration.type() != BindingType.READ_ONLY_STORAGE_BUFFER
                        && declaration.type() != BindingType.READ_WRITE_STORAGE_BUFFER)) {
                    throw new IllegalArgumentException("frame-data binding is not one writable RT buffer descriptor");
                }
                if (dataSpec.binding().equals(pipeline.outputBinding())
                        || dataSpec.binding().equals(pipeline.accelerationStructureBinding())) {
                    throw new IllegalArgumentException("frame-data binding conflicts with a reserved RT binding");
                }
                frameData = frameDataSlots[slotIndex];
                if (frameData == null) {
                    long id = Math.addExact(dataSpec.resourceBaseId(), slotIndex);
                    frameData = RendererApiRtFrameDataResource.create(id, dataSpec.byteSize());
                    newBuffers.add(frameData.buffer());
                }
                ByteBuffer payload = Objects.requireNonNull(dataSpec.encoder().encode(frame.view()),
                        "encoded frame-state payload");
                preTrace.add(frameData.write(payload));
                Map<BindingKey, List<BindingSet.Value>> withFrameData = new HashMap<>(bindings);
                if (withFrameData.putIfAbsent(dataSpec.binding(), List.of(new BindingSet.BufferValue(
                        frameData.buffer(), new top.ceroxe.rt.renderer.api.ByteRange(0L, dataSpec.byteSize()),
                        declaration.type()))) != null) {
                    throw new IllegalArgumentException("frame-data binding is also supplied by captured draw state");
                }
                bindings = Map.copyOf(withFrameData);
            }
                RendererApiRtFrameDataResource.Output geometryData = null;
                RendererApiRtGeometryArena.Frame arena = null;
                boolean geometryDataReplaced = false;
                GeometryMetadataState metadataState = null;
                if (spec.geometryData().isPresent()) {
                GeometryDataSpec dataSpec = spec.geometryData().orElseThrow();
                RendererApiRtShaderProvider.ResolvedPipeline pipeline = checked.pipelines().getFirst();
                RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding geometryAbi =
                        pipeline.geometryBinding().orElseThrow(() ->
                                new IllegalArgumentException("geometry-data configured without a geometry shader ABI"));
                BindingLayoutEntry declaration = pipeline.layout().require(dataSpec.binding());
                if (!dataSpec.binding().equals(geometryAbi.metadataBuffer())
                        || declaration.arrayCount() != 1
                        || declaration.type() != BindingType.READ_ONLY_STORAGE_BUFFER) {
                    throw new IllegalArgumentException("geometry-data binding differs from reflected geometry ABI");
                }
                if (dataSpec.binding().equals(pipeline.outputBinding())
                        || dataSpec.binding().equals(pipeline.accelerationStructureBinding())
                        || spec.frameData().map(FrameDataSpec::binding)
                                .map(dataSpec.binding()::equals).orElse(false)) {
                    throw new IllegalArgumentException("geometry-data binding conflicts with a reserved or frame-data binding");
                }
                if (checked.drawInputs().size() > dataSpec.maximumRecords()) {
                    throw new IllegalArgumentException("captured draw count exceeds geometry metadata capacity: "
                            + checked.drawInputs().size());
                }
                int metadataBytes = Math.multiplyExact(checked.drawInputs().size(),
                        RendererApiRtGeometryMetadata.RECORD_BYTES);
                geometryData = geometryDataSlots[slotIndex];
                if (geometryData == null || geometryData.buffer().byteSize() < metadataBytes) {
                    geometryDataReplaced = true;
                    long id = Math.addExact(dataSpec.resourceBaseId(), slotIndex);
                    int capacityRecords = Math.min(dataSpec.maximumRecords(),
                            nextPowerOfTwo(Math.max(1, checked.drawInputs().size())));
                    int capacityBytes = Math.multiplyExact(capacityRecords,
                            RendererApiRtGeometryMetadata.RECORD_BYTES);
                    ResourceVersion version = geometryData == null
                            ? ResourceVersion.initial() : nextVersion(geometryData.buffer().version());
                    geometryData = RendererApiRtFrameDataResource.create(id, version, capacityBytes);
                    newBuffers.add(geometryData.buffer());
                    if (geometryDataSlots[slotIndex] != null) {
                        retirements.add(top.ceroxe.rt.renderer.api.ResourceGenerationKey.of(
                                geometryDataSlots[slotIndex].buffer()));
                    }
                }
                arena = geometryArenaSlots[slotIndex];
                long requiredVertices = RendererApiRtGeometryArena.requiredVertexBytes(checked.geometries());
                long requiredIndices = RendererApiRtGeometryArena.requiredIndexBytes(checked.geometries());
                if (arena == null || arena.vertexBuffer().byteSize() < requiredVertices
                        || arena.indexBuffer().byteSize() < requiredIndices) {
                    long vertexCapacity = nextPowerOfTwo(requiredVertices);
                    long indexCapacity = nextPowerOfTwo(requiredIndices);
                    ResourceVersion vertexVersion = arena == null
                            ? ResourceVersion.initial() : nextVersion(arena.vertexBuffer().version());
                    ResourceVersion indexVersion = arena == null
                            ? ResourceVersion.initial() : nextVersion(arena.indexBuffer().version());
                    BufferResource vertex = RendererApiRtGeometryArena.createBuffer(
                            Math.addExact(dataSpec.vertexArenaResourceBaseId(), slotIndex), vertexVersion,
                            vertexCapacity);
                    BufferResource index = RendererApiRtGeometryArena.createBuffer(
                            Math.addExact(dataSpec.indexArenaResourceBaseId(), slotIndex), indexVersion,
                            indexCapacity);
                    if (arena != null) {
                        retirements.add(top.ceroxe.rt.renderer.api.ResourceGenerationKey.of(arena.vertexBuffer()));
                        retirements.add(top.ceroxe.rt.renderer.api.ResourceGenerationKey.of(arena.indexBuffer()));
                    }
                    arena = RendererApiRtGeometryArena.build(checked.geometries(), checked.drawInputs(),
                            vertex, index, null);
                    newBuffers.add(vertex);
                    newBuffers.add(index);
                } else {
                    arena = RendererApiRtGeometryArena.build(checked.geometries(), checked.drawInputs(),
                            arena.vertexBuffer(), arena.indexBuffer(), arena);
                }
                if (!arena.copies().isEmpty()) preTrace.addAll(arena.copies());
                GeometryMetadataState previousMetadata = geometryMetadataStates[slotIndex];
                boolean metadataChanged = geometryDataReplaced || previousMetadata == null
                        || !previousMetadata.matches(checked.geometries(), arena.placements());
                metadataState = metadataChanged
                        ? GeometryMetadataState.capture(checked.geometries(), arena.placements())
                        : previousMetadata;
                if (metadataChanged) {
                    ByteBuffer metadata = RendererApiRtGeometryMetadata.encodeArena(
                            checked.geometries(), checked.drawInputs(), arena.placements(),
                            Math.max(1, checked.drawInputs().size()));
                    preTrace.add(new top.ceroxe.rt.renderer.api.WriteBufferCommand(
                            new top.ceroxe.rt.renderer.api.ResourceSlice.BufferSlice(geometryData.buffer(),
                                    new top.ceroxe.rt.renderer.api.ByteRange(0L, metadata.remaining())),
                            new top.ceroxe.rt.renderer.api.ResourceData(metadata)));
                }
                Map<BindingKey, List<BindingSet.Value>> withGeometry = new HashMap<>(bindings);
                if (withGeometry.putIfAbsent(dataSpec.binding(), List.of(new BindingSet.BufferValue(
                        geometryData.buffer(), new top.ceroxe.rt.renderer.api.ByteRange(0L,
                                geometryData.buffer().byteSize()),
                        declaration.type()))) != null) {
                    throw new IllegalArgumentException("geometry-data binding is also supplied by fixed or captured state");
                }
                withGeometry.putIfAbsent(geometryAbi.vertexBuffer(), List.of(new BindingSet.BufferValue(
                        arena.vertexBuffer(), new top.ceroxe.rt.renderer.api.ByteRange(0L, arena.vertexBuffer().byteSize()),
                        BindingType.READ_ONLY_STORAGE_BUFFER)));
                withGeometry.putIfAbsent(geometryAbi.indexBuffer(), List.of(new BindingSet.BufferValue(
                        arena.indexBuffer(), new top.ceroxe.rt.renderer.api.ByteRange(0L, arena.indexBuffer().byteSize()),
                        BindingType.READ_ONLY_STORAGE_BUFFER)));
                bindings = Map.copyOf(withGeometry);
            }
            bindings = RendererApiRtBindingAssembler.assembleFrame(frame.draws(), checked.drawInputs(),
                    checked.pipelines(), checked.geometries(), bindings, resources);
            List<RenderCommand> preTraceCommands = List.copyOf(preTrace);
            Optional<RenderResourceTransaction> transaction = newBuffers.isEmpty() && newTextures.isEmpty()
                    ? Optional.empty() : Optional.of(new RenderResourceTransaction(frame.sequence(), newBuffers,
                            newTextures, retirements));
            RendererApiRtFrameAssembler.FrameInput result = new RendererApiRtFrameAssembler.FrameInput(output.view(),
                    spec.format(), acceptedSceneRevision, previousTraceComplete, bindings, transaction,
                    preTraceCommands);
            pending = new Reservation(frame.sequence(), slotIndex, resolvedWidth, resolvedHeight, output, frameData,
                    geometryData, arena, metadataState);
            return Optional.of(result);
        }

        @Override
        public synchronized void onResourcesAccepted(long sequence, ResourceTransactionEvidence evidence) {
            Objects.requireNonNull(evidence, "resource evidence");
            if (evidence.outcome() != ResourceTransactionEvidence.Outcome.ACCEPTED) {
                throw new IllegalArgumentException("resource acceptance callback carries a rejected outcome");
            }
            Reservation reservation = requirePending(sequence);
            publishAllocated(reservation);
            reservation.resourcesAccepted = true;
        }

        @Override
        public synchronized void onFrameAccepted(long sequence, CommandExecutionEvidence evidence) {
            Objects.requireNonNull(evidence, "command evidence");
            if (!evidence.outcome().accepted()) {
                throw new IllegalArgumentException("frame acceptance callback carries a rejected outcome");
            }
            Reservation reservation = requirePending(sequence);
            publishAllocated(reservation);
            lastUsedSequence[reservation.slotIndex] = sequence;
            if (geometryMetadataStates != null && reservation.metadataState != null) {
                geometryMetadataStates[reservation.slotIndex] = reservation.metadataState;
            }
            lastSequence = sequence;
            pending = null;
        }

        @Override
        public synchronized void onFrameRejected(long sequence, String reason) {
            Objects.requireNonNull(reason, "reason");
            Reservation reservation = pending;
            if (reservation == null || reservation.sequence != sequence) return;
            // A separately accepted resource transaction remains resident even when the later RT
            // transaction is rejected; only the unsubmitted frame-use reservation is discarded.
            if (reservation.resourcesAccepted) publishAllocated(reservation);
            pending = null;
        }

        private Reservation requirePending(long sequence) {
            Reservation reservation = pending;
            if (reservation == null || reservation.sequence != sequence) {
                throw new IllegalStateException("frame outcome does not match the pending reservation");
            }
            return reservation;
        }

        private void publishAllocated(Reservation reservation) {
            if (slots[reservation.slotIndex] == null) slots[reservation.slotIndex] = reservation.output;
            if (frameDataSlots != null && reservation.frameData != null) {
                frameDataSlots[reservation.slotIndex] = reservation.frameData;
            }
            // A capacity growth creates a successor generation with the same stable slot id.
            // The accepted successor must replace the slot's current descriptor; retaining the
            // predecessor would make the next reuse publish the same (id, version) again.
            if (geometryDataSlots != null && reservation.geometryData != null) {
                geometryDataSlots[reservation.slotIndex] = reservation.geometryData;
            }
            if (geometryArenaSlots != null && reservation.geometryArena != null) {
                geometryArenaSlots[reservation.slotIndex] = reservation.geometryArena;
            }
            if (width < 0) {
                width = reservation.width;
                height = reservation.height;
            }
        }

        private static final class Reservation {
            private final long sequence;
            private final int slotIndex;
            private final int width;
            private final int height;
            private final RendererApiRtOutputResource.Output output;
            private final RendererApiRtFrameDataResource.Output frameData;
            private final RendererApiRtFrameDataResource.Output geometryData;
            private final RendererApiRtGeometryArena.Frame geometryArena;
            private final GeometryMetadataState metadataState;
            private boolean resourcesAccepted;

            private Reservation(long sequence, int slotIndex, int width, int height,
                    RendererApiRtOutputResource.Output output, RendererApiRtFrameDataResource.Output frameData,
                    RendererApiRtFrameDataResource.Output geometryData,
                    RendererApiRtGeometryArena.Frame geometryArena, GeometryMetadataState metadataState) {
                this.sequence = sequence;
                this.slotIndex = slotIndex;
                this.width = width;
                this.height = height;
                this.output = output;
                this.frameData = frameData;
                this.geometryData = geometryData;
                this.geometryArena = geometryArena;
                this.metadataState = metadataState;
            }
        }

        /** Exact, allocation-free comparison against the last accepted metadata for one ring slot. */
        private record GeometryMetadataState(
                List<RayTracingGeometryMapper.GeometryKey> geometries,
                List<RendererApiRtGeometryArena.Placement> placements) {
            private GeometryMetadataState {
                geometries = List.copyOf(Objects.requireNonNull(geometries, "geometries"));
                placements = List.copyOf(Objects.requireNonNull(placements, "placements"));
                if (geometries.size() != placements.size()) {
                    throw new IllegalArgumentException("geometry metadata state sizes differ");
                }
            }

            private static GeometryMetadataState capture(
                    List<RayTracingGeometryMapper.MappedGeometry> geometries,
                    List<RendererApiRtGeometryArena.Placement> placements) {
                ArrayList<RayTracingGeometryMapper.GeometryKey> keys = new ArrayList<>(geometries.size());
                for (RayTracingGeometryMapper.MappedGeometry geometry : geometries) keys.add(geometry.key());
                return new GeometryMetadataState(keys, placements);
            }

            private boolean matches(List<RayTracingGeometryMapper.MappedGeometry> nextGeometries,
                    List<RendererApiRtGeometryArena.Placement> nextPlacements) {
                if (geometries.size() != nextGeometries.size()
                        || placements.size() != nextPlacements.size()) return false;
                for (int index = 0; index < geometries.size(); ++index) {
                    if (!geometries.get(index).equals(nextGeometries.get(index).key())
                            || !placements.get(index).equals(nextPlacements.get(index))) return false;
                }
                return true;
            }
        }

        private static int nextPowerOfTwo(int value) {
            if (value <= 1) return 1;
            return Integer.highestOneBit(value - 1) << 1;
        }

        private static ResourceVersion nextVersion(ResourceVersion previous) {
            Objects.requireNonNull(previous, "previous");
            return new ResourceVersion(Math.addExact(previous.value(), 1L));
        }

        private static long nextPowerOfTwo(long value) {
            if (value <= 1L) return 1L;
            long highest = Long.highestOneBit(value - 1L);
            if (highest > (1L << 30)) return value;
            return highest << 1;
        }
    }
}
