package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;
import java.util.Optional;
import java.util.List;

/**
 * Synchronous reducer for resource, transfer, pass, binding, draw, and submit commands.
 * It forwards inline and retains only the currently active pass.
 */
public final class SynchronousSemanticStream {
    private final OwnedSemanticAssets assets;
    private SemanticCommandSink sink;
    private final CurrentDrawBindings bindings;
    private final OwnedSemanticAssets.RenderTargetWrite[] activeColorWrites =
            new OwnedSemanticAssets.RenderTargetWrite[8];
    private final OwnedSemanticAssets.RenderTargetWrite[] activeColorResolveWrites =
            new OwnedSemanticAssets.RenderTargetWrite[8];
    private Thread owner;
    private RenderPassState activePass;
    private OwnedSemanticAssets.RenderTargetWrite activeDepthWrite;
    private OwnedSemanticAssets.RenderTargetWrite activeDepthResolveWrite;
    private long currentCommandCount;
    private long totalCommandCount;
    private long submissionCount;
    private long lastSubmitIndex = -1L;

    public SynchronousSemanticStream(OwnedSemanticAssets assets, SemanticStateCatalog stateCatalog,
            SemanticCommandSink sink, int maximumNamedBindings) {
        this.assets = Objects.requireNonNull(assets, "assets");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.bindings = new CurrentDrawBindings(stateCatalog, maximumNamedBindings);
    }

    /**
     * Attaches one additional synchronous consumer before the first captured command.
     * Renderer integration uses this single assignment so every consumer observes the same
     * borrowed window; attaching after ownership is established is rejected rather than creating
     * a split stream with different resource histories.
     */
    public void attachSink(SemanticCommandSink additional) {
        Objects.requireNonNull(additional, "additional");
        if (owner != null) throw new IllegalStateException("semantic stream already has an owner");
        sink = new SemanticCommandFanout(sink, additional);
    }

    public void registerResource(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        enterCommand();
        assets.register(id, descriptor);
        sink.resourceRegistered(id, descriptor);
    }

    /** Publishes a bounded fail-closed reason while preserving the physical callback path. */
    public void captureRejected(String reason) {
        sink.captureRejected(Objects.requireNonNull(reason, "reason"));
    }

    public ContentPromotion promote(SemanticContentSlice destination, BorrowedByteWindow source) {
        enterCommand();
        ContentPromotion promotion = assets.promote(destination, source);
        sink.resourceContentPromoted(destination, promotion, source);
        return promotion;
    }

    public long borrow(SemanticContentSlice destination, BorrowedByteWindow source) {
        enterCommand();
        Objects.requireNonNull(source, "source");
        if (source.length() != destination.length()) {
            throw new IllegalArgumentException("Borrowed buffer bytes do not match their destination range");
        }
        long version = assets.markExternallyModified(destination);
        sink.resourceContentBorrowed(destination, source, version);
        return version;
    }

    public ContentPromotion promoteTexture(SemanticTextureRegion destination, BorrowedByteWindow source) {
        enterCommand();
        ContentPromotion promotion = assets.promoteTexture(destination, source);
        sink.textureContentPromoted(destination, promotion, source);
        return promotion;
    }

    public long borrowTexture(SemanticTextureRegion destination, BorrowedByteWindow source) {
        enterCommand();
        Objects.requireNonNull(source, "source");
        SemanticResourceDescriptor.Texture texture = requireSingleLayerTextureRegion(destination, null);
        long requiredBytes = Math.multiplyExact(Math.multiplyExact((long)destination.width(), destination.height()),
                texture.format().byteSize());
        if (source.length() != requiredBytes) {
            throw new IllegalArgumentException("Borrowed texture bytes do not match their destination region");
        }
        long version = assets.markExternallyModified(destination);
        sink.textureContentBorrowed(destination, source, version);
        return version;
    }

    public ContentPromotion copy(SemanticContentSlice source, SemanticContentSlice destination) {
        enterCommand();
        ContentPromotion promotion = assets.copy(source, destination);
        sink.resourceContentCopied(source, destination, promotion);
        return promotion;
    }

    /**
     * Completes one physical buffer-copy command when the source bytes are still
     * borrowed from Minecraft's active mapping. The command remains one
     * {@code RESOURCE_COPY} event for every sink; the bytes are promoted directly
     * into the destination's bounded owned store instead of first creating a
     * second source asset or a deferred copy task.
     */
    public ContentPromotion copyFromBorrowedSource(SemanticContentSlice source,
            BorrowedByteWindow sourceBytes, SemanticContentSlice destination) {
        enterCommand();
        requireContentSlice(source);
        requireContentSlice(destination);
        Objects.requireNonNull(sourceBytes, "sourceBytes");
        if (source.length() != destination.length() || source.length() != sourceBytes.length()) {
            throw new IllegalArgumentException("Borrowed buffer copy ranges differ");
        }
        ContentPromotion promotion = assets.promote(destination, sourceBytes);
        sink.resourceContentCopied(source, destination, promotion);
        return promotion;
    }

