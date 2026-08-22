package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticAssetView;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;
import top.ceroxe.rt.renderer.api.RenderResource;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.CopyBufferCommand;
import top.ceroxe.rt.renderer.api.CopyBufferToTextureCommand;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;
import top.ceroxe.rt.renderer.api.WriteTextureCommand;

/** Shared execution path from completed semantic data to RT composition evidence. */
final class RendererApiExecutionPath implements AutoCloseable {
    private final RendererApiSession session;
    private final RendererApiFrameProvider frames;
    private final RendererApiResourceTable workerResources;
    private final RendererApiExecutionWorker worker;
    /** Worker-confined publication state for resources whose command is still retryable. */
    private final Set<ResourceGenerationKey> publishedProjectedGenerations = new HashSet<>();
    /** The worker advances this cursor one externally observable phase at a time. */
    private WorkCursor cursor;

    RendererApiExecutionPath(RendererApiSession session, RendererApiFrameProvider frames) {
        this.session = Objects.requireNonNull(session, "session");
        this.frames = Objects.requireNonNull(frames, "frames");
        workerResources = new RendererApiResourceTable(session.projector().resources().maximumResources());
        worker = new RendererApiExecutionWorker(this::process);
    }

    /** Performs the explicit semantic ownership lift at the host terminal boundary. */
    /** Accepts only the sealed G2 package; backend state is reconstructed at the boundary. */
    void offer(SemanticFramePackage frame) {
        Objects.requireNonNull(frame, "frame");
        SemanticWorldFrame world = frame.world();
        SemanticAssetView liveAssets = frame.assets();
        List<SemanticContentSlice> requested = new ArrayList<>();
        Set<SemanticResourceId> requiredResources = new HashSet<>();
        for (SemanticWorldFrame.Draw draw : world.draws()) {
            for (SemanticWorldFrame.BufferBinding vertex : draw.vertexBuffers()) {
                requiredResources.add(vertex.resource());
                requested.add(requiredVertexSlice(draw, vertex, liveAssets));
            }
            if (draw.indexBuffer() != null) {
                requiredResources.add(draw.indexBuffer());
                int indexBytes = draw.indexEncoding() == null ? 0 : draw.indexEncoding().bytes();
                if (indexBytes > 0) {
                    long indexOffset = Math.multiplyExact((long) draw.firstElement(), indexBytes);
                    long indexLength = Math.multiplyExact((long) draw.elementCount(), indexBytes);
                    requested.add(new SemanticContentSlice(draw.indexBuffer(), 0, indexOffset, indexLength));
                }
            }
            for (SemanticWorldFrame.UniformBinding uniform : draw.uniforms()) {
                requested.add(new SemanticContentSlice(uniform.resource(), 0, uniform.offset(), uniform.length()));
                requiredResources.add(uniform.resource());
            }
            for (SemanticWorldFrame.TextureBinding texture : draw.textures()) {
                requiredResources.add(texture.textureView());
                requiredResources.add(texture.sampler());
            }
        }
        // Validate the ownership contract before pinning pages.  The provider may later read a
        // sub-range (for example a matrix inside a UBO), but every byte it can legally reach
        // must be known at this boundary.  Reporting the exact missing slice makes a failed
        // admission actionable and prevents a generic "unknown bytes" error from hiding the
        // real capture-chain defect.
        for (SemanticContentSlice slice : requested) {
            if (!liveAssets.hasKnownContent(slice)) {
                throw new IllegalStateException("captured frame requires unknown source content: "
                        + slice + ", ownedBytes=" + liveAssets.ownedBytes());
            }
        }
        worker.offer(new RendererApiExecutionWorker.Work(frame));
    }

