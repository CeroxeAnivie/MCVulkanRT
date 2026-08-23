package top.ceroxe.mcvulkanrt.semantic;

/**
 * Inline consumer of platform-independent rendering commands.
 *
 * <p>Methods return no deferred token and the stream keeps no command objects.
 * Implementations must finish consuming borrowed draw state before returning.</p>
 */
public interface SemanticCommandSink {
    SemanticCommandSink NOOP = new SemanticCommandSink() {
    };

    default void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
    }

    /** Records a fail-closed semantic rejection without inventing a backend command event. */
    default void captureRejected(String reason) {
    }

    default void resourceContentObserved(SemanticContentSlice slice, ContentPromotion promotion) {
    }

    /** Same promotion with its source bytes still valid for this callback. */
    default void resourceContentPromoted(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source) {
        resourceContentObserved(slice, promotion);
    }

    default void resourceContentBorrowed(SemanticContentSlice slice, BorrowedByteWindow source,
            long contentVersion) {
    }

    default void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
    }

    /** Same texture promotion with its source bytes still valid for this callback. */
    default void textureContentPromoted(SemanticTextureRegion region, ContentPromotion promotion,
            BorrowedByteWindow source) {
        textureContentObserved(region, promotion);
    }

    default void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source,
            long contentVersion) {
    }

    default void resourceCopied(SemanticContentSlice source, SemanticContentSlice destination,
            long contentVersion) {
    }

    /** Owned copy with its exact changed/version result. */
    default void resourceContentCopied(SemanticContentSlice source, SemanticContentSlice destination,
            ContentPromotion promotion) {
        resourceCopied(source, destination, promotion.resourceVersion());
    }

    default void resourceExternallyModified(SemanticResourceId id, long contentVersion) {
    }

    default void colorCleared(SemanticTextureRegion region, float red, float green, float blue, float alpha,
            long contentVersion) {
    }

    default void colorAndDepthCleared(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height, long colorVersion, long depthVersion) {
    }

    default void depthCleared(SemanticTextureRegion region, double depth, long contentVersion) {
    }

    default void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
    }

    default void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
            long contentVersion) {
    }

    default void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination,
            long contentVersion) {
    }

    /**
     * Releases the source handle. A texture's storage remains reachable through
     * texture views registered before this callback until those views close.
     */
    default void resourceClosed(SemanticResourceId id) {
    }

    /**
     * Releases a submission-lifetime resource after its submit callback. This
     * is outside the next command count but has the same lifetime meaning.
     */
    default void resourceReleasedAfterSubmission(SemanticResourceId id) {
        resourceClosed(id);
    }

    default void transientSliceObserved(SemanticResourceId buffer, long offset, long length,
            boolean cpuMapped) {
    }

    default void renderPassStarted(RenderPassState pass) {
    }

    /**
     * Records the exact attachment view whose content was changed by a pass
     * operation. The version belongs to the underlying texture storage; the
     * view preserves the mip range selected by the source pass.
     */
    default void renderTargetWritten(SemanticResourceId textureView, RenderTargetAspect aspect,
            int colorAttachmentIndex, RenderTargetWriteOrigin origin, long contentVersion) {
    }

    default void pipelineBound(PipelineState pipeline) {
    }

    default void vertexBufferBound(int slot, SemanticResourceId buffer, long offset, long length) {
    }

    default void vertexBufferUnbound(int slot) {
    }

    default void indexBufferBound(SemanticResourceId buffer, SemanticDrawState.IndexEncoding encoding) {
    }

    default void indexBufferUnbound(SemanticDrawState.IndexEncoding encoding) {
    }

    default void uniformBound(String name, SemanticResourceId buffer, long offset, long length) {
    }

    /**
     * An immediate uniform upload consumed by the next physical draw only.
     * Consumers must not carry this value into a later draw.
     */
    default void dynamicUniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        uniformBound(name, buffer, offset, length);
    }

    default void textureBound(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
    }

    default void textureUnbound(String name) {
    }

    default void scissorChanged(boolean enabled, int x, int y, int width, int height) {
    }

    default void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed,
            SemanticDrawState.IndexEncoding indexEncoding) {
    }

    /** One physical multi-draw transaction; generic consumers may expand it explicitly. */
    default void multiDraw(SemanticMultiDrawPacket packet) {
        for (SemanticDrawPacket draw : packet.draws()) {
            draw(draw.stateView(), draw.baseVertex(), draw.firstElement(), draw.elementCount(),
                    draw.instanceCount(), draw.firstInstance(), draw.indexed(), draw.indexEncoding());
        }
    }

    default void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset,
            int drawCount, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
    }

    default void renderPassEnded() {
    }

    default void presented(SemanticResourceId textureView, int width, int height) {
    }

    default void submitted(long submitIndex, long commandCount) {
    }

    default void timestampWritten(SemanticResourceId queryPool, int index) {
    }

    default void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
    }

    default void commandSourceClosed(boolean device) {
    }

    enum RenderTargetAspect {
        COLOR,
        DEPTH
    }

    enum RenderTargetWriteOrigin {
        PASS_CLEAR,
        DRAW,
        RESOLVE,
        DISCARD
    }
}