    public long copyWithoutOwnership(SemanticContentSlice source, SemanticContentSlice destination) {
        enterCommand();
        requireContentSlice(source);
        requireContentSlice(destination);
        if (source.length() != destination.length()) {
            throw new IllegalArgumentException("Buffer copy ranges differ");
        }
        long version = assets.markExternallyModified(destination);
        sink.resourceCopied(source, destination, version);
        return version;
    }

    public long markExternallyModified(SemanticResourceId id) {
        enterCommand();
        long version = assets.markExternallyModified(id);
        sink.resourceExternallyModified(id, version);
        return version;
    }

    public void clearColor(SemanticTextureRegion region, float red, float green, float blue, float alpha) {
        enterCommand();
        requireTextureRegion(region, SemanticFormat.Aspect.COLOR);
        requireFiniteColor(red, green, blue, alpha);
        long version = assets.markExternallyModified(region);
        sink.colorCleared(region, red, green, blue, alpha, version);
    }

    public void clearColorAndDepth(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height) {
        enterCommand();
        requireTextureRegion(colorRegion, SemanticFormat.Aspect.COLOR);
        requireDepthTextureRegion(depthRegion);
        requireFiniteColor(red, green, blue, alpha);
        if (!Double.isFinite(depth) || regional && (x < 0 || y < 0 || width <= 0 || height <= 0)) {
            throw new IllegalArgumentException("Invalid color/depth clear");
        }
        long colorVersion = assets.markExternallyModified(colorRegion);
        long depthVersion = assets.markExternallyModified(depthRegion);
        sink.colorAndDepthCleared(colorRegion, red, green, blue, alpha, depthRegion, depth, regional,
                x, y, width, height, colorVersion, depthVersion);
    }

    public void clearDepth(SemanticTextureRegion region, double depth) {
        enterCommand();
        requireDepthTextureRegion(region);
        if (!Double.isFinite(depth)) throw new IllegalArgumentException("Depth clear value must be finite");
        long version = assets.markExternallyModified(region);
        sink.depthCleared(region, depth, version);
    }

    public void copyBufferToTexture(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination) {
        enterCommand();
        requireBufferSlice(source);
        SemanticResourceDescriptor.Texture texture = requireSingleLayerTextureRegion(destination, null);
        if (sourceX < 0 || sourceY < 0 || sourceWidth <= 0 || sourceHeight <= 0
                || sourceX > sourceWidth - destination.width()
                || sourceY > sourceHeight - destination.height()) {
            throw new IllegalArgumentException("Texture copy exceeds its source grid");
        }
        long requiredBytes = Math.multiplyExact(Math.multiplyExact((long)sourceWidth, sourceHeight),
                texture.format().byteSize());
        if (requiredBytes > source.length()) {
            throw new IllegalArgumentException("Texture copy source grid exceeds its buffer slice");
        }
        SemanticContentSlice sourceContent = new SemanticContentSlice(source.buffer(), 0, source.offset(),
                requiredBytes);
        if (!assets.hasKnownContent(sourceContent)) {
            // Preserve the physical command and fail closed when a backend-owned staging source
            // was not observed. The destination remains unknown; no guessed texels enter the
            // immutable semantic package.
            long version = assets.markExternallyModified(destination);
            sink.captureRejected("BUFFER_TO_TEXTURE_SOURCE_UNOWNED source=" + sourceContent);
            sink.bufferToTextureCopied(source, sourceX, sourceY, sourceWidth, sourceHeight, destination, version);
            return;
        }
        ContentPromotion promotion = assets.copyBufferToTexture(source, sourceX, sourceY, sourceWidth,
                sourceHeight, destination);
        sink.bufferToTextureCopied(source, sourceX, sourceY, sourceWidth, sourceHeight, destination,
                promotion.resourceVersion());
    }

    public void copyTextureToBuffer(SemanticTextureRegion source, SemanticBufferSlice destination) {
        enterCommand();
        SemanticResourceDescriptor.Texture texture = requireSingleLayerTextureRegion(source, null);
        requireBufferSlice(destination);
        long requiredBytes = Math.multiplyExact(Math.multiplyExact((long)source.width(), source.height()),
                texture.format().byteSize());
        if (requiredBytes > destination.length()) {
            throw new IllegalArgumentException("Texture copy exceeds its destination buffer slice");
        }
        SemanticContentSlice written = new SemanticContentSlice(destination.buffer(), 0,
                destination.offset(), requiredBytes);
        long version = assets.markExternallyModified(written);
        sink.textureToBufferCopied(source, destination, version);
    }

    public void copyTexture(SemanticTextureRegion source, SemanticTextureRegion destination) {
        enterCommand();
        requireSingleLayerTextureRegion(source, null);
        requireSingleLayerTextureRegion(destination, null);
        if (source.width() != destination.width() || source.height() != destination.height()) {
            throw new IllegalArgumentException("Texture copy extents differ");
        }
        long version = assets.markExternallyModified(destination);
        sink.textureCopied(source, destination, version);
    }

    public void closeResource(SemanticResourceId id) {
        enterCommand();
        releaseResource(id);
    }

