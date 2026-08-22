package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.SemanticAssetView;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.FrameCompositionPlan;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceMutationKey;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TextureView;

/**
 * Render-thread assembler for one complete captured frame.
 *
 * <p>The assembler knows only generic draw records.  A provider supplies the explicit RT shader
 * pipeline, per-draw transform/SBT metadata, output image and global binding values.  This keeps
 * material and Minecraft category decisions outside the host while still requiring every fact
 * needed by a trace to be present before a frame is accepted.</p>
 */
public final class RendererApiRtFrameAssembler implements RendererApiFrameProvider, AutoCloseable {
    private final RendererApiResourceTable resources;
    private final RendererApiRtShaderProvider shaders;
    private final DrawInputResolver drawInputs;
    private final FrameInputResolver frameInputs;
    private final GeometryResolver geometryResolver;
    private final RtAccelerationStructurePlanner blas;
    private final RtTopLevelAccelerationStructurePlanner tlas;
    /** Accepted scene projection. Geometry entries are invalidated by their exact input versions. */
    private long cachedStructureSignature = -1L;
    private List<RendererApiRtShaderProvider.ResolvedPipeline> cachedPipelines = List.of();
    private List<PipelineState> cachedSourcePipelines = List.of();
    private List<RayTracingGeometryMapper.MappedGeometry> cachedGeometries = List.of();
    private List<top.ceroxe.rt.renderer.api.AccelerationStructureResource> cachedBlasResources = List.of();
    private List<Long> cachedGeometrySignatures = List.of();
    private List<RendererApiRtShaderProvider.ResolvedPipeline> stagingPipelines = List.of();
    private List<PipelineState> stagingSourcePipelines = List.of();
    private List<RayTracingGeometryMapper.MappedGeometry> stagingGeometries = List.of();
    private List<top.ceroxe.rt.renderer.api.AccelerationStructureResource> stagingBlasResources = List.of();
    private List<Long> stagingGeometrySignatures = List.of();
    private long stagingStructureSignature = -1L;
    private String lastFailure;
    /** Sequence whose planner and frame-resolver reservations await API acceptance/rejection. */
    private long pendingSequence = -1L;
    private long stagingSequence = -1L;
    private List<RayTracingGeometryMapper.GeneratedResource> stagingGeneratedResources = List.of();
    private final Set<top.ceroxe.rt.renderer.api.RenderResourceId> publishedGeneratedResources = new HashSet<>();
    /** Resource transactions publish storage; only an accepted trace proves its setup write ran. */
    private final Set<top.ceroxe.rt.renderer.api.RenderResourceId> initializedGeneratedResources = new HashSet<>();
    private boolean closed;

    public RendererApiRtFrameAssembler(RendererApiResourceTable resources,
            RendererApiRtShaderProvider shaders, DrawInputResolver drawInputs,
            FrameInputResolver frameInputs, int maximumBlasEntries, long tlasResourceId) {
        this(resources, shaders, drawInputs, frameInputs, GeometryResolver.none(), maximumBlasEntries,
                tlasResourceId);
    }

    public RendererApiRtFrameAssembler(RendererApiResourceTable resources,
            RendererApiRtShaderProvider shaders, DrawInputResolver drawInputs,
            FrameInputResolver frameInputs, GeometryResolver geometryResolver,
            int maximumBlasEntries, long tlasResourceId) {
        this.resources = Objects.requireNonNull(resources, "resources");
        this.shaders = Objects.requireNonNull(shaders, "shaders");
        this.drawInputs = Objects.requireNonNull(drawInputs, "drawInputs");
        this.frameInputs = Objects.requireNonNull(frameInputs, "frameInputs");
        this.geometryResolver = Objects.requireNonNull(geometryResolver, "geometryResolver");
        this.blas = new RtAccelerationStructurePlanner(maximumBlasEntries);
        this.tlas = new RtTopLevelAccelerationStructurePlanner(tlasResourceId);
    }

    @Override
    public Optional<PreparedFrame> prepare(SemanticFramePackage packageFrame) {
        try {
            return prepareInternal(packageFrame);
        } catch (RuntimeException failure) {
            return reject("frame preparation failed: " + failure.getMessage());
        }
    }

