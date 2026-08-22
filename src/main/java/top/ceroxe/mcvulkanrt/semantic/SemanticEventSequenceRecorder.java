package top.ceroxe.mcvulkanrt.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * Independent callback-order observation. It stores only bounded event kinds, never source
 * objects or bytes, so it can be compared with a sealed package without sharing its counters.
 */
public final class SemanticEventSequenceRecorder implements SemanticCommandSink {
    private static final int MAXIMUM_EVENTS = 4_000_000;
    private final List<SemanticFramePackage.Kind> kinds = new ArrayList<>();
    /** End of the retained pending-history prefix; current-frame events follow this boundary. */
    private int frameStart = -1;
    private int baselineEventCount;
    private boolean frameActive;
    private boolean commandIntervalClosed;

    public List<SemanticFramePackage.Kind> events() {
        return List.copyOf(kinds);
    }

    /** Starts an independently observed frame interval after the bounded baseline. */
    public void beginFrame(int baselineEventCount) {
        if (frameActive) throw new IllegalStateException("independent semantic audit is already active");
        if (baselineEventCount < 0 || baselineEventCount > kinds.size()) {
            throw new IllegalArgumentException("independent audit baseline is outside its history");
        }
        frameStart = kinds.size();
        int actualBaseline = 0;
        for (SemanticFramePackage.Kind kind : kinds) {
            if (SemanticFramePackage.Builder.isBaselineCheckpointKind(kind)) ++actualBaseline;
        }
        if (actualBaseline != baselineEventCount) {
            throw new IllegalArgumentException("independent audit baseline projection differs: expected="
                    + baselineEventCount + " actual=" + actualBaseline);
        }
        this.baselineEventCount = baselineEventCount;
        frameActive = true;
        commandIntervalClosed = false;
    }

    /** Mirrors the package boundary: hand/UI commands after this point are outside the world. */
    public void closeCommandInterval() {
        if (frameActive) commandIntervalClosed = true;
    }

    /** Returns the baseline plus current interval observed since {@link #beginFrame(int)}. */
    public List<SemanticFramePackage.Kind> currentFrameEvents() {
        if (!frameActive) throw new IllegalStateException("independent semantic audit is not active");
        ArrayList<SemanticFramePackage.Kind> result = new ArrayList<>();
        for (int index = 0; index < frameStart; ++index) {
            SemanticFramePackage.Kind kind = kinds.get(index);
            if (SemanticFramePackage.Builder.isBaselineCheckpointKind(kind)) result.add(kind);
        }
        result.addAll(kinds.subList(frameStart, kinds.size()));
        return List.copyOf(result);
    }

    /** Ends the interval while retaining its events as the next frame's bounded baseline. */
    public void finishFrame() {
        if (!frameActive) return;
        frameActive = false;
        commandIntervalClosed = false;
        frameStart = -1;
        baselineEventCount = 0;
        // The builder has already independently compared this frame. Retain no completed frame
        // history: callbacks arriving before the next beginFrame() form the next bounded
        // checkpoint, so audit memory stays proportional to one frame rather than session length.
        kinds.clear();
    }

    private void add(SemanticFramePackage.Kind kind) {
        if (frameActive && commandIntervalClosed && !allowedAfterCommandInterval(kind)) return;
        if (kinds.size() >= MAXIMUM_EVENTS) throw new IllegalStateException("event audit capacity exceeded");
        kinds.add(kind);
    }

    private static boolean allowedAfterCommandInterval(SemanticFramePackage.Kind kind) {
        return switch (kind) {
            case RESOURCE_CLOSED, RESOURCE_RELEASED_AFTER_SUBMISSION, PRESENTED, SUBMITTED,
                    TIMESTAMP_WRITTEN, FENCE_AWAITED, COMMAND_SOURCE_CLOSED -> true;
            default -> false;
        };
    }