    /**
     * Ends a source resource lifetime immediately after its submission boundary.
     * The release is deliberately outside the next command count: the resource
     * was consumed by the submission that just completed, not by a future one.
     */
    public void releaseResourceAfterSubmission(SemanticResourceId id) {
        requireOwner();
        if (activePass != null || bindings.callbackActive()) {
            throw new IllegalStateException("Post-submission release crossed active semantic state");
        }
        ensureResourceNotBound(id);
        assets.close(id);
        sink.resourceReleasedAfterSubmission(id);
    }

    public void observeTransientSlice(SemanticResourceId buffer, long offset, long length, boolean cpuMapped) {
        enterCommand();
        requireBufferRange(buffer, offset, length);
        sink.transientSliceObserved(buffer, offset, length, cpuMapped);
    }

    public void beginRenderPass(RenderPassState pass) {
        enterCommand();
        if (activePass != null) throw new IllegalStateException("A render pass is already active");
        validateAttachments(Objects.requireNonNull(pass, "pass"));
        prepareActiveRenderTargets(pass);
        activePass = pass;
        sink.renderPassStarted(pass);
        recordPassClearWrites(pass);
    }

    public void bindPipeline(PipelineState value) {
        enterPassCommand();
        sink.pipelineBound(bindings.bindPipeline(value));
    }

    public void bindVertexBuffer(int slot, SemanticBufferSlice value) {
        Objects.requireNonNull(value, "value");
        bindVertexBuffer(slot, value.buffer(), value.offset(), value.length());
    }

    public void bindVertexBuffer(int slot, SemanticResourceId resource, long offset, long length) {
        enterPassCommand();
        requireBufferRange(resource, offset, length);
        bindings.bindVertexBuffer(slot, resource, offset, length);
        sink.vertexBufferBound(slot, resource, offset, length);
    }

    public void unbindVertexBuffer(int slot) {
        enterPassCommand();
        bindings.unbindVertexBuffer(slot);
        sink.vertexBufferUnbound(slot);
    }

    public void bindIndexBuffer(SemanticResourceId value, SemanticDrawState.IndexEncoding encoding) {
        enterPassCommand();
        requireResourceClass(value, SemanticResourceDescriptor.ResourceClass.BUFFER);
        bindings.bindIndexBuffer(value, encoding);
        sink.indexBufferBound(value, encoding);
    }

    public void unbindIndexBuffer(SemanticDrawState.IndexEncoding encoding) {
        enterPassCommand();
        bindings.unbindIndexBuffer(encoding);
        sink.indexBufferUnbound(encoding);
    }

    public void bindUniform(String name, SemanticBufferSlice value) {
        Objects.requireNonNull(value, "value");
        bindUniform(name, value.buffer(), value.offset(), value.length());
    }

    public void bindUniform(String name, SemanticResourceId resource, long offset, long length) {
        enterPassCommand();
        requireBufferRange(resource, offset, length);
        bindings.bindUniform(name, resource, offset, length);
        sink.uniformBound(name, resource, offset, length);
    }

    /**
     * Records an immediate-mode uniform upload whose lifetime ends with the
     * next physical draw. Minecraft's batch path binds these directly in GL
     * rather than inserting them into the render-pass uniform map.
     */
    public void bindDynamicUniform(String name, SemanticResourceId resource, long offset, long length) {
        enterPassCommand();
        requireBufferRange(resource, offset, length);
        bindings.bindDynamicUniform(name, resource, offset, length);
        sink.dynamicUniformBound(name, resource, offset, length);
    }

    public void bindTexture(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        enterPassCommand();
        requireResourceClass(textureView, SemanticResourceDescriptor.ResourceClass.TEXTURE_VIEW);
        requireResourceClass(sampler, SemanticResourceDescriptor.ResourceClass.SAMPLER);
        bindings.bindTexture(name, textureView, sampler);
        sink.textureBound(name, textureView, sampler);
    }

    public void unbindTexture(String name) {
        enterPassCommand();
        bindings.unbindTexture(name);
        sink.textureUnbound(name);
    }

    public void setScissor(boolean enabled, int x, int y, int width, int height) {
        enterPassCommand();
        if (enabled && (x < 0 || y < 0 || width < 0 || height < 0)) {
            throw new IllegalArgumentException("Invalid scissor rectangle");
        }
        bindings.setScissor(enabled, x, y, width, height);
        sink.scissorChanged(enabled, x, y, width, height);
    }

    public void draw(int baseVertex, int firstElement, int elementCount, int instanceCount, int firstInstance) {
        draw(baseVertex, firstElement, elementCount, instanceCount, firstInstance,
                bindings.hasIndexBufferUnchecked(), bindings.indexEncodingUnchecked());
    }

    public void draw(int baseVertex, int firstElement, int elementCount, int instanceCount, int firstInstance,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        enterPassCommand();
        if (indexed != (indexEncoding != null)) throw new IllegalArgumentException("Invalid draw index mode");
        bindings.validateForDraw(firstElement, elementCount, instanceCount, firstInstance, indexed, indexEncoding);
        PipelineState pipeline = bindings.pipelineUnchecked();
        boolean completed = false;
        bindings.openCallback();
        try {
            sink.draw(bindings, baseVertex, firstElement, elementCount, instanceCount, firstInstance, indexed,
                    indexEncoding);
            completed = true;
        } finally {
            bindings.closeCallback();
            bindings.clearDynamicUniforms();
        }
        if (completed && elementCount > 0) recordDrawWrites(pipeline);
    }