    private Optional<PreparedFrame> prepareInternal(SemanticFramePackage packageFrame) {
        guard();
        Objects.requireNonNull(packageFrame, "package frame");
        SemanticWorldFrame frame = packageFrame.world();
        SemanticAssetView assets = packageFrame.assets();
        if (pendingSequence >= 0L) return rejectWithoutRollback("previous prepared frame has no outcome");
        try {
            geometryResolver.beginFrame(frame.sequence());
        } catch (RuntimeException failure) {
            return rejectWithoutRollback("geometry resolver frame slot is not reusable: " + failure.getMessage());
        }
        stagingSequence = frame.sequence();
        if (!frame.complete() || frame.draws().isEmpty()) return reject("capture is incomplete or has no draws");

        boolean structureMatches = cachedStructureSignature == frame.structureSignature()
                && cachedSourcePipelines.size() == frame.draws().size()
                && cachedPipelines.size() == frame.draws().size()
                && cachedGeometries.size() == frame.draws().size()
                && cachedBlasResources.size() == frame.draws().size();
        if (structureMatches) {
            for (int index = 0; index < frame.draws().size(); ++index) {
                // Identity is only a conservative cache admission check. A newly allocated but
                // semantically equal pipeline is re-resolved; no object identity is used as a
                // resource/material equivalence decision.
                if (cachedSourcePipelines.get(index) != frame.draws().get(index).pipeline()) {
                    structureMatches = false;
                    break;
                }
            }
        }
        ArrayList<AccelerationStructureInstance> instances = new ArrayList<>(frame.draws().size());
        ArrayList<RayTracingGeometryMapper.MappedGeometry> geometries = new ArrayList<>(frame.draws().size());
        ArrayList<RendererApiRtShaderProvider.ResolvedPipeline> resolvedPipelines =
                new ArrayList<>(frame.draws().size());
        ArrayList<DrawInput> resolvedDrawInputs = new ArrayList<>(frame.draws().size());
        ArrayList<BuildBottomLevelAccelerationStructureCommand> builds = new ArrayList<>();
        ArrayList<top.ceroxe.rt.renderer.api.AccelerationStructureResource> retirements = new ArrayList<>();
        ArrayList<RayTracingGeometryMapper.GeneratedResource> generatedResources = new ArrayList<>();
        ArrayList<Long> geometrySignatures = new ArrayList<>(frame.draws().size());
        top.ceroxe.rt.renderer.api.RayTracingPipelineState pipeline = null;
        top.ceroxe.rt.renderer.api.BindingLayout layout = null;
        RendererApiRtShaderProvider.ResolvedPipeline firstResolved = null;
        for (int index = 0; index < frame.draws().size(); ++index) {
            SemanticWorldFrame.Draw draw = frame.draws().get(index);
            RendererApiRtShaderProvider.ResolvedPipeline resolved = structureMatches
                    ? cachedPipelines.get(index) : shaders.resolve(draw.pipeline()).orElse(null);
            if (resolved == null) return reject("no explicit RT shader-pack entry for draw " + index);
            if (resolved.geometryBinding().isEmpty()) {
                return reject("draw " + index + " has no explicit RT geometry shader ABI");
            }
            if (firstResolved == null) {
                firstResolved = resolved;
                pipeline = resolved.pipeline();
                layout = resolved.layout();
            } else if (!layout.entries().equals(resolved.layout().entries())
                    || !firstResolved.outputBinding().equals(resolved.outputBinding())
                    || !firstResolved.accelerationStructureBinding().equals(resolved.accelerationStructureBinding())
                    || !firstResolved.geometryBinding().equals(resolved.geometryBinding())) {
                return reject("captured RT entries do not share one executable ABI");
            }
            OptionalLong geometrySignature = geometryResolver.cacheSignature(draw, resolved, resources);
            geometrySignatures.add(geometrySignature.isPresent() ? geometrySignature.getAsLong() : -1L);
            boolean reuseGeometry = structureMatches && geometrySignature.isPresent()
                    && cachedGeometrySignatures.size() == frame.draws().size()
                    && cachedGeometrySignatures.get(index).longValue() == geometrySignature.getAsLong();
            RayTracingGeometryMapper.MappedGeometry geometry;
            if (reuseGeometry) {
                geometry = cachedGeometries.get(index);
            } else {
                try {
                    Optional<RayTracingGeometryMapper.MappedGeometry> resolvedGeometry =
                            geometryResolver.resolve(draw, resolved, resources, assets, index);
                    geometry = resolvedGeometry.isPresent() ? resolvedGeometry.orElseThrow()
                            : RayTracingGeometryMapper.map(resources, draw, resolved.positionBinding(), assets);
                } catch (RuntimeException failure) {
                    return reject("draw " + index + " has no exact RT triangle geometry: "
                            + describeGeometryFailure(draw, resources, failure));
                }
                generatedResources.addAll(geometry.generatedResources());
            }
            RtAccelerationStructurePlanner.Plan geometryPlan;
            if (reuseGeometry) {
                geometryPlan = new RtAccelerationStructurePlanner.Plan(cachedBlasResources.get(index),
                        Optional.empty(), Optional.empty(), false);
            } else {
                try {
                    geometryPlan = blas.resolve(geometry);
                } catch (RuntimeException failure) {
                    return reject("BLAS planning failed for draw " + index + ": " + failure.getMessage());
                }
            }
            geometryPlan.build().ifPresent(builds::add);
            geometryPlan.predecessor().ifPresent(retirements::add);
            DrawInput input;
            try {
                input = drawInputs.resolve(draw, resolved, resources, assets, index).orElse(null);
            } catch (RuntimeException failure) {
                return reject("draw " + index + " has invalid transform/SBT input: "
                        + describeDrawInputFailure(draw, failure));
            }
            if (input == null) {
                return reject("draw " + index + " has no explicit transform/SBT input: "
                        + describeDrawInputFailure(draw, null));
            }
            try {
                instances.add(new AccelerationStructureInstance(geometryPlan.resource(), input.transform(),
                        input.customIndex(), input.visibilityMask(), input.shaderBindingTableRecordOffset(),
                        input.forceOpaque(), input.forceNoOpaque()));
                geometries.add(geometry);
                resolvedPipelines.add(resolved);
                resolvedDrawInputs.add(input);
            } catch (RuntimeException failure) {
                return reject("draw " + index + " has invalid RT instance metadata: " + failure.getMessage());
            }
        }
        FrameContext context = new FrameContext(frame, resolvedPipelines, resolvedDrawInputs, instances, geometries);
        stagingPipelines = List.copyOf(resolvedPipelines);
        stagingSourcePipelines = frame.draws().stream()
                .map(SemanticWorldFrame.Draw::pipeline).toList();
        stagingGeometries = List.copyOf(geometries);
        stagingBlasResources = instances.stream().map(AccelerationStructureInstance::bottomLevel).toList();
        stagingGeometrySignatures = List.copyOf(geometrySignatures);
        stagingStructureSignature = frame.structureSignature();
        FrameInput input = frameInputs.resolve(context, resources, assets).orElse(null);
        if (input == null) return reject("frame has no explicit RT output or global bindings");
        stagingGeneratedResources = List.copyOf(generatedResources);
        input = mergeGeneratedResources(frame.sequence(), input, stagingGeneratedResources);
        if (input.output().texture().usage().contains(TextureUsage.STORAGE_READ_WRITE) == false) {
            return reject("RT output does not support storage writes");
        }
        if (input.output().texture().width() < frame.width()
                || input.output().texture().height() < frame.height()) {
            return reject("RT output extent is smaller than the captured frame");
        }
        RtTopLevelAccelerationStructurePlanner.Plan tlasPlan;
        try {
            tlasPlan = tlas.resolve(instances, input.previousTraceComplete());
        } catch (RuntimeException failure) {
            return reject("TLAS planning failed: " + failure.getMessage());
        }
        tlasPlan.build().ifPresent(value -> {
            if (!value.instances().equals(instances)) throw new IllegalStateException("TLAS instances changed during assembly");
        });
        tlasPlan.predecessor().ifPresent(retirements::add);
        RendererApiRtSubmission submission;
        try {
            submission = new RendererApiRtSubmission(frame.sequence(), pipeline, layout,
                    firstResolved.outputBinding(), firstResolved.accelerationStructureBinding(), input.output(),
                    tlasPlan.resource(), tlasPlan.build(), builds, instances, input.staticBindings(),
                    frame.width(), frame.height(), 1, retirements, input.preTraceCommands());
        } catch (RuntimeException failure) {
            return reject("RT submission validation failed: " + failure.getMessage());
        }
        ResourceMutationKey output = new ResourceMutationKey(ResourceGenerationKey.of(input.output().texture()),
                frame.sequence());
        FrameCompositionRequest composition = new FrameCompositionRequest(
                List.of(new FrameCompositionPlan.Layer(output, FrameCompositionPlan.Operation.REPLACE)),
                frame.width(), frame.height(), input.format(), frame.sequence(), input.sceneRevision());
        lastFailure = null;
        pendingSequence = frame.sequence();
        stagingSequence = -1L;
        return Optional.of(new PreparedFrame(submission, composition, input.resources()));
    }

