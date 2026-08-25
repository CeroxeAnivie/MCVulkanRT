package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;

/**
 * The semantic reducer contract used by the capture ingress.
 *
 * <p>The important boundary is ownership: implementations may validate and publish semantic
 * facts, but callers must be able to submit the command without retaining the native callback
 * objects.  {@link SynchronousSemanticStream} remains a reducer implementation for tests and
 * worker-side use; the production adapter routes this contract through the bounded ingress.</p>
 */
public interface SemanticCommandReducer {
    void registerResource(SemanticResourceId id, SemanticResourceDescriptor descriptor);
    void captureRejected(String reason);
    ContentPromotion promote(SemanticContentSlice destination, BorrowedByteWindow source);
    ContentPromotion promoteDrawInput(SemanticContentSlice destination, BorrowedByteWindow source);
    void deferResourceContent(SemanticContentSlice destination, BorrowedByteWindow source);
    void deferTextureContent(SemanticTextureRegion destination, BorrowedByteWindow source);
    long borrow(SemanticContentSlice destination, BorrowedByteWindow source);
    ContentPromotion promoteTexture(SemanticTextureRegion destination, BorrowedByteWindow source);
    long borrowTexture(SemanticTextureRegion destination, BorrowedByteWindow source);
    ContentPromotion copy(SemanticContentSlice source, SemanticContentSlice destination);
    ContentPromotion copyFromBorrowedSource(SemanticContentSlice source, BorrowedByteWindow sourceBytes,
            SemanticContentSlice destination);
    long copyWithoutOwnership(SemanticContentSlice source, SemanticContentSlice destination);
    long markExternallyModified(SemanticResourceId id);
    long markExternallyModified(SemanticContentSlice slice);
    void clearColor(SemanticTextureRegion region, float red, float green, float blue, float alpha);
    void clearColorAndDepth(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height);
    void clearDepth(SemanticTextureRegion region, double depth);
    void copyBufferToTexture(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination);
    void copyTextureToBuffer(SemanticTextureRegion source, SemanticBufferSlice destination);
    void copyTexture(SemanticTextureRegion source, SemanticTextureRegion destination);
    void closeResource(SemanticResourceId id);
    void releaseResourceAfterSubmission(SemanticResourceId id);
    void observeTransientSlice(SemanticResourceId buffer, long offset, long length, boolean cpuMapped);
    void beginRenderPass(RenderPassState pass);
    void bindPipeline(PipelineState value);
    void bindVertexBuffer(int slot, SemanticResourceId resource, long offset, long length);
    void unbindVertexBuffer(int slot);
    void bindIndexBuffer(SemanticResourceId value, SemanticDrawState.IndexEncoding encoding);
    void unbindIndexBuffer(SemanticDrawState.IndexEncoding encoding);
    void bindUniform(String name, SemanticResourceId resource, long offset, long length);
    void bindDynamicUniform(String name, SemanticResourceId resource, long offset, long length);
    void bindTexture(String name, SemanticResourceId textureView, SemanticResourceId sampler);
    void unbindTexture(String name);
    void setScissor(boolean enabled, int x, int y, int width, int height);
    void draw(int baseVertex, int firstElement, int elementCount, int instanceCount, int firstInstance,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding);
    void multiDraw(List<SynchronousSemanticStream.DrawCall> calls);
    void indirectDraw(SemanticResourceId commandBuffer, long offset, int drawCount, boolean indexed,
            SemanticDrawState.IndexEncoding indexEncoding);
    void endRenderPass();
    void present(SemanticResourceId textureView, int width, int height);
    void submit(long submitIndex);
    void submissionTail();
    void writeTimestamp(SemanticResourceId queryPool, int index);
    void awaitFence(long submitIndex, long timeoutNanos, boolean completed);
    void closeCommandSource(boolean device);
}
