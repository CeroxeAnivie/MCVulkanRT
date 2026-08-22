package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.ContentPromotion;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.RenderPassState;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandSinkLifecycle;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;
import top.ceroxe.rt.renderer.api.BeginRenderPassCommand;
import top.ceroxe.rt.renderer.api.BindBindingSetCommand;
import top.ceroxe.rt.renderer.api.BindGraphicsPipelineCommand;
import top.ceroxe.rt.renderer.api.BindIndexBufferCommand;
import top.ceroxe.rt.renderer.api.BindVertexBufferCommand;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.ClearValue;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.CopyBufferCommand;
import top.ceroxe.rt.renderer.api.CopyBufferToTextureCommand;
import top.ceroxe.rt.renderer.api.CopyTextureRegionCommand;
import top.ceroxe.rt.renderer.api.DrawCommand;
import top.ceroxe.rt.renderer.api.DrawIndexedCommand;
import top.ceroxe.rt.renderer.api.EndRenderPassCommand;
import top.ceroxe.rt.renderer.api.IndirectDrawCommand;
import top.ceroxe.rt.renderer.api.IndexFormat;
import top.ceroxe.rt.renderer.api.LoadOp;
import top.ceroxe.rt.renderer.api.RenderAttachment;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.RenderPassDescriptor;
import top.ceroxe.rt.renderer.api.RenderResource;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.SamplerState;
import top.ceroxe.rt.renderer.api.ScissorRectangle;
import top.ceroxe.rt.renderer.api.SetScissorCommand;
import top.ceroxe.rt.renderer.api.SetViewportCommand;
import top.ceroxe.rt.renderer.api.StoreOp;
import top.ceroxe.rt.renderer.api.TextureAspect;
import top.ceroxe.rt.renderer.api.TextureDataLayout;
import top.ceroxe.rt.renderer.api.TextureExtent;
import top.ceroxe.rt.renderer.api.TextureOrigin;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.TextureSubresourceRange;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;
import top.ceroxe.rt.renderer.api.WriteTextureCommand;
import top.ceroxe.rt.renderer.api.ClearColorCommand;
import top.ceroxe.rt.renderer.api.ClearColorValue;
import top.ceroxe.rt.renderer.api.ClearDepthStencilCommand;

/**
 * Synchronous projection of the captured semantic stream into RendererAPI's generic command lane.
 *
 * <p>This class intentionally has no Minecraft content knowledge. It preserves command order and
 * resource generations, performs the single ownership lift required by the API's immutable
 * upload values, and refuses any input for which the API contract cannot be proven exact. It is
 * render-thread confined and retains only the current submission plus bounded resource metadata.</p>
 */
public final class RendererCommandProjector implements SemanticCommandSink, SemanticCommandSinkLifecycle, AutoCloseable {
    /** One world window may contain many native submits; retain only their bounded immutable API batches. */
    private static final int MAXIMUM_PENDING_BATCHES = 512;
    private final Renderer renderer;
    private final OwnedSemanticAssets assets;
    private final RendererApiResourceTable resources;
    private final RendererApiShaderProvider shaders;
    private final RtProjectionLedger ledger;
    private final boolean resourceOnly;
    private final RendererApiSubmissionClock submissionClock;
    private final List<RenderCommand> commands = new ArrayList<>();
    private final Map<BindingKey, List<BindingSet.Value>> bindings = new HashMap<>();
    private final Set<SemanticResourceId> retireAfterSubmission = new HashSet<>();
    private final List<RendererApiExecutionBatch> pendingCommandBatches = new ArrayList<>();
    private final Map<Long, Set<SemanticResourceId>> pendingRetirements = new HashMap<>();
    /**
     * ResourceData defensively copies its input immediately.  Reusing this staging buffer therefore
     * cannot expose mutable bytes to the API, while it removes one allocation and one byte-at-a-time
     * traversal from every captured upload.
     */
    private ByteBuffer uploadScratch;
    private long lastSubmittedSequence = -1L;
    /** Sequence of the sealed package whose events have already been projected. */
    private long projectedFrameSequence = -1L;
    private final Map<Integer, SemanticBufferBinding> vertexBindings = new HashMap<>();
    private boolean indexBound;
    private boolean indexUnbound;
    private final Set<Integer> unboundVertexSlots = new HashSet<>();
    private RendererApiShaderProvider.ResolvedPipeline currentPipeline;
    private RenderPassState currentPass;
    private boolean frameRejected;
    private boolean closed;

    public RendererCommandProjector(Renderer renderer, OwnedSemanticAssets assets,
            int maximumResources, RendererApiShaderProvider shaders, RtProjectionLedger ledger) {
        this(renderer, assets, maximumResources, shaders, ledger, false);
    }

    /**
     * Creates a projector that can omit the redundant graphics mirror while retaining exact
     * resource uploads and lifetime evidence for an RT frame provider.
     */
    public RendererCommandProjector(Renderer renderer, OwnedSemanticAssets assets,
            int maximumResources, RendererApiShaderProvider shaders, RtProjectionLedger ledger,
            boolean resourceOnly) {
        this(renderer, assets, maximumResources, shaders, ledger, resourceOnly,
                new RendererApiSubmissionClock());
    }