    /**
     * Captures one physical multi-draw transaction without flattening its child boundaries.  The
     * current bindings are snapshotted once per child while the callback is open, then dynamic
     * bindings are consumed as one command exactly after all children have been observed.
     */
    public void multiDraw(List<DrawCall> calls) {
        enterPassCommand();
        Objects.requireNonNull(calls, "calls");
        List<DrawCall> immutableCalls = List.copyOf(calls);
        PipelineState pipeline = bindings.pipelineUnchecked();
        java.util.ArrayList<SemanticDrawPacket> packets = new java.util.ArrayList<>(immutableCalls.size());
        for (DrawCall call : immutableCalls) {
            Objects.requireNonNull(call, "multi-draw call");
            if (call.indexed() != (call.indexEncoding() != null)) {
                throw new IllegalArgumentException("Invalid multi-draw index mode");
            }
            bindings.validateForDraw(call.firstElement(), call.elementCount(), call.instanceCount(),
                    call.firstInstance(), call.indexed(), call.indexEncoding());
            packets.add(SemanticDrawPacket.capture(bindings, call.baseVertex(), call.firstElement(),
                    call.elementCount(), call.instanceCount(), call.firstInstance(), call.indexed(),
                    call.indexEncoding()));
        }
        boolean completed = false;
        bindings.openCallback();
        try {
            sink.multiDraw(new SemanticMultiDrawPacket(packets));
            completed = true;
        } finally {
            bindings.closeCallback();
            bindings.clearDynamicUniforms();
        }
        if (completed) {
            for (SemanticDrawPacket packet : packets) {
                if (packet.elementCount() > 0) recordDrawWrites(pipeline);
            }
        }
    }

    public void indirectDraw(SemanticResourceId commandBuffer, long offset, int drawCount, boolean indexed,
            SemanticDrawState.IndexEncoding indexEncoding) {
        enterPassCommand();
        requireBufferRange(commandBuffer, offset, Math.multiplyExact((long)drawCount, indexed ? 20L : 16L));
        if (drawCount < 0 || indexed != (indexEncoding != null)) {
            throw new IllegalArgumentException("Invalid indirect draw description");
        }
        bindings.validateForDraw(0, drawCount, 1, 0, indexed, indexEncoding);
        PipelineState pipeline = bindings.pipelineUnchecked();
        boolean completed = false;
        bindings.openCallback();
        try {
            sink.indirectDraw(bindings, commandBuffer, offset, drawCount, indexed, indexEncoding);
            completed = true;
        } finally {
            bindings.closeCallback();
            bindings.clearDynamicUniforms();
        }
        if (completed && drawCount > 0) recordDrawWrites(pipeline);
    }

    /** Primitive arguments read synchronously from the physical encoder callback. */
    public record DrawCall(int baseVertex, int firstElement, int elementCount, int instanceCount,
            int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        public DrawCall {
            if (indexElementModeInvalid(indexed, indexEncoding)) {
                throw new IllegalArgumentException("Invalid multi-draw index mode");
            }
        }

        private static boolean indexElementModeInvalid(boolean indexed,
                SemanticDrawState.IndexEncoding encoding) {
            return indexed != (encoding != null);
        }
    }

    public void endRenderPass() {
        enterPassCommand();
        if (bindings.hasDynamicUniforms()) {
            throw new IllegalStateException("A dynamic uniform was not consumed by a physical draw");
        }
        try {
            recordResolveWrites();
            recordDiscardWrites();
            sink.renderPassEnded();
        } finally {
            activePass = null;
            activeDepthWrite = null;
            activeDepthResolveWrite = null;
            for (int index = 0; index < activeColorWrites.length; ++index) {
                activeColorWrites[index] = null;
                activeColorResolveWrites[index] = null;
            }
            bindings.clear();
        }
    }

    public void present(SemanticResourceId textureView, int width, int height) {
        enterCommand();
        if (activePass != null || width <= 0 || height <= 0) {
            throw new IllegalStateException("Presentation requires a closed pass and positive extent");
        }
        requireResourceClass(textureView, SemanticResourceDescriptor.ResourceClass.TEXTURE_VIEW);
        sink.presented(textureView, width, height);
    }

    public void submit(long submitIndex) {
        enterCommand();
        if (activePass != null || submitIndex < 0L || submitIndex <= lastSubmitIndex) {
            throw new IllegalStateException("Submission order or render-pass state is invalid");
        }
        long closedCommandCount = currentCommandCount;
        sink.submitted(submitIndex, closedCommandCount);
        lastSubmitIndex = submitIndex;
        ++submissionCount;
        currentCommandCount = 0L;
    }

    public void writeTimestamp(SemanticResourceId queryPool, int index) {
        enterCommand();
        SemanticResourceDescriptor descriptor = assets.descriptor(queryPool);
        if (!(descriptor instanceof SemanticResourceDescriptor.QueryPool pool)
                || index < 0 || index >= pool.capacity()) {
            throw new IllegalArgumentException("Timestamp query is out of range");
        }
        sink.timestampWritten(queryPool, index);
    }

