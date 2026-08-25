package top.ceroxe.mcvulkanrt.semantic;

import java.nio.file.Path;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Synchronous virtual device for the generic semantic stream. It consumes
 * every event inline, checks current resource versions and draw state, and
 * emits one bounded digest per completed submission. It deliberately keeps no
 * packet, byte window, prior revision, executor, or consumer reference.
 */
public final class SemanticReplayOracle implements SemanticCommandSink {
    private static final long RESOURCE_REGISTER = 1L;
    private static final long RESOURCE_WRITE = 2L;
    private static final long RESOURCE_BORROW = 3L;
    private static final long RESOURCE_COPY = 4L;
    private static final long RESOURCE_MUTATE = 5L;
    private static final long CLEAR_COLOR = 6L;
    private static final long CLEAR_COLOR_DEPTH = 7L;
    private static final long CLEAR_DEPTH = 8L;
    private static final long BUFFER_TEXTURE_COPY = 9L;
    private static final long TEXTURE_BUFFER_COPY = 10L;
    private static final long TEXTURE_COPY = 11L;
    private static final long RESOURCE_CLOSE = 12L;
    private static final long TRANSIENT = 13L;
    private static final long PASS_BEGIN = 14L;
    private static final long PIPELINE = 15L;
    private static final long VERTEX_BIND = 16L;
    private static final long VERTEX_UNBIND = 17L;
    private static final long INDEX_BIND = 18L;
    private static final long INDEX_UNBIND = 19L;
    private static final long UNIFORM = 20L;
    private static final long DYNAMIC_UNIFORM = 21L;
    private static final long TEXTURE_BIND = 22L;
    private static final long TEXTURE_UNBIND = 23L;
    private static final long SCISSOR = 24L;
    private static final long DRAW = 25L;
    private static final long INDIRECT = 26L;
    private static final long PASS_END = 27L;
    private static final long PRESENT = 28L;
    private static final long SUBMIT = 29L;
    private static final long TIMESTAMP = 30L;
    private static final long FENCE = 31L;
    private static final long SOURCE_CLOSE = 32L;
    private static final long RENDER_TARGET_WRITE = 33L;

    private final SemanticReplayResources resources;
    private final SemanticReplayBindingState bindings;
    private final boolean includeContentBytes;
    private final SemanticFrameTraceWriter traceWriter;
    private RenderPassState activePass;
    private boolean dynamicUniformPending;
    private boolean sourceClosed;
    private long currentCommandCount;
    private long totalCommandCount;
    private long submissions;
    private long lastSubmitIndex = -1L;
    private long currentFingerprint = SemanticFingerprint.begin();
    /**
     * PipelineState is immutable and reused by the draw stream.  Expanding its linked shader
     * maps for every draw made high-observation replay allocate a temporary Map entry array per
     * draw.  Keep one digest per identity; the cache is bounded by the pipeline catalog limit and
     * is cleared with the oracle state, so it cannot become a second command history.
     */
    private final Map<PipelineState, Long> pipelineFingerprints = new IdentityHashMap<>();
    private long lastSubmissionFingerprint;
    private long lastFrameViewFingerprint;
    private long lastSubmissionCommandCount;
    private boolean traceAwaitingSeal;
    private boolean clearWriteWindow;
    private boolean drawWriteWindow;
    private int currentPresentationCount;
    private int pendingPresentationCount;
    private long currentPresentedResource = -1L;
    private long pendingPresentedResource = -1L;
    private int currentPresentedWidth;
    private int currentPresentedHeight;
    private int pendingPresentedWidth;
    private int pendingPresentedHeight;
    private long currentCommandKinds;

    @Override
    public void frameView(SemanticViewState view) {
        lastFrameViewFingerprint = SemanticFingerprint.addView(SemanticFingerprint.begin(),
                Objects.requireNonNull(view, "view"));
    }

    public SemanticReplayOracle(int maximumResources, boolean includeContentBytes) {
        this(maximumResources, 256, includeContentBytes);
    }

    public SemanticReplayOracle(int maximumResources, int maximumNamedBindings, boolean includeContentBytes) {
        this(maximumResources, maximumNamedBindings, includeContentBytes, null);
    }

    public SemanticReplayOracle(int maximumResources, int maximumNamedBindings, Path tracePath, long maximumTraceBytes) {
        this(maximumResources, maximumNamedBindings, true,
                SemanticFrameTraceWriter.open(Objects.requireNonNull(tracePath, "tracePath"), maximumTraceBytes));
    }

    private SemanticReplayOracle(int maximumResources, int maximumNamedBindings, boolean includeContentBytes,
            SemanticFrameTraceWriter traceWriter) {
        resources = new SemanticReplayResources(maximumResources);
        bindings = new SemanticReplayBindingState(maximumNamedBindings);
        this.includeContentBytes = includeContentBytes;
        this.traceWriter = traceWriter;
    }