    /** Resource admission publishes newly allocated output/frame-data objects, but not frame use. */
    @Override
    public void onResourcesAccepted(PreparedFrame frame, ResourceTransactionEvidence evidence) {
        guard();
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(evidence, "evidence");
        requirePending(frame.submission().sequence());
        if (evidence.outcome() != ResourceTransactionEvidence.Outcome.ACCEPTED) {
            throw new IllegalArgumentException("resource acceptance callback carries a rejected outcome");
        }
        for (RayTracingGeometryMapper.GeneratedResource generated : stagingGeneratedResources) {
            publishedGeneratedResources.add(generated.resource().id());
        }
        frameInputs.onResourcesAccepted(frame.submission().sequence(), evidence);
    }

    /** Commits staged BLAS/TLAS identities only after the RT command was accepted. */
    @Override
    public void onTraceAccepted(PreparedFrame frame, CommandExecutionEvidence evidence) {
        guard();
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(evidence, "evidence");
        requirePending(frame.submission().sequence());
        if (!evidence.outcome().accepted()) {
            throw new IllegalArgumentException("trace acceptance callback carries a rejected outcome");
        }
        blas.commit();
        tlas.commit();
        try {
            cachedStructureSignature = stagingStructureSignature;
            cachedPipelines = stagingPipelines;
            cachedSourcePipelines = stagingSourcePipelines;
            cachedGeometries = stagingGeometries;
            cachedBlasResources = stagingBlasResources;
            cachedGeometrySignatures = stagingGeometrySignatures;
            for (RayTracingGeometryMapper.GeneratedResource generated : stagingGeneratedResources) {
                initializedGeneratedResources.add(generated.resource().id());
            }
            geometryResolver.onFrameAccepted(frame.submission().sequence());
            frameInputs.onFrameAccepted(frame.submission().sequence(), evidence);
        } finally {
            pendingSequence = -1L;
            stagingGeneratedResources = List.of();
            stagingPipelines = List.of();
            stagingSourcePipelines = List.of();
            stagingGeometries = List.of();
            stagingBlasResources = List.of();
            stagingGeometrySignatures = List.of();
            stagingStructureSignature = -1L;
        }
    }