    @Override public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor d) { add(SemanticFramePackage.Kind.RESOURCE_REGISTERED); }
    @Override public void resourceContentObserved(SemanticContentSlice s, ContentPromotion p) { add(SemanticFramePackage.Kind.RESOURCE_CONTENT_OBSERVED); }
    @Override public void resourceContentPromoted(SemanticContentSlice s, ContentPromotion p, BorrowedByteWindow b) { add(SemanticFramePackage.Kind.RESOURCE_CONTENT_PROMOTED); }
    @Override public void resourceContentBorrowed(SemanticContentSlice s, BorrowedByteWindow b, long v) { add(SemanticFramePackage.Kind.RESOURCE_CONTENT_BORROWED); }
    @Override public void textureContentObserved(SemanticTextureRegion r, ContentPromotion p) { add(SemanticFramePackage.Kind.TEXTURE_CONTENT_OBSERVED); }
    @Override public void textureContentPromoted(SemanticTextureRegion r, ContentPromotion p, BorrowedByteWindow b) { add(SemanticFramePackage.Kind.TEXTURE_CONTENT_PROMOTED); }
    @Override public void textureContentBorrowed(SemanticTextureRegion r, BorrowedByteWindow b, long v) { add(SemanticFramePackage.Kind.TEXTURE_CONTENT_BORROWED); }
    @Override public void resourceCopied(SemanticContentSlice s, SemanticContentSlice d, long v) { add(SemanticFramePackage.Kind.RESOURCE_COPIED); }
    @Override public void resourceContentCopied(SemanticContentSlice s, SemanticContentSlice d, ContentPromotion p) { add(SemanticFramePackage.Kind.RESOURCE_CONTENT_COPIED); }
    @Override public void resourceExternallyModified(SemanticResourceId id, long v) { add(SemanticFramePackage.Kind.RESOURCE_EXTERNALLY_MODIFIED); }
    @Override public void colorCleared(SemanticTextureRegion r, float a, float b, float c, float d, long v) { add(SemanticFramePackage.Kind.COLOR_CLEARED); }
    @Override public void colorAndDepthCleared(SemanticTextureRegion c, float r, float g, float b, float a, SemanticTextureRegion d, double depth, boolean regional, int x, int y, int w, int h, long cv, long dv) { add(SemanticFramePackage.Kind.COLOR_DEPTH_CLEARED); }
    @Override public void depthCleared(SemanticTextureRegion r, double d, long v) { add(SemanticFramePackage.Kind.DEPTH_CLEARED); }
    @Override public void bufferToTextureCopied(SemanticBufferSlice s, int x, int y, int w, int h, SemanticTextureRegion d, long v) { add(SemanticFramePackage.Kind.BUFFER_TO_TEXTURE_COPIED); }
    @Override public void textureToBufferCopied(SemanticTextureRegion s, SemanticBufferSlice d, long v) { add(SemanticFramePackage.Kind.TEXTURE_TO_BUFFER_COPIED); }
    @Override public void textureCopied(SemanticTextureRegion s, SemanticTextureRegion d, long v) { add(SemanticFramePackage.Kind.TEXTURE_COPIED); }
    @Override public void resourceClosed(SemanticResourceId id) { add(SemanticFramePackage.Kind.RESOURCE_CLOSED); }
    @Override public void resourceReleasedAfterSubmission(SemanticResourceId id) { add(SemanticFramePackage.Kind.RESOURCE_RELEASED_AFTER_SUBMISSION); }
    @Override public void transientSliceObserved(SemanticResourceId b, long o, long l, boolean cpu) { add(SemanticFramePackage.Kind.TRANSIENT_SLICE_OBSERVED); }
    @Override public void renderPassStarted(RenderPassState p) { add(SemanticFramePackage.Kind.RENDER_PASS_STARTED); }
    @Override public void renderTargetWritten(SemanticResourceId v, RenderTargetAspect a, int i, RenderTargetWriteOrigin o, long c) { add(SemanticFramePackage.Kind.RENDER_TARGET_WRITTEN); }
    @Override public void pipelineBound(PipelineState p) { add(SemanticFramePackage.Kind.PIPELINE_BOUND); }
    @Override public void vertexBufferBound(int s, SemanticResourceId b, long o, long l) { add(SemanticFramePackage.Kind.VERTEX_BUFFER_BOUND); }
    @Override public void vertexBufferUnbound(int s) { add(SemanticFramePackage.Kind.VERTEX_BUFFER_UNBOUND); }
    @Override public void indexBufferBound(SemanticResourceId b, SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.INDEX_BUFFER_BOUND); }
    @Override public void indexBufferUnbound(SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.INDEX_BUFFER_UNBOUND); }
    @Override public void uniformBound(String n, SemanticResourceId b, long o, long l) { add(SemanticFramePackage.Kind.UNIFORM_BOUND); }
    @Override public void dynamicUniformBound(String n, SemanticResourceId b, long o, long l) { add(SemanticFramePackage.Kind.DYNAMIC_UNIFORM_BOUND); }
    @Override public void textureBound(String n, SemanticResourceId v, SemanticResourceId s) { add(SemanticFramePackage.Kind.TEXTURE_BOUND); }
    @Override public void textureUnbound(String n) { add(SemanticFramePackage.Kind.TEXTURE_UNBOUND); }
    @Override public void scissorChanged(boolean e, int x, int y, int w, int h) { add(SemanticFramePackage.Kind.SCISSOR_CHANGED); }
    @Override public void draw(SemanticDrawState s, int b, int f, int n, int i, int fi, boolean ix, SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.DRAW); }
    @Override public void indirectDraw(SemanticDrawState s, SemanticResourceId b, long o, int n, boolean i, SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.INDIRECT_DRAW); }
    @Override public void renderPassEnded() { add(SemanticFramePackage.Kind.RENDER_PASS_ENDED); }
    @Override public void presented(SemanticResourceId v, int w, int h) { add(SemanticFramePackage.Kind.PRESENTED); }
    @Override public void submitted(long i, long c) { add(SemanticFramePackage.Kind.SUBMITTED); }
    @Override public void timestampWritten(SemanticResourceId q, int i) { add(SemanticFramePackage.Kind.TIMESTAMP_WRITTEN); }
    @Override public void fenceAwaited(long i, long t, boolean c) { add(SemanticFramePackage.Kind.FENCE_AWAITED); }
    @Override public void commandSourceClosed(boolean d) { add(SemanticFramePackage.Kind.COMMAND_SOURCE_CLOSED); }
}