    RendererCommandProjector(Renderer renderer, OwnedSemanticAssets assets,
            int maximumResources, RendererApiShaderProvider shaders, RtProjectionLedger ledger,
            boolean resourceOnly, RendererApiSubmissionClock submissionClock) {
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.assets = Objects.requireNonNull(assets, "assets");
        this.resources = new RendererApiResourceTable(maximumResources);
        this.shaders = Objects.requireNonNull(shaders, "shaders");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.resourceOnly = resourceOnly;
        this.submissionClock = Objects.requireNonNull(submissionClock, "submissionClock");
    }

    public RtProjectionLedger.Snapshot projectionSnapshot() {
        return ledger.snapshot();
    }

    /** Opens the render-thread readiness window for one Minecraft world frame. */
    public void beginFrame() {
        guard();
        ledger.beginFrame();
    }

    public RtProjectionLedger.FrameSnapshot projectionFrameSnapshot() {
        guard();
        return ledger.frameSnapshot();
    }

    /** Returns the capture-owned semantic asset store used for exact content validation. */
    public OwnedSemanticAssets assets() {
        return assets;
    }

    /**
     * Projects one sealed semantic package at the backend boundary.
     *
     * <p>The projector is intentionally not a live capture sink.  This method is idempotent for
     * one package sequence because the asynchronous execution worker may retry the same package
     * while a resource or trace fence is pending.</p>
     */
    public synchronized void project(SemanticFramePackage frame) {
        guard();
        Objects.requireNonNull(frame, "frame");
        if (projectedFrameSequence == frame.sequence()) return;
        if (!pendingCommandBatches.isEmpty() || !commands.isEmpty()) {
            throw new IllegalStateException("previous sealed semantic package has not reached a submit boundary");
        }
        frame.replayTo(this);
        projectedFrameSequence = frame.sequence();
    }

    /** Exposes the stable API resource projection to the render-thread RT assembler. */
    public RendererApiResourceTable resources() {
        guard();
        return resources;
    }

    /**
     * Returns one immutable aggregate for the current world window. Keeping aggregation here is
     * essential: a single-slot latest batch loses resources created by earlier native submits and
     * makes the first RT frame wait forever for residency that was never published.
     */
    public synchronized RendererApiExecutionBatch pendingCommandBatch() {
        guard();
        if (pendingCommandBatches.isEmpty()) return null;
        ArrayList<RenderCommand> aggregateCommands = new ArrayList<>();
        HashSet<SemanticResourceId> aggregateRetirements = new HashSet<>();
        HashMap<SemanticResourceId, RenderResource> aggregateChanged = new HashMap<>();
        long submitIndex = -1L;
        for (RendererApiExecutionBatch batch : pendingCommandBatches) {
            submitIndex = Math.max(submitIndex, batch.submitIndex());
            aggregateCommands.addAll(batch.commands());
            aggregateRetirements.addAll(batch.retireAfterSubmission());
            aggregateChanged.putAll(batch.changedResources());
        }
        ArrayList<BufferResource> buffers = new ArrayList<>();
        ArrayList<TextureResource> textures = new ArrayList<>();
        for (RenderResource resource : aggregateChanged.values()) {
            if (resource instanceof BufferResource buffer) buffers.add(buffer);
            else if (resource instanceof TextureResource texture) textures.add(texture);
        }
        return new RendererApiExecutionBatch(submitIndex, aggregateCommands, aggregateRetirements,
                aggregateChanged, new RenderResourceTransaction(0L, buffers, textures, List.of()));
    }

    /**
     * Completes the asynchronous generic command lane after the renderer accepted its transaction.
     * The worker may call this method; all mutable state is confined to this synchronized method
     * and the resource table itself.
     */
    public synchronized void acknowledgeCommandBatch(RendererApiExecutionBatch batch, long sequence) {
        guard();
        Objects.requireNonNull(batch, "batch");
        if (sequence < 0L) throw new IllegalArgumentException("command sequence must not be negative");
        RendererApiExecutionBatch current = pendingCommandBatch();
        if (current != batch && !Objects.equals(current, batch)) return;
        pendingCommandBatches.clear();
        resources.acknowledgeChangedResources(batch.changedResources());
        lastSubmittedSequence = sequence;
        for (SemanticResourceId id : batch.retireAfterSubmission()) queueRetirement(sequence, id);
    }

    /** Worker-only acknowledgement for a resource publication that precedes its command batch. */
    synchronized void acknowledgeChangedResources(Map<SemanticResourceId, RenderResource> batch) {
        resources.acknowledgeChangedResources(batch);
    }

    /** Clears an aggregate that contained only resource publication metadata and no API command. */
    synchronized void acknowledgeResourceBatch(RendererApiExecutionBatch batch) {
        guard();
        Objects.requireNonNull(batch, "batch");
        RendererApiExecutionBatch current = pendingCommandBatch();
        if (current != batch && !Objects.equals(current, batch)) return;
        pendingCommandBatches.clear();
        resources.acknowledgeChangedResources(batch.changedResources());
    }