    /** Discards all unsubmitted AS plans and output reservations. */
    @Override
    public void onFrameRejected(PreparedFrame frame, String reason) {
        guard();
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(reason, "reason");
        requirePending(frame.submission().sequence());
        try {
            geometryResolver.onFrameRejected(frame.submission().sequence());
            frameInputs.onFrameRejected(frame.submission().sequence(), reason);
        } finally {
            tlas.rollback();
            blas.rollback();
            pendingSequence = -1L;
            stagingGeneratedResources = List.of();
            stagingPipelines = List.of();
            stagingSourcePipelines = List.of();
            stagingGeometries = List.of();
            stagingBlasResources = List.of();
            stagingGeometrySignatures = List.of();
            stagingStructureSignature = -1L;
        }
    }

    private FrameInput mergeGeneratedResources(long sequence, FrameInput input,
            List<RayTracingGeometryMapper.GeneratedResource> generated) {
        if (generated.isEmpty()) return input;
        ArrayList<top.ceroxe.rt.renderer.api.BufferResource> newBuffers = new ArrayList<>();
        ArrayList<RenderCommand> writes = new ArrayList<>();
        Set<top.ceroxe.rt.renderer.api.RenderResourceId> added = new HashSet<>();
        for (RayTracingGeometryMapper.GeneratedResource value : generated) {
            boolean published = publishedGeneratedResources.contains(value.resource().id());
            boolean initialized = initializedGeneratedResources.contains(value.resource().id());
            if (initialized && !published) throw new IllegalStateException(
                    "generated resource was initialized before publication: " + value.resource().id());
            if (!published && added.add(value.resource().id())) newBuffers.add(value.resource());
            // A rejected/deferred frame may have published this buffer while never submitting
            // its WriteBufferCommand.  Reissuing that exact setup write is required until a
            // trace transaction has accepted it; publication alone is not content residency.
            if (requiresGeneratedWrite(published, initialized, value.updateEveryFrame())) {
                writes.add(new WriteBufferCommand(new ResourceSlice.BufferSlice(value.resource(),
                        value.destination()), value.data()));
            }
        }
        Optional<RenderResourceTransaction> transaction = input.resources();
        if (!newBuffers.isEmpty()) {
            ArrayList<top.ceroxe.rt.renderer.api.BufferResource> buffers = new ArrayList<>(newBuffers);
            ArrayList<top.ceroxe.rt.renderer.api.TextureResource> textures = new ArrayList<>();
            Set<top.ceroxe.rt.renderer.api.ResourceGenerationKey> retirements = Set.of();
            long revision = sequence;
            if (transaction.isPresent()) {
                RenderResourceTransaction existing = transaction.orElseThrow();
                revision = existing.revision();
                buffers.addAll(existing.buffers());
                textures.addAll(existing.textures());
                retirements = existing.retiredGenerations();
            }
            transaction = Optional.of(new RenderResourceTransaction(revision, buffers, textures, retirements));
        }
        ArrayList<RenderCommand> preTrace = new ArrayList<>(writes);
        preTrace.addAll(input.preTraceCommands());
        return new FrameInput(input.output(), input.format(), input.sceneRevision(), input.previousTraceComplete(),
                input.staticBindings(), transaction, preTrace);
    }

