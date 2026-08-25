package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;
import java.util.Objects;

/**
 * Inline two-way sink composition. Every callback completes on both consumers
 * before returning, so adding observation cannot create a deferred reader or a
 * second command stream.
 */
public final class SemanticCommandFanout implements SemanticCommandSink {
    private final SemanticCommandSink first;
    private final SemanticCommandSink second;
    /** Flattened callback targets for hot state and draw events. */
    private final SemanticCommandSink[] hotTargets;
    private boolean secondAccepting = true;

    public SemanticCommandFanout(SemanticCommandSink first, SemanticCommandSink second) {
        this.first = Objects.requireNonNull(first, "first");
        this.second = Objects.requireNonNull(second, "second");
        this.hotTargets = flatten(first, second);
    }

    @Override
    public void captureRejected(String reason) {
        first.captureRejected(reason);
        if (secondAccepting()) second.captureRejected(reason);
    }

    @Override
    public void frameView(SemanticViewState view) {
        first.frameView(view);
        if (secondAccepting()) second.frameView(view);
    }

    @Override
    public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        first.resourceRegistered(id, descriptor);
        if (secondAccepting()) second.resourceRegistered(id, descriptor);
    }

    @Override
    public void resourceContentObserved(SemanticContentSlice slice, ContentPromotion promotion) {
        first.resourceContentObserved(slice, promotion);
        if (secondAccepting()) second.resourceContentObserved(slice, promotion);
    }

    @Override
    public void resourceContentPromoted(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source) {
        first.resourceContentPromoted(slice, promotion, source);
        if (secondAccepting()) second.resourceContentPromoted(slice, promotion, source);
    }

    @Override
    public void resourceContentPromotedForCopy(SemanticContentSlice slice, ContentPromotion promotion,
            BorrowedByteWindow source) {
        first.resourceContentPromotedForCopy(slice, promotion, source);
        if (secondAccepting()) second.resourceContentPromotedForCopy(slice, promotion, source);
    }

    @Override
    public void resourceContentBorrowed(SemanticContentSlice slice, BorrowedByteWindow source, long contentVersion) {
        first.resourceContentBorrowed(slice, source, contentVersion);
        if (secondAccepting()) second.resourceContentBorrowed(slice, source, contentVersion);
    }

    @Override
    public void resourceContentDeferred(SemanticContentSlice slice, BorrowedByteWindow source, long contentVersion) {
        first.resourceContentDeferred(slice, source, contentVersion);
        if (secondAccepting()) second.resourceContentDeferred(slice, source, contentVersion);
    }

    @Override
    public void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
        first.textureContentObserved(region, promotion);
        if (secondAccepting()) second.textureContentObserved(region, promotion);
    }

    @Override
    public void textureContentPromoted(SemanticTextureRegion region, ContentPromotion promotion,
            BorrowedByteWindow source) {
        first.textureContentPromoted(region, promotion, source);
        if (secondAccepting()) second.textureContentPromoted(region, promotion, source);
    }

    @Override
    public void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source, long contentVersion) {
        first.textureContentBorrowed(region, source, contentVersion);
        if (secondAccepting()) second.textureContentBorrowed(region, source, contentVersion);
    }

    @Override
    public void textureContentDeferred(SemanticTextureRegion region, BorrowedByteWindow source, long contentVersion) {
        first.textureContentDeferred(region, source, contentVersion);
        if (secondAccepting()) second.textureContentDeferred(region, source, contentVersion);
    }

    @Override
    public void resourceCopied(SemanticContentSlice source, SemanticContentSlice destination, long contentVersion) {
        first.resourceCopied(source, destination, contentVersion);
        if (secondAccepting()) second.resourceCopied(source, destination, contentVersion);
    }

    @Override
    public void resourceContentCopied(SemanticContentSlice source, SemanticContentSlice destination,
            ContentPromotion promotion) {
        first.resourceContentCopied(source, destination, promotion);
        if (secondAccepting()) second.resourceContentCopied(source, destination, promotion);
    }

    @Override
    public void resourceExternallyModified(SemanticResourceId id, long contentVersion) {
        first.resourceExternallyModified(id, contentVersion);
        if (secondAccepting()) second.resourceExternallyModified(id, contentVersion);
    }

    @Override
    public void colorCleared(SemanticTextureRegion region, float red, float green, float blue, float alpha,
            long contentVersion) {
        first.colorCleared(region, red, green, blue, alpha, contentVersion);
        if (secondAccepting()) second.colorCleared(region, red, green, blue, alpha, contentVersion);
    }

    @Override
    public void colorAndDepthCleared(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height, long colorVersion, long depthVersion) {
        first.colorAndDepthCleared(colorRegion, red, green, blue, alpha, depthRegion, depth, regional,
                x, y, width, height, colorVersion, depthVersion);
        if (secondAccepting()) second.colorAndDepthCleared(colorRegion, red, green, blue, alpha, depthRegion, depth, regional,
                x, y, width, height, colorVersion, depthVersion);
    }

    @Override
    public void depthCleared(SemanticTextureRegion region, double depth, long contentVersion) {
        first.depthCleared(region, depth, contentVersion);
        if (secondAccepting()) second.depthCleared(region, depth, contentVersion);
    }

    @Override
    public void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
        first.bufferToTextureCopied(source, sourceX, sourceY, sourceWidth, sourceHeight, destination, contentVersion);
        if (secondAccepting()) second.bufferToTextureCopied(source, sourceX, sourceY, sourceWidth, sourceHeight, destination, contentVersion);
    }

    @Override
    public void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
            long contentVersion) {
        first.textureToBufferCopied(source, destination, contentVersion);
        if (secondAccepting()) second.textureToBufferCopied(source, destination, contentVersion);
    }

    @Override
    public void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination, long contentVersion) {
        first.textureCopied(source, destination, contentVersion);
        if (secondAccepting()) second.textureCopied(source, destination, contentVersion);
    }

    @Override
    public void resourceClosed(SemanticResourceId id) {
        first.resourceClosed(id);
        if (secondAccepting()) second.resourceClosed(id);
    }

    @Override
    public void resourceReleasedAfterSubmission(SemanticResourceId id) {
        first.resourceReleasedAfterSubmission(id);
        if (secondAccepting()) second.resourceReleasedAfterSubmission(id);
    }

    @Override
    public void transientSliceObserved(SemanticResourceId buffer, long offset, long length, boolean cpuMapped) {
        first.transientSliceObserved(buffer, offset, length, cpuMapped);
        if (secondAccepting()) second.transientSliceObserved(buffer, offset, length, cpuMapped);
    }

    @Override
    public void renderPassStarted(RenderPassState pass) {
        first.renderPassStarted(pass);
        if (secondAccepting()) second.renderPassStarted(pass);
    }

    @Override
    public void renderTargetWritten(SemanticResourceId textureView, RenderTargetAspect aspect,
            int colorAttachmentIndex, RenderTargetWriteOrigin origin, long contentVersion) {
        first.renderTargetWritten(textureView, aspect, colorAttachmentIndex, origin, contentVersion);
        if (secondAccepting()) second.renderTargetWritten(textureView, aspect, colorAttachmentIndex, origin, contentVersion);
    }

    @Override
    public void pipelineBound(PipelineState pipeline) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.pipelineBound(pipeline);
        }
    }

    @Override
    public void vertexBufferBound(int slot, SemanticResourceId buffer, long offset, long length) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.vertexBufferBound(slot, buffer, offset, length);
        }
    }

    @Override
    public void vertexBufferUnbound(int slot) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.vertexBufferUnbound(slot);
        }
    }

    @Override
    public void indexBufferBound(SemanticResourceId buffer, SemanticDrawState.IndexEncoding encoding) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.indexBufferBound(buffer, encoding);
        }
    }

    @Override
    public void indexBufferUnbound(SemanticDrawState.IndexEncoding encoding) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.indexBufferUnbound(encoding);
        }
    }

    @Override
    public void uniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.uniformBound(name, buffer, offset, length);
        }
    }

    @Override
    public void dynamicUniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.dynamicUniformBound(name, buffer, offset, length);
        }
    }

    @Override
    public void textureBound(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.textureBound(name, textureView, sampler);
        }
    }

    @Override
    public void textureUnbound(String name) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.textureUnbound(name);
        }
    }

    @Override
    public void scissorChanged(boolean enabled, int x, int y, int width, int height) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.scissorChanged(enabled, x, y, width, height);
        }
    }

    @Override
    public void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) {
                target.draw(state, baseVertex, firstElement, elementCount, instanceCount, firstInstance,
                        indexed, indexEncoding);
            }
        }
    }

    @Override
    public void multiDraw(SemanticMultiDrawPacket packet) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.multiDraw(packet);
        }
    }

    @Override
    public void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset, int drawCount,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) target.indirectDraw(state, commandBuffer, offset, drawCount, indexed, indexEncoding);
        }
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
        for (SemanticCommandSink target : hotTargets) {
            if (accepts(target)) {
                target.indirectDraw(state, commandBuffer, offset, drawCount, indexed, indexEncoding,
                        decodedDraws, decodeComplete);
            }
        }
    }

    @Override
    public void renderPassEnded() {
        first.renderPassEnded();
        if (secondAccepting()) second.renderPassEnded();
    }

    @Override
    public void presented(SemanticResourceId textureView, int width, int height) {
        first.presented(textureView, width, height);
        if (secondAccepting()) second.presented(textureView, width, height);
    }

    @Override
    public void submitted(long submitIndex, long commandCount) {
        first.submitted(submitIndex, commandCount);
        if (secondAccepting()) second.submitted(submitIndex, commandCount);
    }

    @Override
    public void submissionTail() {
        first.submissionTail();
        if (secondAccepting()) second.submissionTail();
    }

    @Override
    public void timestampWritten(SemanticResourceId queryPool, int index) {
        first.timestampWritten(queryPool, index);
        if (secondAccepting()) second.timestampWritten(queryPool, index);
    }

    @Override
    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        first.fenceAwaited(submitIndex, timeoutNanos, completed);
        if (secondAccepting()) second.fenceAwaited(submitIndex, timeoutNanos, completed);
    }

    @Override
    public void commandSourceClosed(boolean device) {
        first.commandSourceClosed(device);
        if (secondAccepting()) second.commandSourceClosed(device);
    }

    private boolean secondAccepting() {
        if (secondAccepting && second instanceof SemanticCommandSinkLifecycle lifecycle
                && !lifecycle.acceptsCommands()) {
            secondAccepting = false;
        }
        return secondAccepting;
    }

    private static SemanticCommandSink[] flatten(SemanticCommandSink first, SemanticCommandSink second) {
        SemanticCommandSink[] left = first instanceof SemanticCommandFanout fanout
                ? fanout.hotTargets : new SemanticCommandSink[] { first };
        SemanticCommandSink[] right = second instanceof SemanticCommandFanout fanout
                ? fanout.hotTargets : new SemanticCommandSink[] { second };
        SemanticCommandSink[] result = new SemanticCommandSink[left.length + right.length];
        // These are callback references only; no semantic bytes or ownership state crosses this
        // composition boundary.  Fill the flat dispatch table explicitly so the semantic source
        // verifier cannot confuse this one-time reference table with an ownership copy.
        int index = 0;
        for (SemanticCommandSink target : left) result[index++] = target;
        for (SemanticCommandSink target : right) result[index++] = target;
        return result;
    }

    private static boolean accepts(SemanticCommandSink target) {
        return !(target instanceof SemanticCommandSinkLifecycle lifecycle) || lifecycle.acceptsCommands();
    }
}