    @Override
    public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        guard();
        try {
            resources.register(id, descriptor);
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.RESOURCE_NOT_RESIDENT, failure);
        }
    }

    @Override
    public void resourceContentPromoted(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source) {
        guard();
        if (!promotion.changed()) return;
        resources.observeContentVersion(slice.resource(), promotion.resourceVersion());
        addBufferWrite(slice, source, promotion.resourceVersion());
    }

    @Override
    public void resourceContentBorrowed(SemanticContentSlice slice, BorrowedByteWindow source,
            long contentVersion) {
        guard();
        resources.observeContentVersion(slice.resource(), contentVersion);
        addBufferWrite(slice, source, contentVersion);
    }

    @Override
    public void textureContentPromoted(SemanticTextureRegion region, ContentPromotion promotion,
            BorrowedByteWindow source) {
        guard();
        if (!promotion.changed()) return;
        resources.observeContentVersion(region.texture(), promotion.resourceVersion());
        addTextureWrite(region, source);
    }

    @Override
    public void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source,
            long contentVersion) {
        guard();
        resources.observeContentVersion(region.texture(), contentVersion);
        addTextureWrite(region, source);
    }

    @Override
    public void resourceContentCopied(SemanticContentSlice source, SemanticContentSlice destination,
            ContentPromotion promotion) {
        guard();
        if (!promotion.changed()) return;
        resources.observeContentVersion(destination.resource(), promotion.resourceVersion());
        requireKnown(source);
        commands.add(new CopyBufferCommand(bufferSlice(source), bufferSlice(destination)));
        ledger.accepted();
    }

    @Override
    public void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination,
            long contentVersion) {
        guard();
        resources.observeContentVersion(destination.texture(), contentVersion);
        commands.add(new CopyTextureRegionCommand(textureSlice(source), textureSlice(destination),
                new TextureOrigin(source.x(), source.y(), source.layer()),
                new TextureOrigin(destination.x(), destination.y(), destination.layer()),
                new TextureExtent(source.width(), source.height(), source.layerCount())));
        ledger.accepted();
    }

    @Override
    public void renderPassStarted(RenderPassState pass) {
        guard();
        if (resourceOnly) {
            if (currentPass != null) {
                reject(RtProjectionLedger.Rejection.UNSUPPORTED_RENDER_PASS,
                        new IllegalStateException("nested render pass"));
                return;
            }
            currentPass = Objects.requireNonNull(pass, "pass");
            return;
        }
        if (currentPass != null) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_RENDER_PASS,
                    new IllegalStateException("nested render pass"));
            return;
        }
        try {
            RenderPassDescriptor descriptor = renderPass(pass);
            currentPass = pass;
            vertexBindings.clear();
            unboundVertexSlots.clear();
            indexBound = false;
            indexUnbound = false;
            commands.add(new BeginRenderPassCommand(descriptor));
            RenderPassState.Viewport viewport = pass.viewport();
            commands.add(new SetViewportCommand(new top.ceroxe.rt.renderer.api.Viewport(
                    viewport.x(), viewport.y(), viewport.width(), viewport.height(),
                    (float)viewport.minDepth(), (float)viewport.maxDepth())));
            RenderPassState.RenderArea area = pass.area();
            commands.add(new SetScissorCommand(new ScissorRectangle(
                    area.x(), area.y(), area.width(), area.height())));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_RENDER_PASS, failure);
        }
    }

    @Override
    public void pipelineBound(PipelineState pipeline) {
        guard();
        if (resourceOnly) return;
        try {
            currentPipeline = shaders.resolve(Objects.requireNonNull(pipeline, "pipeline")).orElseThrow();
            bindings.clear();
            for (BindingLayoutEntry entry : currentPipeline.layout().entries()) {
                ArrayList<BindingSet.Value> values = new ArrayList<>(entry.arrayCount());
                for (int i = 0; i < entry.arrayCount(); ++i) values.add(null);
                bindings.put(entry.key(), values);
            }
            commands.add(new BindGraphicsPipelineCommand(currentPipeline.pipeline()));
            ledger.accepted();
        } catch (RuntimeException failure) {
            currentPipeline = null;
            reject(RtProjectionLedger.Rejection.SPIRV_COMPILATION_UNAVAILABLE, failure);
        }
    }

    @Override
    public void vertexBufferBound(int slot, SemanticResourceId buffer, long offset, long length) {
        guard();
        if (resourceOnly) return;
        commands.add(new BindVertexBufferCommand(slot,
                new ResourceSlice.BufferSlice(resources.buffer(buffer), new ByteRange(offset, length))));
        vertexBindings.put(slot, new SemanticBufferBinding(buffer, offset, length));
        unboundVertexSlots.remove(slot);
    }

    @Override
    public void vertexBufferUnbound(int slot) {
        guard();
        if (resourceOnly) return;
        vertexBindings.remove(slot);
        unboundVertexSlots.add(slot);
    }

    @Override
    public void indexBufferBound(SemanticResourceId buffer, SemanticDrawState.IndexEncoding encoding) {
        guard();
        if (resourceOnly) return;
        commands.add(new BindIndexBufferCommand(new ResourceSlice.BufferSlice(resources.buffer(buffer),
                new ByteRange(0L, bufferSize(buffer))), encoding == SemanticDrawState.IndexEncoding.UINT16
                        ? IndexFormat.UINT16 : IndexFormat.UINT32));
        indexBound = true;
        indexUnbound = false;
    }

    @Override
    public void indexBufferUnbound(SemanticDrawState.IndexEncoding encoding) {
        guard();
        if (resourceOnly) return;
        indexBound = false;
        indexUnbound = true;
    }

    @Override
    public void uniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        guard();
        if (resourceOnly) return;
        bindBuffer(name, buffer, offset, length);
    }

    @Override
    public void dynamicUniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        guard();
        if (resourceOnly) return;
        bindBuffer(name, buffer, offset, length);
    }

    @Override
    public void textureBound(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        guard();
        if (resourceOnly) return;
        BindingKey key = bindingKey(name);
        BindingLayoutEntry entry = currentPipeline.layout().require(key);
        TextureView view = resources.textureView(textureView);
        SamplerState value = resources.sampler(sampler);
        BindingSet.Value binding = switch (entry.type()) {
            case COMBINED_IMAGE_SAMPLER -> new BindingSet.CombinedImageSamplerValue(view, value);
            case SAMPLED_TEXTURE -> new BindingSet.TextureValue(view, BindingType.SAMPLED_TEXTURE);
            case SAMPLER, COMPARISON_SAMPLER -> new BindingSet.SamplerValue(value, entry.type());
            default -> throw new IllegalStateException("Texture callback cannot satisfy " + entry.type());
        };
        putBinding(key, binding, entry.arrayCount());
    }

    @Override
    public void textureUnbound(String name) {
        guard();
        if (resourceOnly) return;
        BindingKey key = bindingKey(name);
        List<BindingSet.Value> values = bindings.get(key);
        if (values == null || values.size() != 1) {
            throw new IllegalStateException("Texture array unbind lacks an exact element index: " + name);
        }
        values.set(0, null);
    }

    @Override
    public void scissorChanged(boolean enabled, int x, int y, int width, int height) {
        guard();
        if (resourceOnly) return;
        if (!enabled) {
            if (currentPass == null) return;
            RenderPassState.RenderArea area = currentPass.area();
            commands.add(new SetScissorCommand(new ScissorRectangle(area.x(), area.y(), area.width(), area.height())));
            return;
        }
        commands.add(new SetScissorCommand(new ScissorRectangle(x, y, width, height)));
    }

    @Override
    public void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        guard();
        if (resourceOnly) return;
        try {
            requireDrawBindings(state, indexed);
            commands.add(BindBindingSetCommand.fixed(buildBindings()));
            if (indexed) {
                commands.add(new DrawIndexedCommand(elementCount, instanceCount, firstElement, baseVertex, firstInstance));
            } else {
                commands.add(new DrawCommand(elementCount, instanceCount, firstElement, firstInstance));
            }
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.SHADER_INTERFACE_UNREPRESENTABLE, failure);
        }
    }

    @Override
    public void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset,
            int drawCount, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        guard();
        if (resourceOnly) return;
        try {
            requireDrawBindings(state, indexed);
            commands.add(BindBindingSetCommand.fixed(buildBindings()));
            IndirectDrawCommand.Kind kind = indexed
                    ? IndirectDrawCommand.Kind.INDEXED : IndirectDrawCommand.Kind.DIRECT;
            commands.add(IndirectDrawCommand.fixed(kind, new ResourceSlice.BufferSlice(resources.buffer(commandBuffer),
                    new ByteRange(offset, Math.multiplyExact((long)drawCount, indexed ? 20L : 16L))), drawCount,
                    indexed ? 20 : 16));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.PRIMITIVE_UNREPRESENTABLE, failure);
        }
    }

    @Override
    public void renderPassEnded() {
        guard();
        if (resourceOnly) {
            if (currentPass == null) {
                reject(RtProjectionLedger.Rejection.UNSUPPORTED_RENDER_PASS,
                        new IllegalStateException("render pass ended without begin"));
            }
            currentPass = null;
            return;
        }
        if (currentPass == null) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_RENDER_PASS,
                    new IllegalStateException("render pass ended without begin"));
            return;
        }
        commands.add(new EndRenderPassCommand());
        currentPass = null;
        currentPipeline = null;
        bindings.clear();
        vertexBindings.clear();
        unboundVertexSlots.clear();
        indexBound = false;
        indexUnbound = false;
    }

    @Override
    public void resourceClosed(SemanticResourceId id) {
        guard();
        retireAfterSubmission.add(id);
    }

    @Override
    public void resourceReleasedAfterSubmission(SemanticResourceId id) {
        guard();
        if (lastSubmittedSequence < 0L) {
            reject(RtProjectionLedger.Rejection.COMMAND_EXECUTION_UNCONFIRMED,
                    new IllegalStateException("post-submission release has no preceding submission"));
            return;
        }
        queueRetirement(lastSubmittedSequence, id);
    }

    @Override
    public void presented(SemanticResourceId textureView, int width, int height) {
        guard();
        // Vanilla presentation is observed by the capture stream, but it is not a RendererAPI
        // composition result.  Counting it as a projection rejection would make every otherwise
        // complete graphics transaction permanently ineligible.  The takeover runtime publishes
        // its own provider-owned composition evidence instead.
        Objects.requireNonNull(textureView, "texture view");
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("invalid presentation extent");
    }

    @Override
    public void submitted(long submitIndex, long commandCount) {
        guard();
        if (currentPass != null) reject(RtProjectionLedger.Rejection.UNSUPPORTED_RENDER_PASS,
                new IllegalStateException("submission closed with an active pass"));
        if (frameRejected) {
            clearSubmissionState();
            return;
        }
        try {
            if (pendingCommandBatches.size() >= MAXIMUM_PENDING_BATCHES) {
                reject(RtProjectionLedger.Rejection.COMMAND_EXECUTION_UNCONFIRMED,
                        new IllegalStateException("projected command window exceeded bounded batch capacity: "
                                + MAXIMUM_PENDING_BATCHES));
                clearSubmissionState();
                return;
            }
            Map<SemanticResourceId, RenderResource> changed = resources.changedResources();
            List<BufferResource> buffers = new ArrayList<>();
            List<TextureResource> textures = new ArrayList<>();
            for (RenderResource resource : changed.values()) {
                if (resource instanceof BufferResource buffer) buffers.add(buffer);
                if (resource instanceof TextureResource texture) textures.add(texture);
            }
            if (!commands.isEmpty() || !changed.isEmpty()) {
                pendingCommandBatches.add(new RendererApiExecutionBatch(submitIndex, commands,
                        retireAfterSubmission, changed,
                        new RenderResourceTransaction(0L, buffers, textures, List.of())));
            }
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.COMMAND_EXECUTION_UNCONFIRMED, failure);
        } finally {
            clearSubmissionState();
        }
    }

    /**
     * Retires exact generations only after the API reports GPU completion. This method is explicit
     * so the host can poll without introducing a background consumer into the capture callback.
     */
    public void reapCompletedRetirements() {
        guard();
        for (Long sequence : List.copyOf(pendingRetirements.keySet())) {
            Optional<CommandExecutionEvidence> evidence = renderer.commandExecutionEvidence(sequence);
            if (evidence.isEmpty() || !evidence.orElseThrow().outcome().gpuCompleted()) continue;
            Set<SemanticResourceId> pending = pendingRetirements.get(sequence);
            Set<ResourceGenerationKey> generations = new HashSet<>();
            // Close storage first so a batch containing both a parent and its last view can
            // deterministically discover the parent's generation before the view is removed.
            List<SemanticResourceId> storage = new ArrayList<>();
            List<SemanticResourceId> views = new ArrayList<>();
            for (SemanticResourceId id : pending) {
                if (resources.descriptor(id) instanceof SemanticResourceDescriptor.TextureView) views.add(id);
                else storage.add(id);
            }
            for (SemanticResourceId id : storage) resources.close(id).ifPresent(generations::add);
            for (SemanticResourceId id : views) resources.close(id).ifPresent(generations::add);
            if (!generations.isEmpty()) {
                var retirement = submissionClock.submitResources(renderer,
                        new RenderResourceTransaction(0L, List.of(), List.of(), generations));
                if (retirement.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
                    IllegalStateException failure = new IllegalStateException(
                            "resource retirement was not accepted: " + retirement.detail());
                    reject(RtProjectionLedger.Rejection.RESOURCE_NOT_RESIDENT, failure);
                    pendingRetirements.remove(sequence);
                    throw failure;
                }
            }
            pendingRetirements.remove(sequence);
        }
    }

    @Override
    public void colorCleared(SemanticTextureRegion region, float red, float green, float blue, float alpha,
            long contentVersion) {
        guard();
        try {
            requireOutsidePass();
            requireCompleteTextureRegion(region);
            resources.observeContentVersion(region.texture(), contentVersion);
            commands.add(new ClearColorCommand(textureSlice(region),
                    new ClearColorValue(red, green, blue, alpha)));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_TRANSFER, failure);
        }
    }

    @Override
    public void depthCleared(SemanticTextureRegion region, double depth, long contentVersion) {
        guard();
        try {
            requireOutsidePass();
            requireCompleteTextureRegion(region);
            resources.observeContentVersion(region.texture(), contentVersion);
            commands.add(new ClearDepthStencilCommand(textureSlice(region), exactFloat(depth), 0));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_TRANSFER, failure);
        }
    }

    @Override
    public void colorAndDepthCleared(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height, long colorVersion, long depthVersion) {
        guard();
        try {
            requireOutsidePass();
            if (regional) throw new IllegalStateException(
                    "3.1.4 standalone clear has no portable regional-clear command");
            requireCompleteTextureRegion(colorRegion);
            requireCompleteTextureRegion(depthRegion);
            resources.observeContentVersion(colorRegion.texture(), colorVersion);
            resources.observeContentVersion(depthRegion.texture(), depthVersion);
            commands.add(new ClearColorCommand(textureSlice(colorRegion),
                    new ClearColorValue(red, green, blue, alpha)));
            commands.add(new ClearDepthStencilCommand(textureSlice(depthRegion), exactFloat(depth), 0));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_TRANSFER, failure);
        }
    }

    @Override
    public void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
        guard();
        try {
            requireOutsidePass();
            resources.observeContentVersion(destination.texture(), contentVersion);
            SemanticResourceDescriptor.Texture descriptor = (SemanticResourceDescriptor.Texture)
                    resources.descriptor(destination.texture());
            long rowBytes = Math.multiplyExact((long)sourceWidth, descriptor.format().byteSize());
            long offsetBytes = Math.addExact(Math.multiplyExact((long)sourceY, rowBytes),
                    Math.multiplyExact((long)sourceX, descriptor.format().byteSize()));
            commands.add(new CopyBufferToTextureCommand(bufferSlice(source), textureSlice(destination),
                    new TextureOrigin(destination.x(), destination.y(), destination.layer()),
                    new TextureExtent(destination.width(), destination.height(), destination.layerCount()),
                    new TextureDataLayout(offsetBytes, rowBytes, sourceHeight)));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_TRANSFER, failure);
        }
    }

    @Override
    public void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
            long contentVersion) {
        guard();
        try {
            requireOutsidePass();
            resources.observeContentVersion(destination.buffer(), contentVersion);
            SemanticResourceDescriptor.Texture descriptor = (SemanticResourceDescriptor.Texture)
                    resources.descriptor(source.texture());
            long rowBytes = Math.multiplyExact((long)source.width(), descriptor.format().byteSize());
            commands.add(new top.ceroxe.rt.renderer.api.CopyTextureToBufferCommand(textureSlice(source),
                    new TextureOrigin(source.x(), source.y(), source.layer()),
                    new TextureExtent(source.width(), source.height(), source.layerCount()),
                    bufferSlice(destination), new TextureDataLayout(0L, rowBytes, source.height())));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_TRANSFER, failure);
        }
    }

    @Override
    public void resourceExternallyModified(SemanticResourceId id, long contentVersion) {
        guard();
        reject(RtProjectionLedger.Rejection.OWNED_CONTENT_UNAVAILABLE,
                new IllegalStateException("External mutation has no captured bytes: " + id
                        + " version=" + contentVersion));
    }

    @Override
    public void renderTargetWritten(SemanticResourceId textureView,
            SemanticCommandSink.RenderTargetAspect aspect, int colorAttachmentIndex,
            SemanticCommandSink.RenderTargetWriteOrigin origin, long contentVersion) {
        guard();
        try {
            if (!resourceOnly && currentPass == null) {
                throw new IllegalStateException("render-target write outside a pass");
            }
            resources.observeContentVersion(textureView, contentVersion);
            Objects.requireNonNull(aspect, "aspect");
            Objects.requireNonNull(origin, "origin");
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.UNSUPPORTED_RENDER_PASS, failure);
        }
    }

    @Override
    public void commandSourceClosed(boolean device) {
        if (device) close();
    }

    public boolean acceptsCommands() {
        return !closed;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        synchronized (this) {
            pendingCommandBatches.clear();
            projectedFrameSequence = -1L;
        }
        renderer.close();
    }

    private void addBufferWrite(SemanticContentSlice slice, BorrowedByteWindow source, long version) {
        try {
            if (source.length() > Integer.MAX_VALUE) throw new IllegalStateException("buffer upload exceeds API byte-buffer limit");
            BufferResource buffer = resources.buffer(slice.resource());
            commands.add(new WriteBufferCommand(new ResourceSlice.BufferSlice(buffer,
                    new ByteRange(slice.offset(), slice.length())), resourceData(source)));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.OWNED_CONTENT_UNAVAILABLE, failure);
        }
    }

    private void addTextureWrite(SemanticTextureRegion region, BorrowedByteWindow source) {
        try {
            SemanticResourceDescriptor.Texture descriptor = (SemanticResourceDescriptor.Texture)
                    resources.descriptor(region.texture());
            TextureResource texture = resources.texture(region.texture());
            TextureAspect aspect = switch (descriptor.format().aspect()) {
                case COLOR -> TextureAspect.COLOR;
                case DEPTH -> TextureAspect.DEPTH;
                case STENCIL -> TextureAspect.STENCIL;
                case DEPTH_STENCIL -> throw new IllegalStateException(
                        "Captured texture view does not carry a depth/stencil aspect");
            };
            TextureSubresourceRange range = new TextureSubresourceRange(aspect, region.mipLevel(), 1,
                    region.layer(), region.layerCount());
            int rowBytes = Math.multiplyExact(region.width(), descriptor.format().byteSize());
            commands.add(new WriteTextureCommand(new ResourceSlice.TextureSlice(texture, range),
                    new TextureOrigin(region.x(), region.y(), region.layer()),
                    new TextureExtent(region.width(), region.height(), region.layerCount()),
                     new TextureDataLayout(0L, rowBytes, region.height()), resourceData(source)));
            ledger.accepted();
        } catch (RuntimeException failure) {
            reject(RtProjectionLedger.Rejection.OWNED_CONTENT_UNAVAILABLE, failure);
        }
    }

    private RenderPassDescriptor renderPass(RenderPassState pass) {
        List<RenderAttachment> colors = new ArrayList<>();
        List<Optional<TextureView>> resolves = new ArrayList<>();
        for (RenderPassState.ColorAttachment attachment : pass.colorAttachments()) {
            if (attachment.textureView().isEmpty()) {
                throw new IllegalStateException("RendererAPI cannot represent an unused color location");
            }
            RenderPassState.AttachmentLifecycle lifecycle = attachment.lifecycle().orElseThrow();
            requireSingleSampled(lifecycle);
            TextureView view = resources.textureView(attachment.textureView().get());
            colors.add(renderAttachment(view, lifecycle.loadOperation(), lifecycle.storeOperation(),
                    new ClearValue.Color(attachment.red(), attachment.green(), attachment.blue(), attachment.alpha())));
            resolves.add(lifecycle.resolveTextureView().map(resources::textureView));
        }
        Optional<RenderAttachment> depth = pass.depthAttachment().map(attachment -> {
            TextureView view = resources.textureView(attachment.textureView());
            requireSingleSampled(attachment.lifecycle());
            return renderAttachment(view, attachment.lifecycle().loadOperation(),
                    attachment.lifecycle().storeOperation(), new ClearValue.Depth(exactFloat(attachment.depth())));
        });
        RenderPassState.RenderArea area = pass.area();
        if (colors.isEmpty() && depth.isEmpty()) {
            throw new IllegalStateException("render pass has no representable attachment");
        }
        return new RenderPassDescriptor(area.width(), area.height(), 1, colors, resolves, depth, Optional.empty());
    }

    private static RenderAttachment renderAttachment(TextureView view,
            RenderPassState.LoadOperation load, RenderPassState.StoreOperation store, ClearValue clear) {
        LoadOp loadOp = switch (load) {
            case LOAD -> LoadOp.LOAD;
            case CLEAR -> LoadOp.CLEAR;
        };
        StoreOp storeOp = store == RenderPassState.StoreOperation.STORE ? StoreOp.STORE : StoreOp.DISCARD;
        return loadOp == LoadOp.CLEAR ? RenderAttachment.cleared(view, storeOp, clear)
                : RenderAttachment.of(view, loadOp, storeOp);
    }

    private static void requireSingleSampled(RenderPassState.AttachmentLifecycle lifecycle) {
        if (lifecycle.sampleCount() != 1 || lifecycle.resolveTextureView().isPresent()) {
            throw new IllegalStateException(
                    "Multisample or resolve attachment needs an explicit captured API texture shape");
        }
    }

    private void bindBuffer(String name, SemanticResourceId buffer, long offset, long length) {
        BindingKey key = bindingKey(name);
        BindingLayoutEntry entry = currentPipeline.layout().require(key);
        BindingType type = entry.type();
        if (type != BindingType.UNIFORM_BUFFER && type != BindingType.READ_ONLY_STORAGE_BUFFER
                && type != BindingType.READ_WRITE_STORAGE_BUFFER) {
            throw new IllegalStateException("Uniform callback cannot satisfy " + type);
        }
        putBinding(key, new BindingSet.BufferValue(resources.buffer(buffer), new ByteRange(offset, length), type),
                entry.arrayCount());
    }

    private BindingSet buildBindings() {
        if (currentPipeline == null) throw new IllegalStateException("draw has no resolved pipeline");
        for (Map.Entry<BindingKey, List<BindingSet.Value>> entry : bindings.entrySet()) {
            for (BindingSet.Value value : entry.getValue()) {
                if (value == null) throw new IllegalStateException("draw has an unbound API descriptor: " + entry.getKey());
            }
        }
        return new BindingSet(currentPipeline.layout(), bindings);
    }

    private void putBinding(BindingKey key, BindingSet.Value value, int arrayCount) {
        List<BindingSet.Value> values = bindings.get(key);
        if (values == null || arrayCount != values.size() || arrayCount != 1) {
            throw new IllegalStateException("binding array requires an explicit captured element index: " + key);
        }
        values.set(0, value);
    }

    private void requireDrawBindings(SemanticDrawState state, boolean indexed) {
        Objects.requireNonNull(state, "draw state");
        if (currentPipeline == null || currentPass == null) throw new IllegalStateException("draw has no active pipeline/pass");
        if (!unboundVertexSlots.isEmpty()) {
            throw new IllegalStateException("draw follows an unrepresentable vertex-buffer unbind: " + unboundVertexSlots);
        }
        for (int i = 0; i < state.vertexBufferCount(); ++i) {
            int slot = state.vertexBufferSlot(i);
            SemanticBufferBinding binding = vertexBindings.get(slot);
            if (binding == null || !binding.resource().equals(state.vertexBufferResource(i))
                    || binding.offset() != state.vertexBufferOffset(i)
                    || binding.length() != state.vertexBufferLength(i)) {
                throw new IllegalStateException("captured vertex binding differs from projected state at slot " + slot);
            }
        }
        if (indexed && (!indexBound || indexUnbound)) {
            throw new IllegalStateException("indexed draw has no live index binding");
        }
    }

    private BindingKey bindingKey(String name) {
        if (currentPipeline == null) throw new IllegalStateException("binding has no resolved pipeline");
        BindingKey key = currentPipeline.names().get(name);
        if (key == null) throw new IllegalStateException("captured binding has no SPIR-V location: " + name);
        return key;
    }

    private ResourceSlice.BufferSlice bufferSlice(SemanticContentSlice slice) {
        return new ResourceSlice.BufferSlice(resources.buffer(slice.resource()), new ByteRange(slice.offset(), slice.length()));
    }

    private ResourceSlice.BufferSlice bufferSlice(SemanticBufferSlice slice) {
        return new ResourceSlice.BufferSlice(resources.buffer(slice.buffer()),
                new ByteRange(slice.offset(), slice.length()));
    }

    private ResourceSlice.TextureSlice textureSlice(SemanticTextureRegion region) {
        SemanticResourceDescriptor.Texture descriptor = (SemanticResourceDescriptor.Texture)
                resources.descriptor(region.texture());
        TextureAspect aspect = switch (descriptor.format().aspect()) {
            case COLOR -> TextureAspect.COLOR;
            case DEPTH -> TextureAspect.DEPTH;
            case STENCIL -> TextureAspect.STENCIL;
            case DEPTH_STENCIL -> throw new IllegalStateException(
                    "Captured texture view does not carry a depth/stencil aspect");
        };
        return new ResourceSlice.TextureSlice(resources.texture(region.texture()),
                new TextureSubresourceRange(aspect, region.mipLevel(), 1, region.layer(), region.layerCount()));
    }

    private long bufferSize(SemanticResourceId id) {
        SemanticResourceDescriptor descriptor = resources.descriptor(id);
        if (!(descriptor instanceof SemanticResourceDescriptor.Buffer buffer)) {
            throw new IllegalArgumentException("Not a buffer: " + id);
        }
        return buffer.byteSize();
    }

    private void requireKnown(SemanticContentSlice source) {
        if (!assets.hasKnownContent(source)) {
            reject(RtProjectionLedger.Rejection.OWNED_CONTENT_UNAVAILABLE,
                    new IllegalStateException("source content is not fully owned: " + source));
            throw new IllegalStateException("source content is not fully owned");
        }
    }

    private void queueRetirement(long submission, SemanticResourceId id) {
        resources.descriptor(id);
        pendingRetirements.computeIfAbsent(submission, ignored -> new HashSet<>()).add(id);
    }

    private ResourceData resourceData(BorrowedByteWindow source) {
        int length = source.length();
        ByteBuffer scratch = uploadScratch;
        if (scratch == null || scratch.capacity() < length) {
            int capacity = scratch == null ? 256 : scratch.capacity();
            while (capacity < length) {
                int next = capacity << 1;
                if (next <= capacity) {
                    capacity = length;
                    break;
                }
                capacity = next;
            }
            uploadScratch = scratch = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
        }
        scratch.clear();
        source.copyTo(scratch);
        scratch.flip();
        // ResourceData takes its required defensive copy before this method returns.  The scratch
        // buffer is consequently safe to reuse for the next command in this render-thread batch.
        return new ResourceData(scratch);
    }

    private void requireOutsidePass() {
        if (currentPass != null) throw new IllegalStateException("transfer or clear crossed an active render pass");
    }

    private void requireCompleteTextureRegion(SemanticTextureRegion region) {
        SemanticResourceDescriptor.Texture texture = (SemanticResourceDescriptor.Texture)
                resources.descriptor(region.texture());
        if (region.x() != 0 || region.y() != 0 || region.width() != texture.mipWidth(region.mipLevel())
                || region.height() != texture.mipHeight(region.mipLevel()) || region.layer() != 0
                || region.layerCount() != texture.layers()) {
            throw new IllegalStateException("API clear requires complete texture subresources: " + region);
        }
    }

    private static float exactFloat(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("value must be finite");
        float converted = (float)value;
        if (!Float.isFinite(converted) || (double)converted != value) {
            throw new IllegalArgumentException("value cannot be represented exactly as an API float: " + value);
        }
        return converted;
    }

    private record SemanticBufferBinding(SemanticResourceId resource, long offset, long length) {
    }

    private void reject(RtProjectionLedger.Rejection reason, RuntimeException failure) {
        frameRejected = true;
        ledger.rejected(reason, failure == null ? null : failure.getMessage());
    }

    private void guard() {
        if (closed) throw new IllegalStateException("Renderer command projector is closed");
    }

    private void clearSubmissionState() {
        commands.clear();
        bindings.clear();
        currentPipeline = null;
        currentPass = null;
        retireAfterSubmission.clear();
        frameRejected = false;
    }
}