    /**
     * Computes the byte range a draw can actually address from one vertex binding.  A GL binding
     * commonly names a large reusable arena (128 MiB in the smoke world), while the draw consumes
     * only a few records.  Requiring the arena tail would make unknown-but-never-read pages a
     * permanent admission failure.  Indexed draws first use their already-owned index slice to
     * find the highest referenced record; if that evidence is unavailable the frame remains
     * fail-closed with the exact index slice in the exception.
     */
    private static SemanticContentSlice requiredVertexSlice(SemanticWorldFrame.Draw draw,
            SemanticWorldFrame.BufferBinding binding, SemanticAssetView assets) {
        PipelineState.VertexBinding layoutBinding = draw.pipeline().vertexBindings().stream()
                .filter(value -> value.slot() == binding.slot()).findFirst().orElse(null);
        if (layoutBinding == null || layoutBinding.layout().stepRate() != 0) {
            return new SemanticContentSlice(binding.resource(), 0, binding.offset(), binding.length());
        }
        int stride = layoutBinding.layout().stride();
        if (stride <= 0) {
            return new SemanticContentSlice(binding.resource(), 0, binding.offset(), binding.length());
        }
        long firstRecord = draw.indexed() ? draw.baseVertex() : draw.firstElement();
        long recordCount = draw.elementCount();
        if (draw.indexed()) {
            recordCount = Math.addExact(maxReferencedIndex(draw, assets), 1L);
        }
        long rangeOffset = Math.addExact(binding.offset(), Math.multiplyExact(firstRecord, (long) stride));
        long rangeLength = Math.multiplyExact(recordCount, (long) stride);
        long bindingEnd = Math.addExact(binding.offset(), binding.length());
        if (rangeOffset > bindingEnd || rangeLength > bindingEnd - rangeOffset) {
            throw new IllegalStateException("draw vertex range exceeds captured binding: resource="
                    + binding.resource() + ", binding=" + binding.offset() + "+" + binding.length()
                    + ", required=" + rangeOffset + "+" + rangeLength);
        }
        return new SemanticContentSlice(binding.resource(), 0, rangeOffset, rangeLength);
    }

    private static long maxReferencedIndex(SemanticWorldFrame.Draw draw, SemanticAssetView assets) {
        if (!draw.indexed() || draw.indexBuffer() == null || draw.indexEncoding() == null) {
            throw new IllegalStateException("indexed draw has no complete index contract");
        }
        int indexBytes = draw.indexEncoding().bytes();
        long indexOffset = Math.multiplyExact((long) draw.firstElement(), indexBytes);
        long indexLength = Math.multiplyExact((long) draw.elementCount(), indexBytes);
        SemanticContentSlice slice = new SemanticContentSlice(draw.indexBuffer(), 0, indexOffset, indexLength);
        if (!assets.hasKnownContent(slice)) {
            throw new IllegalStateException("indexed draw requires unknown source content: " + slice);
        }
        if (indexLength > Integer.MAX_VALUE) {
            throw new IllegalStateException("indexed draw index slice is too large to inspect: " + slice);
        }
        ByteBuffer bytes = ByteBuffer.allocate(Math.toIntExact(indexLength)).order(ByteOrder.LITTLE_ENDIAN);
        assets.readKnown(slice, bytes);
        bytes.flip();
        long maximum = 0L;
        for (int index = 0; index < draw.elementCount(); ++index) {
            long value = draw.indexEncoding() == top.ceroxe.mcvulkanrt.semantic.SemanticDrawState.IndexEncoding.UINT16
                    ? Short.toUnsignedLong(bytes.getShort()) : Integer.toUnsignedLong(bytes.getInt());
            maximum = Math.max(maximum, value);
        }
        return maximum;
    }

    RendererApiExecutionWorker.Result completed() {
        return worker.completed();
    }

    boolean canAcceptFrame() {
        return worker.canAcceptFrame();
    }

    void acknowledge(RendererApiExecutionWorker.Result result) {
        if (cursor != null && cursor.work.equals(result.work())) cursor = null;
        worker.acknowledgeCompleted(result);
    }

    boolean resume(RendererApiExecutionWorker.Result result) {
        return worker.resume(result);
    }