    public void awaitFence(long submitIndex, long timeoutNanos, boolean completed) {
        enterCommand();
        if (submitIndex < 0L || timeoutNanos < 0L) throw new IllegalArgumentException("Invalid fence wait");
        sink.fenceAwaited(submitIndex, timeoutNanos, completed);
    }

    public void closeCommandSource(boolean device) {
        enterCommand();
        if (activePass != null) throw new IllegalStateException("Command source closed with an active render pass");
        sink.commandSourceClosed(device);
    }

    public State state() {
        requireOwnerIfAssigned();
        return new State(activePass != null, currentCommandCount, totalCommandCount, submissionCount,
                bindings.uniformCountUnchecked(), bindings.textureCountUnchecked(),
                bindings.vertexBufferCountUnchecked(), bindings.callbackActive());
    }

    /**
     * The following predicates are intentionally allocation-free. They are
     * enabled only by the high-observation smoke mode to prove that the live
     * generic state is exactly the pass state OpenGL is about to consume.
     */
    public boolean matchesCurrentPipeline(PipelineState pipeline) {
        requireOwner();
        return bindings.matchesPipeline(pipeline);
    }

    public boolean matchesCurrentVertexBuffer(int slot, SemanticResourceId resource, long offset, long length) {
        requireOwner();
        return bindings.matchesVertexBuffer(slot, resource, offset, length);
    }

    public boolean hasNoCurrentVertexBuffer(int slot) {
        requireOwner();
        return bindings.hasNoVertexBuffer(slot);
    }

    public boolean matchesCurrentIndexBuffer(SemanticResourceId resource, SemanticDrawState.IndexEncoding encoding) {
        requireOwner();
        return bindings.matchesIndexBuffer(resource, encoding);
    }

    public boolean hasNoCurrentIndexBuffer() {
        requireOwner();
        return bindings.hasNoIndexBuffer();
    }

    public boolean matchesCurrentUniform(String name, SemanticResourceId resource, long offset, long length) {
        requireOwner();
        return bindings.matchesUniform(name, resource, offset, length);
    }

    public boolean matchesCurrentPersistentUniform(String name, SemanticResourceId resource, long offset,
            long length) {
        requireOwner();
        return bindings.matchesPersistentUniform(name, resource, offset, length);
    }

    public boolean matchesCurrentTexture(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        requireOwner();
        return bindings.matchesTexture(name, textureView, sampler);
    }

    public boolean matchesCurrentScissor(boolean enabled, int x, int y, int width, int height) {
        requireOwner();
        return bindings.matchesScissor(enabled, x, y, width, height);
    }

    public boolean matchesCurrentPersistentBindingCounts(int uniforms, int textures) {
        requireOwner();
        return bindings.persistentUniformCountUnchecked() == uniforms && bindings.textureCountUnchecked() == textures;
    }

    private void validateAttachments(RenderPassState pass) {
        for (RenderPassState.ColorAttachment attachment : pass.colorAttachments()) {
            attachment.textureView().ifPresent(view -> {
                requireColorAttachmentView(view);
                RenderPassState.AttachmentLifecycle lifecycle = attachment.lifecycle().orElseThrow();
                lifecycle.resolveTextureView().ifPresent(resolve -> requireColorAttachmentView(resolve));
                validateAttachmentLifecycle(view, lifecycle);
            });
        }
        pass.depthAttachment().ifPresent(attachment -> {
            requireDepthAttachmentView(attachment.textureView());
            attachment.lifecycle().resolveTextureView().ifPresent(resolve -> requireDepthAttachmentView(resolve));
            validateAttachmentLifecycle(attachment.textureView(), attachment.lifecycle());
        });
    }

    /**
     * Resolve metadata is executable only when it agrees with the actual texture/view facts.
     * Keeping this check at the semantic stream boundary prevents a backend from guessing sample
     * counts or silently resolving mismatched subresources.
     */
    private void validateAttachmentLifecycle(SemanticResourceId sourceViewId,
            RenderPassState.AttachmentLifecycle lifecycle) {
        SemanticResourceDescriptor.TextureView sourceView = textureView(sourceViewId);
        SemanticResourceDescriptor.Texture source = assets.textureDescriptorForView(sourceViewId);
        if (source.sampleCount() != lifecycle.sampleCount()) {
            throw new IllegalArgumentException("Attachment sample count does not match texture descriptor");
        }
        lifecycle.resolveTextureView().ifPresent(resolveId -> {
            SemanticResourceDescriptor.TextureView resolveView = textureView(resolveId);
            SemanticResourceDescriptor.Texture resolve = assets.textureDescriptorForView(resolveId);
            if (source.sampleCount() <= 1 || resolve.sampleCount() != 1
                    || sourceView.dimension() != resolveView.dimension()
                    || sourceView.aspect() != resolveView.aspect()
                    || sourceView.baseMipLevel() != resolveView.baseMipLevel()
                    || sourceView.mipLevels() != 1 || resolveView.mipLevels() != 1
                    || sourceView.baseArrayLayer() != resolveView.baseArrayLayer()
                    || sourceView.arrayLayerCount() != resolveView.arrayLayerCount()
                    || source.mipWidth(sourceView.baseMipLevel()) != resolve.mipWidth(resolveView.baseMipLevel())
                    || source.mipHeight(sourceView.baseMipLevel()) != resolve.mipHeight(resolveView.baseMipLevel())) {
                throw new IllegalArgumentException("Resolve attachment does not match source subresource facts");
            }
        });
    }