    /**
     * Keeps generated-resource admission distinct from its first successful content write.
     * Package-visible for the renderer lifecycle test, which verifies this state transition from the
     * renderer-facing outcome rather than from assembler implementation details.
     */
    static boolean requiresGeneratedWrite(boolean published, boolean initialized, boolean updateEveryFrame) {
        if (initialized && !published) {
            throw new IllegalArgumentException("initialized generated resource must have been published");
        }
        return !initialized || updateEveryFrame;
    }

    public String lastFailure() {
        return lastFailure;
    }

    /**
     * Keeps the first rejected draw auditable without retaining the frame or allocating a trace.
     * The API constructor intentionally uses one generic error for several invalid combinations;
     * these captured facts distinguish a missing index binding from a non-triangle range and from
     * the sealed semantic package or its resource projection lost its usage/version.
     */
    private static String describeGeometryFailure(SemanticWorldFrame.Draw draw,
            RendererApiResourceTable resources, RuntimeException failure) {
        StringBuilder detail = new StringBuilder(failure.getMessage() == null ? failure.getClass().getSimpleName()
                : failure.getMessage());
        detail.append(" [topology=").append(draw.pipeline().topology())
                .append(", indexed=").append(draw.indexed())
                .append(", indexBuffer=").append(draw.indexBuffer())
                .append(", indexEncoding=").append(draw.indexEncoding())
                .append(", firstElement=").append(draw.firstElement())
                .append(", baseVertex=").append(draw.baseVertex())
                .append(", elementCount=").append(draw.elementCount())
                .append(", instanceCount=").append(draw.instanceCount())
                .append(", firstInstance=").append(draw.firstInstance());
        if (draw.indexBuffer() != null) {
            try {
                detail.append(", indexUsage=").append(resources.buffer(draw.indexBuffer()).usage())
                        .append(", indexBytes=").append(resources.buffer(draw.indexBuffer()).byteSize())
                        .append(", indexContentVersion=").append(resources.contentVersion(draw.indexBuffer()));
            } catch (RuntimeException ignored) {
                detail.append(", indexResourceLookup=failed");
            }
        }
        detail.append(']');
        return detail.toString();
    }