    private RendererApiExecutionWorker.Result process(RendererApiExecutionWorker.Work work) {
        if (cursor == null || !cursor.work.equals(work)) cursor = new WorkCursor(work);
        String outcome = "failed";
        try {
            RendererApiExecutionWorker.Result result = advance(cursor);
            outcome = result.state().name();
            return result;
        } catch (RuntimeException failure) {
            if (cursor.prepared != null && !cursor.traceAccepted && !cursor.reservationFinalized) {
                try {
                    frames.onFrameRejected(cursor.prepared, "execution worker failed before trace acceptance: " + failure);
                } catch (RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            cursor = null;
            return RendererApiExecutionWorker.Result.failure(work, "execution worker failed: " + failure);
        } finally {
            RendererApiStageEvent.commit(work, cursor == null ? "unknown" : cursor.phase.name(), outcome,
                    cursor == null ? "" : cursor.lastReason, worker.queueDepth());
        }
    }

    /** One cooperative phase. Waiting never sleeps on the worker; host-present resumes it later. */
    private RendererApiExecutionWorker.Result advance(WorkCursor state) {
        RendererApiExecutionWorker.Work work = state.work;
        switch (state.phase) {
            case PUBLISH -> {
                session.projector().reapCompletedRetirements();
                workerResources.replaceWith(RendererApiResourceTable.fromSemanticSnapshots(
                        work.frame().world().resources(), workerResources.maximumResources()));
                RendererApiExecutionBatch batch = session.pendingExecutionBatch(work.frame());
                if (batch != null) {
                    validateCapturedProjection(work.frame(), batch);
                    RenderResourceTransaction unpublished = unpublishedResources(batch.resourceTransaction());
                    if (!unpublished.buffers().isEmpty() || !unpublished.textures().isEmpty()) {
                        ResourceTransactionEvidence published = session.submitProviderResources(unpublished);
                        if (published.outcome() != ResourceTransactionEvidence.Outcome.ACCEPTED) {
                            return failure(work, "captured resource publication rejected: " + published.detail());
                        }
                        markPublished(unpublished);
                        session.projector().acknowledgeChangedResources(batch.changedResources());
                    }
                    while (state.projectedCommandIndex < batch.commands().size()) {
                        RenderCommand command = batch.commands().get(state.projectedCommandIndex);
                        if (state.projected != null) {
                            state.projected = session.renderer().commandExecutionEvidence(
                                    state.projected.transactionSequence()).orElse(state.projected);
                            if (!state.projected.outcome().recorded()) {
                                if (retryableProjection(state.projected)) {
                                    state.lastReason = "captured resource command deferred: "
                                            + state.projected.detail() + " command="
                                            + command.getClass().getSimpleName() + " index="
                                            + state.projectedCommandIndex;
                                    state.projected = null;
                                    return waiting(work, state, RendererApiExecutionWorker.State.WAITING_RESOURCE);
                                }
                                return failure(work, "captured resource command rejected: "
                                        + state.projected.detail());
                            }
                            if (projectedRead(command) && !state.projected.outcome().gpuCompleted()) {
                                state.lastReason = "captured resource read command is not GPU-complete";
                                return waiting(work, state, RendererApiExecutionWorker.State.WAITING_RESOURCE);
                            }
                            state.projected = null;
                            ++state.projectedCommandIndex;
                            continue;
                        }
                        CommandExecutionEvidence projected = session.submitProjectedCommand(
                                materializeProjectedCommand(command, work.frame().assets()));
                        if (!projected.outcome().accepted()) {
                            if (retryableProjection(projected)) {
                                state.lastReason = "captured resource command deferred: " + projected.detail()
                                        + " command=" + command.getClass().getSimpleName() + " index="
                                        + state.projectedCommandIndex;
                                return waiting(work, state, RendererApiExecutionWorker.State.WAITING_RESOURCE);
                            }
                            return failure(work, "captured resource command rejected: " + projected.detail());
                        }
                        state.projected = projected;
                        state.lastProjectedSequence = projected.transactionSequence();
                        if (!projectedRead(command) && projected.outcome().recorded()) {
                            state.projected = null;
                            ++state.projectedCommandIndex;
                        } else {
                            return waiting(work, state, RendererApiExecutionWorker.State.WAITING_RESOURCE);
                        }
                    }
                    if (!batch.commands().isEmpty()) {
                        session.projector().acknowledgeCommandBatch(batch, state.lastProjectedSequence);
                    } else {
                        session.projector().acknowledgeResourceBatch(batch);
                    }
                    publishedProjectedGenerations.clear();
                }
                state.phase = Phase.PREPARE;
                // Publication is a short metadata transaction. Continue directly to preparation
                // so the first waiting result always carries a valid provider frame cursor.
                return advance(state);
            }
            case PREPARE -> {
                if (!work.frame().complete()) return failure(work, "capture rejected: "
                        + work.frame().world().rejection());
                frames.beforePrepare(session.renderer());
                state.prepared = frames.prepare(work.frame()).orElse(null);
                if (state.prepared == null) {
                    String reason = frames.lastFailure();
                    return failure(work, reason == null ? "provider did not produce an exact RT frame" : reason);
                }
                if (state.prepared.submission().sequence() != work.frame().sequence()
                        || state.prepared.submission().width() != work.frame().width()
                        || state.prepared.submission().height() != work.frame().height()
                        || state.prepared.composition().frameSequence() != work.frame().sequence()) {
                    return reject(work, state.prepared, "provider returned a different capture sequence or extent");
                }
                state.phase = Phase.RESOURCES;
                return waiting(work, state, RendererApiExecutionWorker.State.WAITING_RESOURCE);
            }
            case RESOURCES -> {
                if (!state.resourcesAccepted && state.prepared.resources().isPresent()) {
                    ResourceTransactionEvidence resources = session.submitProviderResources(state.prepared.resources().orElseThrow());
                    if (resources.outcome() != ResourceTransactionEvidence.Outcome.ACCEPTED) {
                        state.reservationFinalized = true;
                        frames.onFrameRejected(state.prepared, resources.detail());
                        return failure(work, "provider resource transaction rejected: " + resources.detail());
                    }
                    frames.onResourcesAccepted(state.prepared, resources);
                }
                state.resourcesAccepted = true;
                state.phase = Phase.READINESS;
                return waiting(work, state, RendererApiExecutionWorker.State.WAITING_RESOURCE);
            }
            case READINESS -> {
                // Provider-owned completion trackers are render-backend specific. Refresh them
                // before every readiness decision; otherwise splitting the old polling loop into
                // phases would permanently observe the stale ACCEPTED state.
                frames.beforePrepare(session.renderer());
                Optional<String> unreadable = session.firstUnreadableGeneration(state.prepared.submission());
                if (unreadable.isPresent()) {
                    state.lastReason = unreadable.orElseThrow();
                    return waiting(work, state, RendererApiExecutionWorker.State.WAITING_RESOURCE);
                }
                state.lastReason = "all required resource generations GPU_READY";
                state.phase = Phase.TRACE;
                return waiting(work, state, RendererApiExecutionWorker.State.WAITING_TRACE);
            }
            case TRACE -> {
                CommandExecutionEvidence trace = session.submitRayTracing(state.prepared.submission());
                if (!trace.outcome().accepted()) {
                    state.reservationFinalized = true;
                    frames.onFrameRejected(state.prepared, trace.detail());
                    return failure(work, "RT command rejected: " + trace.detail());
                }
                state.trace = trace;
                state.traceAccepted = state.reservationFinalized = true;
                frames.onTraceAccepted(state.prepared, trace);
                state.phase = Phase.OUTPUT;
                return waiting(work, state, RendererApiExecutionWorker.State.WAITING_TRACE);
            }
            case OUTPUT -> {
                state.trace = session.renderer().commandExecutionEvidence(state.trace.transactionSequence()).orElse(state.trace);
                if (state.trace.outcome() == CommandExecutionEvidence.Outcome.REJECTED
                        || state.trace.outcome() == CommandExecutionEvidence.Outcome.BLOCKED) {
                    return failure(work, "RT output transaction failed: " + state.trace.detail());
                }
                if (!state.trace.outcome().outputProduced()) {
                    return waiting(work, state, RendererApiExecutionWorker.State.WAITING_TRACE);
                }
                state.request = frames.compositionFor(state.prepared, state.trace);
                state.phase = Phase.COMPOSITION;
                return waiting(work, state, RendererApiExecutionWorker.State.WAITING_COMPOSITION);
            }
            case COMPOSITION -> {
                if (state.composition == null) state.composition = session.composeFrame(state.request);
                else state.composition = session.compositionEvidence(state.request.frameSequence());
                if (state.composition.outcome() == FrameCompositionEvidence.Outcome.REJECTED) {
                    return failure(work, "RT composition rejected: " + state.composition.detail());
                }
                if (state.composition.outcome() != FrameCompositionEvidence.Outcome.GPU_COMPLETED) {
                    return waiting(work, state, RendererApiExecutionWorker.State.WAITING_COMPOSITION);
                }
                RendererApiExecutionWorker.Continuation continuation = new RendererApiExecutionWorker.Continuation(
                        work, state.prepared, state.trace, state.request);
                return new RendererApiExecutionWorker.Result(RendererApiExecutionWorker.State.COMPLETED,
                        work, continuation, state.composition, null);
            }
            default -> throw new IllegalStateException("unknown execution phase: " + state.phase);
        }
    }

    /**
     * The projector is a backend-side staging ledger, not a second frame source.  A package can
     * only consume a batch whose terminal submit belongs to that package and whose changed
     * resources were present in the same captured semantic interval.  This check keeps the
     * unavoidable API staging state fail-closed when a host callback is reordered or a stale batch
     * survives a rejected world interval.
     */
    private static void validateCapturedProjection(SemanticFramePackage frame,
            RendererApiExecutionBatch batch) {
        boolean submitMatches = frame.submissions().stream()
                .anyMatch(value -> value.submitIndex() == batch.submitIndex());
        if (!submitMatches) {
            throw new IllegalStateException("projected command batch does not belong to captured frame: submit="
                    + batch.submitIndex() + " frame=" + frame.sequence());
        }
        Set<SemanticResourceId> captured = new HashSet<>(frame.world().resources().keySet());
        for (SemanticFramePackage.Event event : frame.events()) {
            for (Object value : event.values()) {
                if (value instanceof SemanticResourceId id) captured.add(id);
                else if (value instanceof SemanticContentSlice slice) captured.add(slice.resource());
                else if (value instanceof top.ceroxe.mcvulkanrt.semantic.SemanticBufferSlice slice) {
                    captured.add(slice.buffer());
                } else if (value instanceof top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion region) {
                    captured.add(region.texture());
                }
            }
        }
        for (SemanticResourceId id : batch.changedResources().keySet()) {
            if (!captured.contains(id)) {
                throw new IllegalStateException("projected resource is absent from captured semantic frame: " + id);
            }
        }
    }

    private RendererApiExecutionWorker.Result waiting(RendererApiExecutionWorker.Work work, WorkCursor state,
            RendererApiExecutionWorker.State resultState) {
        return new RendererApiExecutionWorker.Result(resultState, work,
                new RendererApiExecutionWorker.Continuation(work, state.prepared, state.trace, state.request), null, null);
    }

    private RendererApiExecutionWorker.Result failure(RendererApiExecutionWorker.Work work, String reason) {
        if (cursor != null && cursor.prepared != null && !cursor.traceAccepted && !cursor.reservationFinalized) {
            frames.onFrameRejected(cursor.prepared, reason);
        }
        cursor = null;
        return RendererApiExecutionWorker.Result.failure(work, reason);
    }

    private RendererApiExecutionWorker.Result reject(RendererApiExecutionWorker.Work work,
            RendererApiFrameProvider.PreparedFrame prepared, String reason) {
        frames.onFrameRejected(prepared, reason);
        return RendererApiExecutionWorker.Result.failure(work, reason);
    }

    /** Publishes only generations not already admitted by a retry of an earlier aggregate. */
    private RenderResourceTransaction unpublishedResources(RenderResourceTransaction transaction) {
        ArrayList<top.ceroxe.rt.renderer.api.BufferResource> buffers = new ArrayList<>();
        ArrayList<top.ceroxe.rt.renderer.api.TextureResource> textures = new ArrayList<>();
        for (top.ceroxe.rt.renderer.api.BufferResource buffer : transaction.buffers()) {
            if (!publishedProjectedGenerations.contains(ResourceGenerationKey.of(buffer))) buffers.add(buffer);
        }
        for (top.ceroxe.rt.renderer.api.TextureResource texture : transaction.textures()) {
            if (!publishedProjectedGenerations.contains(ResourceGenerationKey.of(texture))) textures.add(texture);
        }
        return new RenderResourceTransaction(0L, buffers, textures, List.of());
    }

    private void markPublished(RenderResourceTransaction transaction) {
        for (RenderResource buffer : transaction.buffers()) {
            publishedProjectedGenerations.add(ResourceGenerationKey.of(buffer));
        }
        for (RenderResource texture : transaction.textures()) {
            publishedProjectedGenerations.add(ResourceGenerationKey.of(texture));
        }
    }

    private static boolean projectedRead(RenderCommand command) {
        // CPU-backed buffer uploads and buffer-to-texture uploads are materialized into direct
        // writes below, so their source has no GPU-read dependency.  Waiting for a GPU-complete
        // fence on those writes can deadlock the first RT frame when the backend keeps an upload
        // fence open until a later consumer.  Only commands that still read a GPU-owned source
        // retain the stronger completion gate; all writes remain serialized and must be recorded
        // before the next command is submitted.
        return command instanceof top.ceroxe.rt.renderer.api.CopyTextureRegionCommand
                || command instanceof top.ceroxe.rt.renderer.api.CopyTextureToBufferCommand;
    }

    private static SemanticContentSlice semanticSlice(
            top.ceroxe.rt.renderer.api.ResourceSlice.BufferSlice slice) {
        return new SemanticContentSlice(new SemanticResourceId(slice.resource().id().value()), 0,
                slice.range().offsetBytes(), slice.range().lengthBytes());
    }

    /** Replaces GPU-copy commands whose source is already owned CPU content with direct writes. */
    private static RenderCommand materializeProjectedCommand(RenderCommand command, SemanticAssetView assets) {
        if (command instanceof CopyBufferCommand copy) {
            SemanticContentSlice source = semanticSlice(copy.source());
            if (source.length() > Integer.MAX_VALUE) {
                throw new IllegalStateException("projected copy source exceeds API byte-buffer limit: " + source);
            }
            ByteBuffer bytes = ByteBuffer.allocate(Math.toIntExact(source.length())).order(ByteOrder.LITTLE_ENDIAN);
            assets.readKnown(source, bytes);
            bytes.flip();
            return new WriteBufferCommand(copy.destination(), new ResourceData(bytes));
        }
        if (command instanceof CopyBufferToTextureCommand copy) {
            SemanticContentSlice source = semanticSlice(copy.source());
            if (source.length() > Integer.MAX_VALUE) {
                throw new IllegalStateException("projected texture-copy source exceeds API byte-buffer limit: " + source);
            }
            ByteBuffer bytes = ByteBuffer.allocate(Math.toIntExact(source.length())).order(ByteOrder.LITTLE_ENDIAN);
            assets.readKnown(source, bytes);
            bytes.flip();
            return new WriteTextureCommand(copy.destination(), copy.destinationOrigin(), copy.extent(),
                    copy.sourceLayout(), new ResourceData(bytes));
        }
        return command;
    }

    private static boolean retryableProjection(CommandExecutionEvidence evidence) {
        return evidence.outcome() == CommandExecutionEvidence.Outcome.BLOCKED
                || evidence.reason() == CommandExecutionEvidence.Reason.RESOURCE_NOT_RESIDENT
                || evidence.reason() == CommandExecutionEvidence.Reason.SYNCHRONIZATION_FAILED
                || evidence.detail().contains("not GPU-ready");
    }

    private enum Phase { PUBLISH, PREPARE, RESOURCES, READINESS, TRACE, OUTPUT, COMPOSITION }

    private static final class WorkCursor {
        private final RendererApiExecutionWorker.Work work;
        private Phase phase = Phase.PUBLISH;
        private RendererApiFrameProvider.PreparedFrame prepared;
        private CommandExecutionEvidence trace;
        private CommandExecutionEvidence projected;
        private int projectedCommandIndex;
        private long lastProjectedSequence = -1L;
        private FrameCompositionRequest request;
        private FrameCompositionEvidence composition;
        private boolean resourcesAccepted;
        private boolean reservationFinalized;
        private boolean traceAccepted;
        private String lastReason = "";

        private WorkCursor(RendererApiExecutionWorker.Work work) {
            this.work = Objects.requireNonNull(work, "work");
        }
    }

    @Override
    public void close() {
        worker.close();
    }
}
