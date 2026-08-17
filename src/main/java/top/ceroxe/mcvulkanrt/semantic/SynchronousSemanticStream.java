package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/**
 * Synchronous reducer for resource, transfer, pass, binding, draw, and submit commands.
 * It forwards inline and retains only the currently active pass.
 */
public final class SynchronousSemanticStream {
    private final OwnedSemanticAssets assets;
    private final SemanticCommandSink sink;
    private final CurrentDrawBindings bindings;
    private Thread owner;
    private RenderPassState activePass;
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

    public void registerResource(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        enterCommand();
        assets.register(id, descriptor);
        sink.resourceRegistered(id, descriptor);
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
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(destination, null);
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
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(destination, null);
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
        long version = assets.markExternallyModified(destination);
        sink.bufferToTextureCopied(source, sourceX, sourceY, sourceWidth, sourceHeight, destination, version);
    }

    public void copyTextureToBuffer(SemanticTextureRegion source, SemanticBufferSlice destination) {
        enterCommand();
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(source, null);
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
        requireTextureRegion(source, null);
        requireTextureRegion(destination, null);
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
        activePass = pass;
        sink.renderPassStarted(pass);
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
        bindings.openCallback();
        try {
            sink.draw(bindings, baseVertex, firstElement, elementCount, instanceCount, firstInstance, indexed,
                    indexEncoding);
        } finally {
            bindings.closeCallback();
            bindings.clearDynamicUniforms();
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
        bindings.openCallback();
        try {
            sink.indirectDraw(bindings, commandBuffer, offset, drawCount, indexed, indexEncoding);
        } finally {
            bindings.closeCallback();
            bindings.clearDynamicUniforms();
        }
    }

    public void endRenderPass() {
        enterPassCommand();
        if (bindings.hasDynamicUniforms()) {
            throw new IllegalStateException("A dynamic uniform was not consumed by a physical draw");
        }
        sink.renderPassEnded();
        activePass = null;
        bindings.clear();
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
            attachment.textureView().ifPresent(view ->
                    requireResourceClass(view, SemanticResourceDescriptor.ResourceClass.TEXTURE_VIEW));
        }
        pass.depthAttachment().ifPresent(attachment ->
                requireResourceClass(attachment.textureView(), SemanticResourceDescriptor.ResourceClass.TEXTURE_VIEW));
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
                || region.mipLevel() >= texture.mipLevels() || region.layer() >= texture.layers()
                || region.x() > texture.mipWidth(region.mipLevel()) - region.width()
                || region.y() > texture.mipHeight(region.mipLevel()) - region.height()) {
            throw new IllegalArgumentException("Texture region does not fit its resource");
        }
        if (requiredAspect != null && texture.format().aspect() != requiredAspect) {
            throw new IllegalArgumentException("Texture aspect mismatch");
        }
        return texture;
    }

    private void requireDepthTextureRegion(SemanticTextureRegion region) {
        SemanticFormat.Aspect aspect = requireTextureRegion(region, null).format().aspect();
        if (aspect != SemanticFormat.Aspect.DEPTH && aspect != SemanticFormat.Aspect.DEPTH_STENCIL) {
            throw new IllegalArgumentException("Texture does not have a depth aspect");
        }
    }

    private void ensureResourceNotBound(SemanticResourceId id) {
        if (activePass != null) {
            for (RenderPassState.ColorAttachment attachment : activePass.colorAttachments()) {
                if (attachment.textureView().filter(id::equals).isPresent()) {
                    throw new IllegalStateException("Cannot close an active color attachment");
                }
            }
            if (activePass.depthAttachment().filter(attachment -> attachment.textureView().equals(id)).isPresent()) {
                throw new IllegalStateException("Cannot close an active depth attachment");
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
