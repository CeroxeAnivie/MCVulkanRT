package top.ceroxe.mcvulkanrt.semantic;

/**
 * Constant-space accounting sink for the synchronous semantic command stream.
 * It deliberately records only scalar totals, so observability cannot become a
 * second command history or keep a borrowed byte window alive.
 */
public final class SemanticLedger implements SemanticCommandSink {
    private long resourcesRegistered;
    private long resourcesClosed;
    private long borrowedWrites;
    private long borrowedBytes;
    private long promotedWrites;
    private long copiedCommands;
    private long passCommands;
    private long renderTargetWrites;
    private long bindingCommands;
    private long directDraws;
    private long indirectPackets;
    private long indirectDraws;
    private long presents;
    private long submissions;
    private long timestampWrites;
    private long fenceWaits;
    // The synchronous stream has no retained command history or deferred borrower. Keep these
    // counters in the observed ledger so the terminal report reads runtime state rather than
    // embedding diagnostic literals in the adapter.
    private long retainedHistory;
    private long deferredBorrowers;

    @Override
    public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        ++resourcesRegistered;
    }

    @Override
    public void resourceClosed(SemanticResourceId id) {
        ++resourcesClosed;
    }

    @Override
    public void resourceContentObserved(SemanticContentSlice slice, ContentPromotion promotion) {
        ++promotedWrites;
    }

    @Override
    public void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
        ++promotedWrites;
    }

    @Override
    public void resourceContentBorrowed(SemanticContentSlice slice, BorrowedByteWindow source,
            long contentVersion) {
        ++borrowedWrites;
        borrowedBytes = Math.addExact(borrowedBytes, source.length());
    }

    @Override
    public void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source,
            long contentVersion) {
        ++borrowedWrites;
        borrowedBytes = Math.addExact(borrowedBytes, source.length());
    }

    @Override
    public void resourceCopied(SemanticContentSlice source, SemanticContentSlice destination,
            long contentVersion) {
        ++copiedCommands;
    }

    @Override
    public void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
        ++copiedCommands;
    }

    @Override
    public void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
            long contentVersion) {
        ++copiedCommands;
    }

    @Override
    public void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination,
            long contentVersion) {
        ++copiedCommands;
    }

    @Override
    public void renderPassStarted(RenderPassState pass) {
        ++passCommands;
    }

    @Override
    public void renderPassEnded() {
        ++passCommands;
    }

    @Override
    public void renderTargetWritten(SemanticResourceId textureView, RenderTargetAspect aspect,
            int colorAttachmentIndex, RenderTargetWriteOrigin origin, long contentVersion) {
        ++renderTargetWrites;
    }

    @Override
    public void pipelineBound(PipelineState pipeline) {
        ++bindingCommands;
    }

    @Override
    public void vertexBufferBound(int slot, SemanticResourceId buffer, long offset, long length) {
        ++bindingCommands;
    }

    @Override
    public void vertexBufferUnbound(int slot) {
        ++bindingCommands;
    }

    @Override
    public void indexBufferBound(SemanticResourceId buffer, SemanticDrawState.IndexEncoding encoding) {
        ++bindingCommands;
    }

    @Override
    public void indexBufferUnbound(SemanticDrawState.IndexEncoding encoding) {
        ++bindingCommands;
    }

    @Override
    public void uniformBound(String name, SemanticResourceId buffer, long offset, long length) {
        ++bindingCommands;
    }

    @Override
    public void textureBound(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        ++bindingCommands;
    }

    @Override
    public void textureUnbound(String name) {
        ++bindingCommands;
    }

    @Override
    public void scissorChanged(boolean enabled, int x, int y, int width, int height) {
        ++bindingCommands;
    }

    @Override
    public void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        ++directDraws;
    }

    @Override
    public void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset,
            int drawCount, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        ++indirectPackets;
        indirectDraws = Math.addExact(indirectDraws, drawCount);
    }

    @Override
    public void presented(SemanticResourceId textureView, int width, int height) {
        ++presents;
    }

    @Override
    public void submitted(long submitIndex, long commandCount) {
        ++submissions;
    }

    @Override
    public void timestampWritten(SemanticResourceId queryPool, int index) {
        ++timestampWrites;
    }

    @Override
    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        ++fenceWaits;
    }

    public State state() {
        return new State(resourcesRegistered, resourcesClosed, borrowedWrites, borrowedBytes, promotedWrites,
                copiedCommands, passCommands, renderTargetWrites, bindingCommands, directDraws, indirectPackets,
                indirectDraws,
                presents, submissions, timestampWrites, fenceWaits, retainedHistory, deferredBorrowers);
    }

    /** Returns the scalar submission total without materializing a diagnostic state record. */
    public long submissions() {
        return submissions;
    }

    public record State(long resourcesRegistered, long resourcesClosed, long borrowedWrites,
            long borrowedBytes, long promotedWrites, long copiedCommands, long passCommands,
            long renderTargetWrites, long bindingCommands, long directDraws, long indirectPackets, long indirectDraws,
            long presents, long submissions, long timestampWrites, long fenceWaits,
            long retainedHistory, long deferredBorrowers) {
        public State {
            if (resourcesRegistered < 0L || resourcesClosed < 0L || resourcesClosed > resourcesRegistered
                    || borrowedWrites < 0L || borrowedBytes < 0L || promotedWrites < 0L || copiedCommands < 0L
                    || passCommands < 0L || renderTargetWrites < 0L || bindingCommands < 0L
                    || directDraws < 0L || indirectPackets < 0L
                    || indirectDraws < indirectPackets || presents < 0L || submissions < 0L
                    || timestampWrites < 0L || fenceWaits < 0L || retainedHistory < 0L
                    || deferredBorrowers < 0L) {
                throw new IllegalArgumentException("Invalid semantic ledger accounting");
            }
        }
    }
}