    @Override
    public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        command(RESOURCE_REGISTER);
        resources.register(id, descriptor);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, id);
        currentFingerprint = SemanticFingerprint.addDescriptor(currentFingerprint, descriptor);
    }

    @Override
    public void resourceContentObserved(SemanticContentSlice slice, ContentPromotion promotion) {
        command(RESOURCE_WRITE);
        resources.observePromotion(slice, promotion);
        currentFingerprint = SemanticFingerprint.addContentSlice(currentFingerprint, slice);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, promotion);
    }

    @Override
    public void resourceContentPromoted(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source) {
        resourceContentPromoted(slice, promotion, source, true);
    }

    @Override
    public void resourceContentPromotedForCopy(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source) {
        resourceContentPromoted(slice, promotion, source, false);
    }

    private void resourceContentPromoted(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source, boolean physicalCommand) {
        if (physicalCommand) command(RESOURCE_WRITE);
        else requireSourceOpen();
        Objects.requireNonNull(source, "source");
        resources.requireContentLength(slice, source.length());
        resources.observePromotion(slice, promotion);
        currentFingerprint = SemanticFingerprint.addContentSlice(currentFingerprint, slice);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, promotion);
        currentFingerprint = SemanticFingerprint.addBytes(currentFingerprint, source, includeContentBytes);
    }

    @Override
    public void resourceContentBorrowed(SemanticContentSlice slice, BorrowedByteWindow source, long contentVersion) {
        command(RESOURCE_BORROW);
        resources.observeBorrow(slice, source, contentVersion);
        currentFingerprint = SemanticFingerprint.addContentSlice(currentFingerprint, slice);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, contentVersion);
        currentFingerprint = SemanticFingerprint.addBytes(currentFingerprint, source, includeContentBytes);
    }

    @Override
    public void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
        command(RESOURCE_WRITE);
        resources.observePromotion(region, promotion);
        currentFingerprint = SemanticFingerprint.addTextureRegion(currentFingerprint, region);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, promotion);
    }

    @Override
    public void textureContentPromoted(SemanticTextureRegion region, ContentPromotion promotion,
            BorrowedByteWindow source) {
        command(RESOURCE_WRITE);
        Objects.requireNonNull(source, "source");
        resources.requireTextureContentLength(region, source.length());
        resources.observePromotion(region, promotion);
        currentFingerprint = SemanticFingerprint.addTextureRegion(currentFingerprint, region);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, promotion);
        currentFingerprint = SemanticFingerprint.addBytes(currentFingerprint, source, includeContentBytes);
    }

    @Override
    public void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source, long contentVersion) {
        command(RESOURCE_BORROW);
        resources.observeBorrow(region, source, contentVersion);
        currentFingerprint = SemanticFingerprint.addTextureRegion(currentFingerprint, region);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, contentVersion);
        currentFingerprint = SemanticFingerprint.addBytes(currentFingerprint, source, includeContentBytes);
    }

    @Override
    public void resourceCopied(SemanticContentSlice source, SemanticContentSlice destination, long contentVersion) {
        command(RESOURCE_COPY);
        resources.observeCopy(source, destination, contentVersion);
        currentFingerprint = SemanticFingerprint.addContentSlice(currentFingerprint, source);
        currentFingerprint = SemanticFingerprint.addContentSlice(currentFingerprint, destination);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, contentVersion);
    }

    @Override
    public void resourceContentCopied(SemanticContentSlice source, SemanticContentSlice destination,
            ContentPromotion promotion) {
        command(RESOURCE_COPY);
        resources.observeOwnedCopy(source, destination, promotion);
        currentFingerprint = SemanticFingerprint.addContentSlice(currentFingerprint, source);
        currentFingerprint = SemanticFingerprint.addContentSlice(currentFingerprint, destination);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, promotion);
    }

    @Override
    public void resourceExternallyModified(SemanticResourceId id, long contentVersion) {
        command(RESOURCE_MUTATE);
        resources.observeExternalMutation(id, contentVersion);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, id);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, contentVersion);
    }

    @Override
    public void colorCleared(SemanticTextureRegion region, float red, float green, float blue, float alpha,
            long contentVersion) {
        command(CLEAR_COLOR);
        resources.observeTextureMutation(region, contentVersion);
        long result = SemanticFingerprint.addTextureRegion(currentFingerprint, region);
        result = SemanticFingerprint.addFloat(result, red);
        result = SemanticFingerprint.addFloat(result, green);
        result = SemanticFingerprint.addFloat(result, blue);
        result = SemanticFingerprint.addFloat(result, alpha);
        currentFingerprint = SemanticFingerprint.add(result, contentVersion);
    }

    @Override
    public void colorAndDepthCleared(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height, long colorVersion, long depthVersion) {
        command(CLEAR_COLOR_DEPTH);
        resources.observeTextureMutation(colorRegion, colorVersion);
        resources.observeTextureMutation(depthRegion, depthVersion);
        long result = SemanticFingerprint.addTextureRegion(currentFingerprint, colorRegion);
        result = SemanticFingerprint.addTextureRegion(result, depthRegion);
        result = SemanticFingerprint.addFloat(result, red);
        result = SemanticFingerprint.addFloat(result, green);
        result = SemanticFingerprint.addFloat(result, blue);
        result = SemanticFingerprint.addFloat(result, alpha);
        result = SemanticFingerprint.addDouble(result, depth);
        result = SemanticFingerprint.addBoolean(result, regional);
        result = SemanticFingerprint.add(result, x);
        result = SemanticFingerprint.add(result, y);
        result = SemanticFingerprint.add(result, width);
        result = SemanticFingerprint.add(result, height);
        result = SemanticFingerprint.add(result, colorVersion);
        currentFingerprint = SemanticFingerprint.add(result, depthVersion);
    }

    @Override
    public void depthCleared(SemanticTextureRegion region, double depth, long contentVersion) {
        command(CLEAR_DEPTH);
        resources.observeTextureMutation(region, contentVersion);
        long result = SemanticFingerprint.addTextureRegion(currentFingerprint, region);
        currentFingerprint = SemanticFingerprint.add(SemanticFingerprint.addDouble(result, depth), contentVersion);
    }

    @Override
    public void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
        command(BUFFER_TEXTURE_COPY);
        resources.observeBufferToTexture(source, sourceX, sourceY, sourceWidth, sourceHeight, destination, contentVersion);
        long result = SemanticFingerprint.addBufferSlice(currentFingerprint, source);
        result = SemanticFingerprint.addTextureRegion(result, destination);
        result = SemanticFingerprint.add(result, sourceX);
        result = SemanticFingerprint.add(result, sourceY);
        result = SemanticFingerprint.add(result, sourceWidth);
        result = SemanticFingerprint.add(result, sourceHeight);
        currentFingerprint = SemanticFingerprint.add(result, contentVersion);
    }

    @Override
    public void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
            long contentVersion) {
        command(TEXTURE_BUFFER_COPY);
        resources.observeTextureToBuffer(source, destination, contentVersion);
        long result = SemanticFingerprint.addTextureRegion(currentFingerprint, source);
        currentFingerprint = SemanticFingerprint.addBufferSlice(result, destination);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, contentVersion);
    }

    @Override
    public void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination, long contentVersion) {
        command(TEXTURE_COPY);
        resources.observeTextureCopy(source, destination, contentVersion);
        long result = SemanticFingerprint.addTextureRegion(currentFingerprint, source);
        currentFingerprint = SemanticFingerprint.addTextureRegion(result, destination);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, contentVersion);
    }

    @Override
    public void resourceClosed(SemanticResourceId id) {
        command(RESOURCE_CLOSE);
        rejectBoundResource(id);
        resources.close(id);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, id);
    }

    @Override
    public void resourceReleasedAfterSubmission(SemanticResourceId id) {
        requireSourceOpen();
        if (activePass != null) throw new IllegalStateException("Post-submit release crossed an active pass");
        if (traceWriter != null && !traceAwaitingSeal) {
            rejectTrace("Post-submit release has no unsealed submission");
        }
        rejectBoundResource(id);
        resources.close(id);
        lastSubmissionFingerprint = SemanticFingerprint.addResource(
                SemanticFingerprint.add(lastSubmissionFingerprint, RESOURCE_CLOSE), id);
    }

    @Override
    public void transientSliceObserved(SemanticResourceId buffer, long offset, long length, boolean cpuMapped) {
        command(TRANSIENT);
        resources.requireBufferRange(buffer, offset, length);
        long result = SemanticFingerprint.addResource(currentFingerprint, buffer);
        result = SemanticFingerprint.add(result, offset);
        result = SemanticFingerprint.add(result, length);
        currentFingerprint = SemanticFingerprint.addBoolean(result, cpuMapped);
    }

    @Override
    public void renderPassStarted(RenderPassState pass) {
        command(PASS_BEGIN);
        if (activePass != null) throw new IllegalStateException("Replay render pass is already active");
        Objects.requireNonNull(pass, "pass");
        for (RenderPassState.ColorAttachment attachment : pass.colorAttachments()) {
            if (attachment.textureView().isPresent()) {
                resources.requireTextureViewAspect(attachment.textureView().get(), false);
                attachment.lifecycle().orElseThrow().resolveTextureView().ifPresent(resolve ->
                        resources.requireTextureViewAspect(resolve, false));
            }
        }
        pass.depthAttachment().ifPresent(value -> {
            resources.requireTextureViewAspect(value.textureView(), true);
            value.lifecycle().resolveTextureView().ifPresent(resolve ->
                    resources.requireTextureViewAspect(resolve, true));
        });
        activePass = pass;
        bindings.clear();
        clearWriteWindow = true;
        drawWriteWindow = false;
        currentFingerprint = SemanticFingerprint.addPass(currentFingerprint, pass);
    }

    @Override
    public void renderTargetWritten(SemanticResourceId textureView, RenderTargetAspect aspect,
            int colorAttachmentIndex, RenderTargetWriteOrigin origin, long contentVersion) {
        command(RENDER_TARGET_WRITE);
        requirePass();
        Objects.requireNonNull(textureView, "textureView");
        Objects.requireNonNull(aspect, "aspect");
        Objects.requireNonNull(origin, "origin");
        if (contentVersion <= 0L) throw new IllegalStateException("Render-target version is invalid");
        switch (aspect) {
            case COLOR -> validateColorTargetWrite(textureView, colorAttachmentIndex, origin);
            case DEPTH -> validateDepthTargetWrite(textureView, colorAttachmentIndex, origin);
        }
        resources.observeRenderTargetWrite(textureView, contentVersion);
        long result = SemanticFingerprint.addResource(currentFingerprint, textureView);
        result = SemanticFingerprint.addObject(result, aspect);
        result = SemanticFingerprint.add(result, colorAttachmentIndex);
        result = SemanticFingerprint.addObject(result, origin);
        currentFingerprint = SemanticFingerprint.add(result, contentVersion);
    }

    @Override
    public void pipelineBound(PipelineState pipeline) {
        command(PIPELINE);
        requirePass();
        Objects.requireNonNull(pipeline, "pipeline");
        if (!pipeline.shaders().executable()) throw new IllegalStateException("Pipeline linked ABI is incomplete");
        bindings.bindPipeline(pipeline);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, pipelineFingerprint(pipeline));
    }

    @Override
    public void vertexBufferBound(int slot, SemanticResourceId buffer, long offset, long length) {
        command(VERTEX_BIND);
        requirePass();
        resources.requireBufferRange(buffer, offset, length);
        bindings.bindVertex(slot, buffer, offset, length);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, slot);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, buffer);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, offset);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, length);
    }

    @Override
    public void vertexBufferUnbound(int slot) {
        command(VERTEX_UNBIND);
        requirePass();
        bindings.unbindVertex(slot);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, slot);
    }

    @Override
    public void indexBufferBound(SemanticResourceId buffer, SemanticDrawState.IndexEncoding encoding) {
        command(INDEX_BIND);
        requirePass();
        resources.requireClass(buffer, SemanticResourceDescriptor.ResourceClass.BUFFER);
        Objects.requireNonNull(encoding, "encoding");
        bindings.bindIndex(buffer, encoding);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, buffer);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, encoding);
    }

    @Override
    public void indexBufferUnbound(SemanticDrawState.IndexEncoding encoding) {
        command(INDEX_UNBIND);
        requirePass();
        bindings.unbindIndex(encoding);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, encoding);
    }

    @Override
    public void uniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        command(UNIFORM);
        requirePass();
        resources.requireBufferRange(buffer, offset, length);
        bindings.bindUniform(name, buffer, offset, length);
        dynamicUniformPending = false;
        currentFingerprint = SemanticFingerprint.addText(currentFingerprint, name);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, buffer);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, offset);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, length);
    }

    @Override
    public void dynamicUniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        command(DYNAMIC_UNIFORM);
        requirePass();
        resources.requireBufferRange(buffer, offset, length);
        bindings.bindDynamicUniform(name, buffer, offset, length);
        dynamicUniformPending = true;
        currentFingerprint = SemanticFingerprint.addText(currentFingerprint, name);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, buffer);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, offset);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, length);
    }

    @Override
    public void textureBound(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        command(TEXTURE_BIND);
        requirePass();
        resources.requireTextureView(textureView);
        resources.requireClass(sampler, SemanticResourceDescriptor.ResourceClass.SAMPLER);
        bindings.bindTexture(name, textureView, sampler);
        currentFingerprint = SemanticFingerprint.addText(currentFingerprint, name);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, textureView);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, sampler);
    }

    @Override
    public void textureUnbound(String name) {
        command(TEXTURE_UNBIND);
        requirePass();
        bindings.unbindTexture(name);
        currentFingerprint = SemanticFingerprint.addText(currentFingerprint, name);
    }

    @Override
    public void scissorChanged(boolean enabled, int x, int y, int width, int height) {
        command(SCISSOR);
        requirePass();
        if (enabled && (x < 0 || y < 0 || width < 0 || height < 0)) {
            throw new IllegalStateException("Replay scissor rectangle is invalid");
        }
        bindings.setScissor(enabled, x, y, width, height);
        long result = SemanticFingerprint.addBoolean(currentFingerprint, enabled);
        result = SemanticFingerprint.add(result, x);
        result = SemanticFingerprint.add(result, y);
        result = SemanticFingerprint.add(result, width);
        currentFingerprint = SemanticFingerprint.add(result, height);
    }

    @Override
    public void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        command(DRAW);
        requirePass();
        validateDraw(state, firstElement, elementCount, instanceCount, firstInstance, indexed, indexEncoding);
        currentFingerprint = addDrawStateFingerprint(currentFingerprint, state);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, baseVertex);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, firstElement);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, elementCount);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, instanceCount);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, firstInstance);
        currentFingerprint = SemanticFingerprint.addBoolean(currentFingerprint, indexed);
        currentFingerprint = SemanticFingerprint.addObject(currentFingerprint, indexEncoding);
        if (!bindings.matches(state)) throw new IllegalStateException("Replay draw state diverged from binding events");
        bindings.clearDynamicUniforms();
        dynamicUniformPending = false;
        drawWriteWindow = elementCount > 0;
    }

    private long pipelineFingerprint(PipelineState pipeline) {
        Long cached = pipelineFingerprints.get(pipeline);
        if (cached != null) return cached;
        long digest = SemanticFingerprint.addObject(SemanticFingerprint.begin(), pipeline);
        pipelineFingerprints.put(pipeline, digest);
        return digest;
    }

    /** Adds a draw fact without re-expanding the immutable linked pipeline metadata. */
    private long addDrawStateFingerprint(long current, SemanticDrawState state) {
        long result = SemanticFingerprint.add(current, pipelineFingerprint(state.pipeline()));
        result = SemanticFingerprint.add(result, state.vertexBufferCount());
        for (int index = 0; index < state.vertexBufferCount(); ++index) {
            result = SemanticFingerprint.add(result, state.vertexBufferSlot(index));
            result = SemanticFingerprint.addResource(result, state.vertexBufferResource(index));
            result = SemanticFingerprint.add(result, state.vertexBufferOffset(index));
            result = SemanticFingerprint.add(result, state.vertexBufferLength(index));
        }
        result = SemanticFingerprint.addResource(result, state.indexBuffer());
        result = SemanticFingerprint.addObject(result, state.indexEncoding());
        result = SemanticFingerprint.add(result, state.uniformCount());
        for (int index = 0; index < state.uniformCount(); ++index) {
            result = SemanticFingerprint.addText(result, state.uniformName(index));
            result = SemanticFingerprint.addResource(result, state.uniformResource(index));
            result = SemanticFingerprint.add(result, state.uniformOffset(index));
            result = SemanticFingerprint.add(result, state.uniformLength(index));
        }
        result = SemanticFingerprint.add(result, state.textureCount());
        for (int index = 0; index < state.textureCount(); ++index) {
            result = SemanticFingerprint.addText(result, state.textureName(index));
            result = SemanticFingerprint.addResource(result, state.textureView(index));
            result = SemanticFingerprint.addResource(result, state.sampler(index));
        }
        result = SemanticFingerprint.addBoolean(result, state.scissorEnabled());
        result = SemanticFingerprint.add(result, state.scissorX());
        result = SemanticFingerprint.add(result, state.scissorY());
        result = SemanticFingerprint.add(result, state.scissorWidth());
        return SemanticFingerprint.add(result, state.scissorHeight());
    }

    @Override
    public void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset, int drawCount,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        command(INDIRECT);
        requirePass();
        if (drawCount < 0) throw new IllegalStateException("Indirect draw count is negative");
        resources.requireBufferRange(commandBuffer, offset, Math.multiplyExact((long)drawCount,
                indexed ? 20L : 16L));
        validateDraw(state, 0, 0, 1, 0, indexed, indexEncoding);
        long result = addDrawStateFingerprint(currentFingerprint, state);
        result = SemanticFingerprint.addResource(result, commandBuffer);
        result = SemanticFingerprint.add(result, offset);
        result = SemanticFingerprint.add(result, drawCount);
        result = SemanticFingerprint.addBoolean(result, indexed);
        currentFingerprint = SemanticFingerprint.addObject(result, indexEncoding);
        if (!bindings.matches(state)) throw new IllegalStateException("Replay indirect state diverged from binding events");
        bindings.clearDynamicUniforms();
        dynamicUniformPending = false;
        drawWriteWindow = drawCount > 0;
    }

    @Override
    public void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset, int drawCount,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding, List<SemanticDrawPacket> decodedDraws) {
        indirectDraw(state, commandBuffer, offset, drawCount, indexed, indexEncoding, decodedDraws, false);
    }

    @Override
    public void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset, int drawCount,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding, List<SemanticDrawPacket> decodedDraws,
            boolean decodeComplete) {
        Objects.requireNonNull(decodedDraws, "decodedDraws");
        indirectDraw(state, commandBuffer, offset, drawCount, indexed, indexEncoding);
        if (!decodeComplete) throw new IllegalStateException("Replay indirect command bytes were not decoded");
        if (decodedDraws.size() > drawCount) {
            throw new IllegalStateException("Replay indirect child count exceeds packet draw count");
        }
        for (SemanticDrawPacket child : decodedDraws) {
            if (child.indexed() != indexed || child.indexEncoding() != indexEncoding
                    || !child.pipeline().equals(state.pipeline())) {
                throw new IllegalStateException("Replay indirect child state diverged from packet state");
            }
            if (!bindings.matches(child.stateView())) {
                throw new IllegalStateException("Replay indirect child bindings diverged from packet state");
            }
            validateDraw(child.stateView(), child.firstElement(), child.elementCount(), child.instanceCount(),
                    child.firstInstance(), child.indexed(), child.indexEncoding());
        }
    }

    @Override
    public void renderPassEnded() {
        command(PASS_END);
        requirePass();
        if (dynamicUniformPending || bindings.hasDynamicUniforms()) {
            throw new IllegalStateException("Dynamic uniform escaped its draw");
        }
        activePass = null;
        bindings.clear();
        clearWriteWindow = false;
        drawWriteWindow = false;
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, PASS_END);
    }

    @Override
    public void presented(SemanticResourceId textureView, int width, int height) {
        command(PRESENT);
        if (activePass != null || width <= 0 || height <= 0) throw new IllegalStateException("Replay presentation is invalid");
        resources.requireTextureView(textureView);
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, textureView);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, width);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, height);
        if (traceWriter != null) {
            try {
                currentPresentationCount = Math.incrementExact(currentPresentationCount);
            } catch (ArithmeticException overflow) {
                rejectTrace("Semantic presentation count overflowed");
            }
            currentPresentedResource = textureView.value();
            currentPresentedWidth = width;
            currentPresentedHeight = height;
        }
    }

    @Override
    public void submitted(long submitIndex, long commandCount) {
        command(SUBMIT);
        if (activePass != null || submitIndex < 0L || submitIndex <= lastSubmitIndex
                || commandCount != currentCommandCount) {
            throw new IllegalStateException("Replay submission boundary is invalid");
        }
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, submitIndex);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, commandCount);
        lastSubmissionFingerprint = currentFingerprint;
        lastSubmissionCommandCount = commandCount;
        lastSubmitIndex = submitIndex;
        ++submissions;
        if (traceWriter != null) {
            traceAwaitingSeal = true;
            pendingPresentationCount = currentPresentationCount;
            pendingPresentedResource = currentPresentedResource;
            pendingPresentedWidth = currentPresentedWidth;
            pendingPresentedHeight = currentPresentedHeight;
            currentPresentationCount = 0;
            currentPresentedResource = -1L;
            currentPresentedWidth = 0;
            currentPresentedHeight = 0;
        }
        currentCommandCount = 0L;
        currentFingerprint = SemanticFingerprint.begin();
        currentCommandKinds = 0L;
    }

    /**
     * Publishes the just-completed submission only after its transient resources
     * have been synchronously released. This keeps the retained-resource count
     * and digest on the same physical submission boundary.
     */
    public void sealCompletedSubmissionTrace() {
        if (traceWriter == null) return;
        if (!traceAwaitingSeal) rejectTrace("Semantic submission trace was sealed more than once");
        traceWriter.recordSubmission(lastSubmitIndex, lastSubmissionCommandCount, lastSubmissionFingerprint,
                resources.size(), pendingPresentationCount, pendingPresentedResource,
                pendingPresentedWidth, pendingPresentedHeight);
        traceAwaitingSeal = false;
        pendingPresentationCount = 0;
        pendingPresentedResource = -1L;
        pendingPresentedWidth = 0;
        pendingPresentedHeight = 0;
    }

    @Override
    public void timestampWritten(SemanticResourceId queryPool, int index) {
        command(TIMESTAMP);
        resources.requireClass(queryPool, SemanticResourceDescriptor.ResourceClass.QUERY_POOL);
        SemanticResourceDescriptor.QueryPool pool = (SemanticResourceDescriptor.QueryPool)resources.descriptor(queryPool);
        if (index < 0 || index >= pool.capacity()) throw new IllegalStateException("Replay timestamp is out of range");
        currentFingerprint = SemanticFingerprint.addResource(currentFingerprint, queryPool);
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, index);
    }

    @Override
    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        command(FENCE);
        if (submitIndex < 0L || timeoutNanos < 0L) throw new IllegalStateException("Replay fence wait is invalid");
        long result = SemanticFingerprint.add(currentFingerprint, submitIndex);
        result = SemanticFingerprint.add(result, timeoutNanos);
        currentFingerprint = SemanticFingerprint.addBoolean(result, completed);
    }

    @Override
    public void commandSourceClosed(boolean device) {
        command(SOURCE_CLOSE);
        if (activePass != null) throw new IllegalStateException("Replay source closed with an active pass");
        bindings.clear();
        currentFingerprint = SemanticFingerprint.addBoolean(currentFingerprint, device);
        if (!device) return;
        sourceClosed = true;
        int invalidatedResources = resources.size();
        resources.clearOnSourceClose();
        completeTraceOnDeviceClose(invalidatedResources);
    }

    public State state() {
        return new State(activePass != null, dynamicUniformPending, sourceClosed, currentCommandCount, totalCommandCount,
                submissions, lastSubmitIndex, lastSubmissionFingerprint, lastSubmissionCommandCount, resources.size());
    }

    public long lastSubmissionFingerprint() {
        return lastSubmissionFingerprint;
    }

    public long lastFrameViewFingerprint() {
        return lastFrameViewFingerprint;
    }

    private void validateDraw(SemanticDrawState state, int firstElement, int elementCount, int instanceCount,
            int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        Objects.requireNonNull(state, "state");
        if (firstElement < 0 || elementCount < 0 || instanceCount <= 0 || firstInstance < 0
                || indexed != (indexEncoding != null) || state.pipeline() == null
                || !state.pipeline().shaders().executable()) {
            throw new IllegalStateException("Replay draw range or executable state is invalid");
        }
        if (indexed && (state.indexBuffer() == null || state.indexEncoding() != indexEncoding)) {
            throw new IllegalStateException("Replay draw index state is invalid");
        }
        for (int index = 0; index < state.vertexBufferCount(); ++index) {
            resources.requireBufferRange(state.vertexBufferResource(index), state.vertexBufferOffset(index),
                    state.vertexBufferLength(index));
        }
        for (PipelineState.VertexBinding binding : state.pipeline().vertexBindings()) {
            boolean found = false;
            for (int index = 0; index < state.vertexBufferCount(); ++index) {
                if (state.vertexBufferSlot(index) == binding.slot()) {
                    found = true;
                    break;
                }
            }
            if (!found) throw new IllegalStateException("Replay draw is missing a pipeline vertex binding");
        }
        for (int index = 0; index < state.uniformCount(); ++index) {
            resources.requireBufferRange(state.uniformResource(index), state.uniformOffset(index),
                    state.uniformLength(index));
        }
        for (int index = 0; index < state.textureCount(); ++index) {
            resources.requireTextureView(state.textureView(index));
            resources.requireClass(state.sampler(index), SemanticResourceDescriptor.ResourceClass.SAMPLER);
        }
    }

    private void validateColorTargetWrite(SemanticResourceId textureView, int colorAttachmentIndex,
            RenderTargetWriteOrigin origin) {
        if (colorAttachmentIndex < 0 || colorAttachmentIndex >= activePass.colorAttachments().size()) {
            throw new IllegalStateException("Render-target color attachment index is invalid");
        }
        RenderPassState.ColorAttachment attachment = activePass.colorAttachments().get(colorAttachmentIndex);
        if (origin == RenderTargetWriteOrigin.PASS_CLEAR) {
            if (!attachment.textureView().filter(textureView::equals).isPresent()) {
                throw new IllegalStateException("Render-target clear does not match the active color attachment");
            }
            if (!clearWriteWindow || !attachment.clear()) {
                throw new IllegalStateException("Render-target clear is not enabled for the active color attachment");
            }
        } else if (origin == RenderTargetWriteOrigin.RESOLVE) {
            if (!attachment.lifecycle().orElseThrow().resolveTextureView().filter(textureView::equals).isPresent()) {
                throw new IllegalStateException("Render-target resolve does not match the active color attachment");
            }
        } else if (origin == RenderTargetWriteOrigin.DISCARD) {
            if (!attachment.textureView().filter(textureView::equals).isPresent()
                    || attachment.lifecycle().orElseThrow().storeOperation() != RenderPassState.StoreOperation.DISCARD) {
                throw new IllegalStateException("Render-target discard does not match the active color attachment");
            }
        } else {
            if (!attachment.textureView().filter(textureView::equals).isPresent()) {
                throw new IllegalStateException("Render-target draw does not match the active color attachment");
            }
            if (!drawWriteWindow) {
                throw new IllegalStateException("Render-target color write is not preceded by a physical draw");
            }
        }
    }

    private void validateDepthTargetWrite(SemanticResourceId textureView, int colorAttachmentIndex,
            RenderTargetWriteOrigin origin) {
        if (colorAttachmentIndex != -1) throw new IllegalStateException("Depth write has a color attachment index");
        RenderPassState.DepthAttachment attachment = activePass.depthAttachment()
                .orElseThrow(() -> new IllegalStateException("Render-target depth write has no active attachment"));
        if (origin == RenderTargetWriteOrigin.PASS_CLEAR) {
            if (!attachment.textureView().equals(textureView)) {
                throw new IllegalStateException("Render-target clear does not match the active depth attachment");
            }
            if (!clearWriteWindow || !attachment.clear()) {
                throw new IllegalStateException("Render-target clear is not enabled for the active depth attachment");
            }
        } else if (origin == RenderTargetWriteOrigin.RESOLVE) {
            if (!attachment.lifecycle().resolveTextureView().filter(textureView::equals).isPresent()) {
                throw new IllegalStateException("Render-target resolve does not match the active depth attachment");
            }
        } else if (origin == RenderTargetWriteOrigin.DISCARD) {
            if (!attachment.textureView().equals(textureView)
                    || attachment.lifecycle().storeOperation() != RenderPassState.StoreOperation.DISCARD) {
                throw new IllegalStateException("Render-target discard does not match the active depth attachment");
            }
        } else {
            if (!attachment.textureView().equals(textureView)) {
                throw new IllegalStateException("Render-target draw does not match the active depth attachment");
            }
            if (!drawWriteWindow) {
                throw new IllegalStateException("Render-target depth write is not preceded by a physical draw");
            }
        }
    }

    private void command(long tag) {
        requireSourceOpen();
        if (tag != PASS_BEGIN && tag != RENDER_TARGET_WRITE) clearWriteWindow = false;
        if (tag != DRAW && tag != INDIRECT && tag != RENDER_TARGET_WRITE) drawWriteWindow = false;
        if (traceWriter != null && traceAwaitingSeal) {
            rejectTrace("A new semantic command arrived before the previous submission was sealed");
        }
        ++currentCommandCount;
        ++totalCommandCount;
        currentFingerprint = SemanticFingerprint.add(currentFingerprint, tag);
        if (traceWriter != null) currentCommandKinds |= 1L << tag;
    }

    private void requirePass() {
        if (activePass == null) throw new IllegalStateException("Replay command is outside a render pass");
    }

    private void requireSourceOpen() {
        if (sourceClosed) throw new IllegalStateException("Replay command source is closed");
    }

    private void rejectBoundResource(SemanticResourceId id) {
        if (activePass != null) {
            for (RenderPassState.ColorAttachment attachment : activePass.colorAttachments()) {
                if (attachment.textureView().filter(id::equals).isPresent()) {
                    throw new IllegalStateException("Replay cannot close an active color attachment");
                }
                if (attachment.lifecycle().flatMap(RenderPassState.AttachmentLifecycle::resolveTextureView)
                        .filter(id::equals).isPresent()) {
                    throw new IllegalStateException("Replay cannot close an active color resolve attachment");
                }
            }
            if (activePass.depthAttachment().filter(value -> value.textureView().equals(id)).isPresent()) {
                throw new IllegalStateException("Replay cannot close an active depth attachment");
            }
            if (activePass.depthAttachment()
                    .flatMap(value -> value.lifecycle().resolveTextureView())
                    .filter(id::equals).isPresent()) {
                throw new IllegalStateException("Replay cannot close an active depth resolve attachment");
            }
        }
        if (bindings.references(id)) throw new IllegalStateException("Replay cannot close a bound resource");
    }

    private void completeTraceOnDeviceClose(int invalidatedResources) {
        if (traceWriter == null) return;
        if (traceAwaitingSeal) rejectTrace("Device closed with an unsealed semantic submission");
        if (currentCommandCount <= 0L || currentCommandKinds == 0L) {
            rejectTrace("Device closed without a terminal semantic transaction");
        }
        traceWriter.complete(currentCommandCount, currentFingerprint, currentCommandKinds, invalidatedResources);
    }

    private void rejectTrace(String message) {
        traceWriter.reject(message);
    }

    public record State(boolean renderPassActive, boolean dynamicUniformPending, boolean sourceClosed,
            long currentCommandCount, long totalCommandCount, long submissions, long lastSubmitIndex,
            long lastSubmissionFingerprint, long lastSubmissionCommandCount, int retainedResources) {
        public State {
            if (currentCommandCount < 0L || totalCommandCount < currentCommandCount || submissions < 0L
                    || lastSubmitIndex < -1L || lastSubmissionCommandCount < 0L || retainedResources < 0) {
                throw new IllegalArgumentException("Invalid replay oracle state");
            }
        }
    }
}
