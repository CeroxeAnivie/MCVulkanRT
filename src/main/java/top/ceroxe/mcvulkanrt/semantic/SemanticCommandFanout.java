package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/**
 * Inline two-way sink composition. Every callback completes on both consumers
 * before returning, so adding observation cannot create a deferred reader or a
 * second command stream.
 */
public final class SemanticCommandFanout implements SemanticCommandSink {
    private final SemanticCommandSink first;
    private final SemanticCommandSink second;

    public SemanticCommandFanout(SemanticCommandSink first, SemanticCommandSink second) {
        this.first = Objects.requireNonNull(first, "first");
        this.second = Objects.requireNonNull(second, "second");
    }

    @Override
    public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        first.resourceRegistered(id, descriptor);
        second.resourceRegistered(id, descriptor);
    }

    @Override
    public void resourceContentObserved(SemanticContentSlice slice, ContentPromotion promotion) {
        first.resourceContentObserved(slice, promotion);
        second.resourceContentObserved(slice, promotion);
    }

    @Override
    public void resourceContentPromoted(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source) {
        first.resourceContentPromoted(slice, promotion, source);
        second.resourceContentPromoted(slice, promotion, source);
    }

    @Override
    public void resourceContentBorrowed(SemanticContentSlice slice, BorrowedByteWindow source, long contentVersion) {
        first.resourceContentBorrowed(slice, source, contentVersion);
        second.resourceContentBorrowed(slice, source, contentVersion);
    }

    @Override
    public void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
        first.textureContentObserved(region, promotion);
        second.textureContentObserved(region, promotion);
    }

    @Override
    public void textureContentPromoted(SemanticTextureRegion region, ContentPromotion promotion,
            BorrowedByteWindow source) {
        first.textureContentPromoted(region, promotion, source);
        second.textureContentPromoted(region, promotion, source);
    }

    @Override
    public void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source, long contentVersion) {
        first.textureContentBorrowed(region, source, contentVersion);
        second.textureContentBorrowed(region, source, contentVersion);
    }

    @Override
    public void resourceCopied(SemanticContentSlice source, SemanticContentSlice destination, long contentVersion) {
        first.resourceCopied(source, destination, contentVersion);
        second.resourceCopied(source, destination, contentVersion);
    }

    @Override
    public void resourceContentCopied(SemanticContentSlice source, SemanticContentSlice destination,
            ContentPromotion promotion) {
        first.resourceContentCopied(source, destination, promotion);
        second.resourceContentCopied(source, destination, promotion);
    }

    @Override
    public void resourceExternallyModified(SemanticResourceId id, long contentVersion) {
        first.resourceExternallyModified(id, contentVersion);
        second.resourceExternallyModified(id, contentVersion);
    }

    @Override
    public void colorCleared(SemanticTextureRegion region, float red, float green, float blue, float alpha,
            long contentVersion) {
        first.colorCleared(region, red, green, blue, alpha, contentVersion);
        second.colorCleared(region, red, green, blue, alpha, contentVersion);
    }

    @Override
    public void colorAndDepthCleared(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height, long colorVersion, long depthVersion) {
        first.colorAndDepthCleared(colorRegion, red, green, blue, alpha, depthRegion, depth, regional,
                x, y, width, height, colorVersion, depthVersion);
        second.colorAndDepthCleared(colorRegion, red, green, blue, alpha, depthRegion, depth, regional,
                x, y, width, height, colorVersion, depthVersion);
    }

    @Override
    public void depthCleared(SemanticTextureRegion region, double depth, long contentVersion) {
        first.depthCleared(region, depth, contentVersion);
        second.depthCleared(region, depth, contentVersion);
    }

    @Override
    public void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
        first.bufferToTextureCopied(source, sourceX, sourceY, sourceWidth, sourceHeight, destination, contentVersion);
        second.bufferToTextureCopied(source, sourceX, sourceY, sourceWidth, sourceHeight, destination, contentVersion);
    }

    @Override
    public void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
            long contentVersion) {
        first.textureToBufferCopied(source, destination, contentVersion);
        second.textureToBufferCopied(source, destination, contentVersion);
    }

    @Override
    public void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination, long contentVersion) {
        first.textureCopied(source, destination, contentVersion);
        second.textureCopied(source, destination, contentVersion);
    }

    @Override
    public void resourceClosed(SemanticResourceId id) {
        first.resourceClosed(id);
        second.resourceClosed(id);
    }

    @Override
    public void resourceReleasedAfterSubmission(SemanticResourceId id) {
        first.resourceReleasedAfterSubmission(id);
        second.resourceReleasedAfterSubmission(id);
    }

    @Override
    public void transientSliceObserved(SemanticResourceId buffer, long offset, long length, boolean cpuMapped) {
        first.transientSliceObserved(buffer, offset, length, cpuMapped);
        second.transientSliceObserved(buffer, offset, length, cpuMapped);
    }

    @Override
    public void renderPassStarted(RenderPassState pass) {
        first.renderPassStarted(pass);
        second.renderPassStarted(pass);
    }

    @Override
    public void renderTargetWritten(SemanticResourceId textureView, RenderTargetAspect aspect,
            int colorAttachmentIndex, RenderTargetWriteOrigin origin, long contentVersion) {
        first.renderTargetWritten(textureView, aspect, colorAttachmentIndex, origin, contentVersion);
        second.renderTargetWritten(textureView, aspect, colorAttachmentIndex, origin, contentVersion);
    }

    @Override
    public void pipelineBound(PipelineState pipeline) {
        first.pipelineBound(pipeline);
        second.pipelineBound(pipeline);
    }

    @Override
    public void vertexBufferBound(int slot, SemanticResourceId buffer, long offset, long length) {
        first.vertexBufferBound(slot, buffer, offset, length);
        second.vertexBufferBound(slot, buffer, offset, length);
    }

    @Override
    public void vertexBufferUnbound(int slot) {
        first.vertexBufferUnbound(slot);
        second.vertexBufferUnbound(slot);
    }

    @Override
    public void indexBufferBound(SemanticResourceId buffer, SemanticDrawState.IndexEncoding encoding) {
        first.indexBufferBound(buffer, encoding);
        second.indexBufferBound(buffer, encoding);
    }

    @Override
    public void indexBufferUnbound(SemanticDrawState.IndexEncoding encoding) {
        first.indexBufferUnbound(encoding);
        second.indexBufferUnbound(encoding);
    }

    @Override
    public void uniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        first.uniformBound(name, buffer, offset, length);
        second.uniformBound(name, buffer, offset, length);
    }

    @Override
    public void dynamicUniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        first.dynamicUniformBound(name, buffer, offset, length);
        second.dynamicUniformBound(name, buffer, offset, length);
    }

    @Override
    public void textureBound(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        first.textureBound(name, textureView, sampler);
        second.textureBound(name, textureView, sampler);
    }

    @Override
    public void textureUnbound(String name) {
        first.textureUnbound(name);
        second.textureUnbound(name);
    }

    @Override
    public void scissorChanged(boolean enabled, int x, int y, int width, int height) {
        first.scissorChanged(enabled, x, y, width, height);
        second.scissorChanged(enabled, x, y, width, height);
    }

    @Override
    public void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        first.draw(state, baseVertex, firstElement, elementCount, instanceCount, firstInstance, indexed, indexEncoding);
        second.draw(state, baseVertex, firstElement, elementCount, instanceCount, firstInstance, indexed, indexEncoding);
    }

    @Override
    public void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset, int drawCount,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        first.indirectDraw(state, commandBuffer, offset, drawCount, indexed, indexEncoding);
        second.indirectDraw(state, commandBuffer, offset, drawCount, indexed, indexEncoding);
    }

    @Override
    public void renderPassEnded() {
        first.renderPassEnded();
        second.renderPassEnded();
    }

    @Override
    public void presented(SemanticResourceId textureView, int width, int height) {
        first.presented(textureView, width, height);
        second.presented(textureView, width, height);
    }

    @Override
    public void submitted(long submitIndex, long commandCount) {
        first.submitted(submitIndex, commandCount);
        second.submitted(submitIndex, commandCount);
    }

    @Override
    public void timestampWritten(SemanticResourceId queryPool, int index) {
        first.timestampWritten(queryPool, index);
        second.timestampWritten(queryPool, index);
    }

    @Override
    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        first.fenceAwaited(submitIndex, timeoutNanos, completed);
        second.fenceAwaited(submitIndex, timeoutNanos, completed);
    }

    @Override
    public void commandSourceClosed(boolean device) {
        first.commandSourceClosed(device);
        second.commandSourceClosed(device);
    }
}