    private SemanticResourceDescriptor.TextureView textureView(SemanticResourceId id) {
        SemanticResourceDescriptor descriptor = assets.descriptor(id);
        if (!(descriptor instanceof SemanticResourceDescriptor.TextureView view) || !view.executable()) {
            throw new IllegalArgumentException("Attachment view facts are incomplete: " + id);
        }
        return view;
    }

    private void recordPassClearWrites(RenderPassState pass) {
        for (int index = 0; index < pass.colorAttachments().size(); ++index) {
            RenderPassState.ColorAttachment attachment = pass.colorAttachments().get(index);
            if (attachment.clear()) {
                recordRenderTargetWrite(requireActiveColorWrite(index), attachment.textureView().orElseThrow(),
                        SemanticCommandSink.RenderTargetAspect.COLOR, index,
                        SemanticCommandSink.RenderTargetWriteOrigin.PASS_CLEAR);
            }
        }
        pass.depthAttachment().ifPresent(attachment -> {
            if (attachment.clear()) {
                recordRenderTargetWrite(requireActiveDepthWrite(), attachment.textureView(),
                        SemanticCommandSink.RenderTargetAspect.DEPTH, -1,
                        SemanticCommandSink.RenderTargetWriteOrigin.PASS_CLEAR);
            }
        });
    }

    private void recordDrawWrites(PipelineState pipeline) {
        int targetCount = Math.min(activePass.colorAttachments().size(), pipeline.colorTargets().size());
        // Minecraft's sprite-atlas blit pipelines intentionally omit an explicit color-target
        // declaration and rely on the active framebuffer's default color attachment.  Treating
        // that omission as "writes nothing" loses the atlas state before the next frame's LOAD.
        // The linked shader interface is the backend-neutral proof that a fragment output exists;
        // it keeps depth-only pipelines (which have no fragment output) from being promoted.
        boolean implicitFragmentColorWrite = pipeline.colorTargets().stream()
                .noneMatch(target -> target.format().isPresent())
                && pipeline.shaders().interfaceContract()
                        .map(interfaceContract -> !interfaceContract.fragmentOutputs().isEmpty())
                        .orElse(false);
        for (int index = 0; index < targetCount; ++index) {
            RenderPassState.ColorAttachment attachment = activePass.colorAttachments().get(index);
            PipelineState.ColorTarget target = pipeline.colorTargets().get(index);
            if (attachment.textureView().isPresent()
                    && ((target.format().isPresent() && target.writeMask() != 0)
                            || implicitFragmentColorWrite)) {
                recordRenderTargetWrite(requireActiveColorWrite(index), attachment.textureView().get(),
                        SemanticCommandSink.RenderTargetAspect.COLOR, index,
                        SemanticCommandSink.RenderTargetWriteOrigin.DRAW);
            }
        }
        if (pipeline.depthState().map(PipelineState.DepthState::writeEnabled).orElse(false)
                && activePass.depthAttachment().isPresent()) {
            recordRenderTargetWrite(requireActiveDepthWrite(), activePass.depthAttachment().get().textureView(),
                    SemanticCommandSink.RenderTargetAspect.DEPTH, -1,
                    SemanticCommandSink.RenderTargetWriteOrigin.DRAW);
        }
    }

    private void prepareActiveRenderTargets(RenderPassState pass) {
        activeDepthWrite = null;
        activeDepthResolveWrite = null;
        for (int index = 0; index < activeColorWrites.length; ++index) {
            activeColorWrites[index] = null;
            activeColorResolveWrites[index] = null;
        }
        for (int index = 0; index < pass.colorAttachments().size(); ++index) {
            RenderPassState.ColorAttachment attachment = pass.colorAttachments().get(index);
            if (attachment.textureView().isPresent()) {
                activeColorWrites[index] = assets.resolveRenderTargetWrite(attachment.textureView().get());
                Optional<SemanticResourceId> resolve = attachment.lifecycle().orElseThrow().resolveTextureView();
                if (resolve.isPresent()) {
                    activeColorResolveWrites[index] = assets.resolveRenderTargetWrite(resolve.get());
                }
            }
        }
        pass.depthAttachment().ifPresent(attachment -> {
            activeDepthWrite = assets.resolveRenderTargetWrite(attachment.textureView());
            attachment.lifecycle().resolveTextureView().ifPresent(resolve ->
                    activeDepthResolveWrite = assets.resolveRenderTargetWrite(resolve));
        });
    }