    private static String describeDrawInputFailure(SemanticWorldFrame.Draw draw,
            RuntimeException failure) {
        StringBuilder detail = new StringBuilder(failure == null ? "resolver returned no mapping"
                : failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage());
        detail.append(" [pipeline=").append(draw.pipeline().label()).append(", uniforms=");
        for (int index = 0; index < draw.uniforms().size(); ++index) {
            if (index != 0) detail.append(',');
            SemanticWorldFrame.UniformBinding uniform = draw.uniforms().get(index);
            detail.append(uniform.name()).append('@').append(uniform.offset())
                    .append('+').append(uniform.length());
        }
        detail.append(']');
        return detail.toString();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (stagingSequence >= 0L) {
            geometryResolver.onFrameRejected(stagingSequence);
            frameInputs.onFrameRejected(stagingSequence, "assembler closed during frame preparation");
            stagingSequence = -1L;
        }
        if (pendingSequence >= 0L) {
            geometryResolver.onFrameRejected(pendingSequence);
            frameInputs.onFrameRejected(pendingSequence, "assembler closed before RT command outcome");
            pendingSequence = -1L;
        }
        tlas.rollback();
        blas.rollback();
        tlas.close();
        blas.close();
        stagingGeneratedResources = List.of();
    }

    private Optional<PreparedFrame> reject(String reason) {
        lastFailure = Objects.requireNonNull(reason, "reason");
        if (stagingSequence >= 0L) {
            try {
                geometryResolver.onFrameRejected(stagingSequence);
                frameInputs.onFrameRejected(stagingSequence, reason);
            } finally {
                tlas.rollback();
                blas.rollback();
                stagingSequence = -1L;
                stagingGeneratedResources = List.of();
            }
        }
        return Optional.empty();
    }

    private Optional<PreparedFrame> rejectWithoutRollback(String reason) {
        lastFailure = Objects.requireNonNull(reason, "reason");
        return Optional.empty();
    }

    private void requirePending(long sequence) {
        if (pendingSequence != sequence) {
            throw new IllegalStateException("RT frame outcome does not match the pending preparation");
        }
    }

    private void guard() {
        if (closed) throw new IllegalStateException("RT frame assembler is closed");
    }

    @FunctionalInterface
    public interface DrawInputResolver {
        Optional<DrawInput> resolve(SemanticWorldFrame.Draw draw,
                RendererApiRtShaderProvider.ResolvedPipeline pipeline,
                RendererApiResourceTable resources, SemanticAssetView assets, int drawIndex);
    }

    public interface GeometryResolver {
        /** Returns the exact source-version key for geometry, or empty when it is not cacheable. */
        default OptionalLong cacheSignature(SemanticWorldFrame.Draw draw,
                RendererApiRtShaderProvider.ResolvedPipeline pipeline,
                RendererApiResourceTable resources) {
            return OptionalLong.empty();
        }

        default void beginFrame(long sequence) {
        }

        default void onFrameAccepted(long sequence) {
        }

        default void onFrameRejected(long sequence) {
        }

        Optional<RayTracingGeometryMapper.MappedGeometry> resolve(SemanticWorldFrame.Draw draw,
                RendererApiRtShaderProvider.ResolvedPipeline pipeline,
                RendererApiResourceTable resources, SemanticAssetView assets, int drawIndex);

        static GeometryResolver none() {
            return new GeometryResolver() {
                @Override
                public OptionalLong cacheSignature(SemanticWorldFrame.Draw draw,
                        RendererApiRtShaderProvider.ResolvedPipeline pipeline,
                        RendererApiResourceTable resources) {
                    long value = 0xcbf29ce484222325L;
                    for (SemanticWorldFrame.BufferBinding binding : draw.vertexBuffers()) {
                        value = mix(value, binding.resource().value());
                        value = mix(value, resources.contentVersion(binding.resource()));
                        value = mix(value, binding.offset());
                        value = mix(value, binding.length());
                    }
                    if (draw.indexBuffer() != null) {
                        value = mix(value, draw.indexBuffer().value());
                        value = mix(value, resources.contentVersion(draw.indexBuffer()));
                        value = mix(value, draw.firstElement());
                        value = mix(value, draw.elementCount());
                    }
                    return OptionalLong.of(mix(value, draw.indexed() ? 1L : 0L));
                }

                @Override
                public Optional<RayTracingGeometryMapper.MappedGeometry> resolve(
                        SemanticWorldFrame.Draw draw,
                        RendererApiRtShaderProvider.ResolvedPipeline pipeline,
                        RendererApiResourceTable resources, SemanticAssetView assets, int drawIndex) {
                    return Optional.empty();
                }
            };
        }

        private static long mix(long value, long component) {
            return (value ^ component) * 0x100000001b3L;
        }
    }