    private void recordResolveWrites() {
        for (int index = 0; index < activePass.colorAttachments().size(); ++index) {
            RenderPassState.ColorAttachment attachment = activePass.colorAttachments().get(index);
            Optional<SemanticResourceId> resolve = attachment.lifecycle().orElseThrow().resolveTextureView();
            if (resolve.isPresent()) {
                recordRenderTargetWrite(requireActiveColorResolveWrite(index), resolve.get(),
                        SemanticCommandSink.RenderTargetAspect.COLOR, index,
                        SemanticCommandSink.RenderTargetWriteOrigin.RESOLVE);
            }
        }
        activePass.depthAttachment().ifPresent(attachment ->
                attachment.lifecycle().resolveTextureView().ifPresent(resolve ->
                        recordRenderTargetWrite(requireActiveDepthResolveWrite(), resolve,
                                SemanticCommandSink.RenderTargetAspect.DEPTH, -1,
                        SemanticCommandSink.RenderTargetWriteOrigin.RESOLVE)));
    }

    private void recordDiscardWrites() {
        for (int index = 0; index < activePass.colorAttachments().size(); ++index) {
            RenderPassState.ColorAttachment attachment = activePass.colorAttachments().get(index);
            if (attachment.textureView().isPresent()
                    && attachment.lifecycle().orElseThrow().storeOperation()
                            == RenderPassState.StoreOperation.DISCARD) {
                recordRenderTargetWrite(requireActiveColorWrite(index), attachment.textureView().get(),
                        SemanticCommandSink.RenderTargetAspect.COLOR, index,
                        SemanticCommandSink.RenderTargetWriteOrigin.DISCARD);
            }
        }
        activePass.depthAttachment().ifPresent(attachment -> {
            if (attachment.lifecycle().storeOperation() == RenderPassState.StoreOperation.DISCARD) {
                recordRenderTargetWrite(requireActiveDepthWrite(), attachment.textureView(),
                        SemanticCommandSink.RenderTargetAspect.DEPTH, -1,
                        SemanticCommandSink.RenderTargetWriteOrigin.DISCARD);
            }
        });
    }

    private OwnedSemanticAssets.RenderTargetWrite requireActiveColorWrite(int index) {
        OwnedSemanticAssets.RenderTargetWrite target = activeColorWrites[index];
        if (target == null) throw new IllegalStateException("Color attachment has no active render-target token");
        return target;
    }

    private OwnedSemanticAssets.RenderTargetWrite requireActiveDepthWrite() {
        if (activeDepthWrite == null) throw new IllegalStateException("Depth attachment has no active render-target token");
        return activeDepthWrite;
    }

    private OwnedSemanticAssets.RenderTargetWrite requireActiveColorResolveWrite(int index) {
        OwnedSemanticAssets.RenderTargetWrite target = activeColorResolveWrites[index];
        if (target == null) throw new IllegalStateException("Color attachment has no active resolve-target token");
        return target;
    }

    private OwnedSemanticAssets.RenderTargetWrite requireActiveDepthResolveWrite() {
        if (activeDepthResolveWrite == null) {
            throw new IllegalStateException("Depth attachment has no active resolve-target token");
        }
        return activeDepthResolveWrite;
    }

    private void recordRenderTargetWrite(OwnedSemanticAssets.RenderTargetWrite target,
            SemanticResourceId textureView, SemanticCommandSink.RenderTargetAspect aspect,
            int colorAttachmentIndex, SemanticCommandSink.RenderTargetWriteOrigin origin) {
        // The write notification is a first-class semantic command, so it
        // must remain in the submission count consumed by the replay oracle.
        // All private callers have already validated the active pass and use
        // a pass-local target token; repeating that validation per physical
        // draw would add work without adding an invariant.
        enterCommand();
        long version = assets.markRenderTargetWritten(target);
        sink.renderTargetWritten(textureView, aspect, colorAttachmentIndex, origin, version);
    }

    private void requireBufferSlice(SemanticBufferSlice slice) {
        Objects.requireNonNull(slice, "slice");
        requireBufferRange(slice.buffer(), slice.offset(), slice.length());
    }

    private void requireBufferRange(SemanticResourceId resource, long offset, long length) {
        SemanticResourceDescriptor descriptor = assets.descriptor(Objects.requireNonNull(resource, "resource"));
        if (!(descriptor instanceof SemanticResourceDescriptor.Buffer buffer)
                || offset < 0L || length < 0L || offset > buffer.byteSize() - length) {
            throw new IllegalArgumentException("Buffer slice does not fit its resource");
        }
    }

    private void requireContentSlice(SemanticContentSlice slice) {
        Objects.requireNonNull(slice, "slice");
        SemanticResourceDescriptor descriptor = assets.descriptor(slice.resource());
        if (slice.plane() >= descriptor.contentPlaneCount()
                || slice.offset() > descriptor.contentPlaneCapacity(slice.plane()) - slice.length()) {
            throw new IllegalArgumentException("Content slice does not fit its resource");
        }
    }

    private void requireResourceClass(SemanticResourceId id,
            SemanticResourceDescriptor.ResourceClass expected) {
        Objects.requireNonNull(id, "id");
        SemanticResourceDescriptor descriptor = assets.descriptor(id);
        if (descriptor.resourceClass() != expected) {
            throw new IllegalArgumentException("Resource class mismatch: expected " + expected
                    + ", actual " + descriptor.resourceClass());
        }
    }