    @FunctionalInterface
    public interface FrameInputResolver {
                Optional<FrameInput> resolve(FrameContext context, RendererApiResourceTable resources,
                SemanticAssetView assets);

        /**
         * Synchronizes renderer-owned timeline facts before resolving the next captured frame.
         * Capture sequence and retained-scene revision are independent clocks; implementations
         * must never infer one from the other.
         */
        default void synchronizeRenderer(RendererDiagnostics diagnostics) {
            Objects.requireNonNull(diagnostics, "renderer diagnostics");
        }

        default void onResourcesAccepted(long sequence, ResourceTransactionEvidence evidence) {
        }

        default void onFrameAccepted(long sequence, CommandExecutionEvidence evidence) {
        }

        default void onFrameRejected(long sequence, String reason) {
        }
    }

    /**
     * All generic facts required to assemble the non-reserved binding set for one trace.
     * Multiple captured raster pipelines may share a single explicit RT ABI; preserving every
     * resolved mapping here prevents the first draw from accidentally defining another draw's
     * texture or uniform interpretation.
     */
    public record FrameContext(SemanticWorldFrame frame,
            List<RendererApiRtShaderProvider.ResolvedPipeline> pipelines,
            List<DrawInput> drawInputs, List<AccelerationStructureInstance> instances,
            List<RayTracingGeometryMapper.MappedGeometry> geometries) {
        public FrameContext {
            frame = Objects.requireNonNull(frame, "frame");
            pipelines = List.copyOf(Objects.requireNonNull(pipelines, "pipelines"));
            drawInputs = List.copyOf(Objects.requireNonNull(drawInputs, "drawInputs"));
            instances = List.copyOf(Objects.requireNonNull(instances, "instances"));
            geometries = List.copyOf(Objects.requireNonNull(geometries, "geometries"));
            if (pipelines.isEmpty() || pipelines.size() != frame.draws().size()
                    || drawInputs.size() != frame.draws().size() || instances.size() != frame.draws().size()
                    || geometries.size() != frame.draws().size()) {
                throw new IllegalArgumentException("frame RT context does not cover every captured draw");
            }
        }
    }

    public record DrawInput(AffineTransform3x4 transform, int customIndex, int visibilityMask,
            int shaderBindingTableRecordOffset, boolean forceOpaque, boolean forceNoOpaque) {
        public DrawInput {
            transform = Objects.requireNonNull(transform, "transform");
            if (customIndex < 0 || visibilityMask < 0 || visibilityMask > 0xff
                    || shaderBindingTableRecordOffset < 0) {
                throw new IllegalArgumentException("invalid RT instance metadata");
            }
            if (forceOpaque && forceNoOpaque) throw new IllegalArgumentException("opaque flags conflict");
        }
    }

    public record FrameInput(TextureView output, FrameOutputFormat format, long sceneRevision,
            boolean previousTraceComplete,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings,
            Optional<RenderResourceTransaction> resources,
            List<? extends RenderCommand> preTraceCommands) {
        public FrameInput {
            output = Objects.requireNonNull(output, "output");
            format = Objects.requireNonNull(format, "format");
            if (sceneRevision < 0L) throw new IllegalArgumentException("scene revision must not be negative");
            Objects.requireNonNull(staticBindings, "staticBindings");
            resources = Objects.requireNonNull(resources, "resources");
            preTraceCommands = List.copyOf(Objects.requireNonNull(preTraceCommands, "preTraceCommands"));
            HashMap<BindingKey, List<BindingSet.Value>> copied = new HashMap<>();
            staticBindings.forEach((key, values) -> copied.put(Objects.requireNonNull(key, "binding key"),
                    List.copyOf(Objects.requireNonNull(values, "binding values"))));
            staticBindings = Map.copyOf(copied);
        }

        public FrameInput(TextureView output, FrameOutputFormat format, long sceneRevision,
                boolean previousTraceComplete,
                Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings) {
            this(output, format, sceneRevision, previousTraceComplete, staticBindings, Optional.empty(), List.of());
        }

        public FrameInput(TextureView output, FrameOutputFormat format, long sceneRevision,
                boolean previousTraceComplete,
                Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings,
                Optional<RenderResourceTransaction> resources) {
            this(output, format, sceneRevision, previousTraceComplete, staticBindings, resources, List.of());
        }
    }
}