    private SemanticResourceDescriptor.Texture requireTextureRegion(SemanticTextureRegion region,
            SemanticFormat.Aspect requiredAspect) {
        Objects.requireNonNull(region, "region");
        SemanticResourceDescriptor descriptor = assets.descriptor(region.texture());
        if (!(descriptor instanceof SemanticResourceDescriptor.Texture texture)
                || region.mipLevel() >= texture.mipLevels()
                || region.layer() > texture.layers() - region.layerCount()
                || region.x() > texture.mipWidth(region.mipLevel()) - region.width()
                || region.y() > texture.mipHeight(region.mipLevel()) - region.height()) {
            throw new IllegalArgumentException("Texture region does not fit its resource");
        }
        if (requiredAspect != null && texture.format().aspect() != requiredAspect) {
            throw new IllegalArgumentException("Texture aspect mismatch");
        }
        return texture;
    }

    private SemanticResourceDescriptor.Texture requireSingleLayerTextureRegion(SemanticTextureRegion region,
            SemanticFormat.Aspect requiredAspect) {
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(region, requiredAspect);
        if (region.layerCount() != 1) {
            throw new IllegalArgumentException("Texture byte transfer requires exactly one layer");
        }
        return texture;
    }

    private void requireDepthTextureRegion(SemanticTextureRegion region) {
        SemanticFormat.Aspect aspect = requireTextureRegion(region, null).format().aspect();
        if (aspect != SemanticFormat.Aspect.DEPTH && aspect != SemanticFormat.Aspect.DEPTH_STENCIL) {
            throw new IllegalArgumentException("Texture does not have a depth aspect");
        }
    }

    private void requireColorAttachmentView(SemanticResourceId view) {
        requireAttachmentViewAspect(view, false);
    }

    private void requireDepthAttachmentView(SemanticResourceId view) {
        requireAttachmentViewAspect(view, true);
    }

    private void requireAttachmentViewAspect(SemanticResourceId view, boolean depth) {
        SemanticFormat.Aspect aspect = assets.textureDescriptorForView(view).format().aspect();
        boolean valid = depth
                ? aspect == SemanticFormat.Aspect.DEPTH || aspect == SemanticFormat.Aspect.DEPTH_STENCIL
                : aspect == SemanticFormat.Aspect.COLOR;
        if (!valid) {
            throw new IllegalArgumentException(depth
                    ? "Depth attachment requires a depth texture view"
                    : "Color attachment requires a color texture view");
        }
    }

    private void ensureResourceNotBound(SemanticResourceId id) {
        if (activePass != null) {
            for (RenderPassState.ColorAttachment attachment : activePass.colorAttachments()) {
                if (attachment.textureView().filter(id::equals).isPresent()) {
                    throw new IllegalStateException("Cannot close an active color attachment");
                }
                if (attachment.lifecycle().flatMap(RenderPassState.AttachmentLifecycle::resolveTextureView)
                        .filter(id::equals).isPresent()) {
                    throw new IllegalStateException("Cannot close an active color resolve attachment");
                }
            }
            if (activePass.depthAttachment().filter(attachment -> attachment.textureView().equals(id)).isPresent()) {
                throw new IllegalStateException("Cannot close an active depth attachment");
            }
            if (activePass.depthAttachment()
                    .flatMap(attachment -> attachment.lifecycle().resolveTextureView())
                    .filter(id::equals).isPresent()) {
                throw new IllegalStateException("Cannot close an active depth resolve attachment");
            }
        }
        if (bindings.references(id)) throw new IllegalStateException("Cannot close a bound resource");
    }

    private void releaseResource(SemanticResourceId id) {
        ensureResourceNotBound(id);
        assets.close(id);
        sink.resourceClosed(id);
    }

    private void enterCommand() {
        requireOwner();
        if (bindings.callbackActive()) throw new IllegalStateException("Semantic sink re-entered the command stream");
        currentCommandCount = Math.incrementExact(currentCommandCount);
        totalCommandCount = Math.incrementExact(totalCommandCount);
    }

    private void enterPassCommand() {
        enterCommand();
        if (activePass == null) throw new IllegalStateException("No render pass is active");
    }

    private void requireOwner() {
        Thread current = Thread.currentThread();
        if (owner == null) owner = current;
        else if (owner != current) throw new IllegalStateException("Semantic stream crossed threads");
    }

    private void requireOwnerIfAssigned() {
        if (owner != null && owner != Thread.currentThread()) {
            throw new IllegalStateException("Semantic stream state crossed threads");
        }
    }

    private static void requireFiniteColor(float red, float green, float blue, float alpha) {
        if (!Float.isFinite(red) || !Float.isFinite(green) || !Float.isFinite(blue)
                || !Float.isFinite(alpha)) {
            throw new IllegalArgumentException("Color value must be finite");
        }
    }

    public record State(boolean renderPassActive, long currentCommandCount, long totalCommandCount,
            long submissions, int uniformBindings, int textureBindings, int vertexBindings,
            boolean drawCallbackActive) {
        public State {
            if (currentCommandCount < 0L || totalCommandCount < currentCommandCount || submissions < 0L
                    || uniformBindings < 0 || textureBindings < 0 || vertexBindings < 0 || vertexBindings > 16) {
                throw new IllegalArgumentException("Invalid synchronous semantic stream state");
            }
        }
    }
}
