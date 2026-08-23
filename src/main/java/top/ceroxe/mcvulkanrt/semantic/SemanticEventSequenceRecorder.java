package top.ceroxe.mcvulkanrt.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * Independent callback-order observation. It stores bounded event kinds plus parameter digests,
 * never source objects or bytes, so replay can be checked without sharing the package builder's
 * mutable state.
 */
public final class SemanticEventSequenceRecorder implements SemanticCommandSink {
    private static final int MAXIMUM_EVENTS = 4_000_000;
    private static final int MAXIMUM_EXCLUDED_EVENT_SAMPLES = 256;
    private final List<SemanticFramePackage.Kind> kinds = new ArrayList<>();
    private final List<Long> facts = new ArrayList<>();
    private final List<SemanticFramePackage.ExcludedEvent> excludedEvents = new ArrayList<>();
    /** End of the retained pending-history prefix; current-frame events follow this boundary. */
    private int frameStart = -1;
    private int baselineEventCount;
    private boolean frameActive;
    private boolean commandIntervalClosed;
    private long observedOrdinal;
    private long excludedEventCount;

    public List<SemanticFramePackage.Kind> events() {
        return List.copyOf(kinds);
    }

    public List<Long> factEvents() {
        return List.copyOf(facts);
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
        // The package builder rebases its physical observation coordinate to the projected
        // baseline (checkpoint events only).  The independent recorder may still retain
        // non-baseline history in `kinds`, so using kinds.size() here shifts every excluded
        // event and creates a false boundary mismatch.  Both observers must share the same
        // frame-local coordinate origin while retaining their independent callback facts.
        observedOrdinal = baselineEventCount;
        excludedEventCount = 0L;
        excludedEvents.clear();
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

    /** Returns parameter digests using the same baseline projection as currentFrameEvents(). */
    public List<Long> currentFrameFacts() {
        if (!frameActive) throw new IllegalStateException("independent semantic audit is not active");
        ArrayList<Long> result = new ArrayList<>();
        for (int index = 0; index < frameStart; ++index) {
            if (SemanticFramePackage.Builder.isBaselineCheckpointKind(kinds.get(index))) result.add(facts.get(index));
        }
        result.addAll(facts.subList(frameStart, facts.size()));
        return List.copyOf(result);
    }

    public List<SemanticFramePackage.ExcludedEvent> currentExcludedEvents() {
        if (!frameActive) throw new IllegalStateException("independent semantic audit is not active");
        return List.copyOf(excludedEvents);
    }

    public long currentExcludedEventCount() {
        if (!frameActive) throw new IllegalStateException("independent semantic audit is not active");
        return excludedEventCount;
    }

    /** Ends the interval while retaining its events as the next frame's bounded baseline. */
    public void finishFrame() {
        if (!frameActive) return;
        frameActive = false;
        commandIntervalClosed = false;
        frameStart = -1;
        baselineEventCount = 0;
        observedOrdinal = 0L;
        excludedEventCount = 0L;
        excludedEvents.clear();
        // The builder has already independently compared this frame. Retain no completed frame
        // history: callbacks arriving before the next beginFrame() form the next bounded
        // checkpoint, so audit memory stays proportional to one frame rather than session length.
        kinds.clear();
        facts.clear();
    }

    private void add(SemanticFramePackage.Kind kind) {
        add(kind, new Object[0]);
    }

    private void add(SemanticFramePackage.Kind kind, Object... values) {
        addFact(kind, kind, values);
    }

    private void addFact(SemanticFramePackage.Kind kind, SemanticFramePackage.Kind factKind,
            Object... values) {
        long observed = observedOrdinal++;
        if (frameActive && commandIntervalClosed && !allowedAfterCommandInterval(kind)) {
            excludedEventCount = Math.addExact(excludedEventCount, 1L);
            if (excludedEvents.size() < MAXIMUM_EXCLUDED_EVENT_SAMPLES) {
                excludedEvents.add(new SemanticFramePackage.ExcludedEvent(observed, kind,
                        SemanticEventFacts.fingerprint(factKind, values)));
            }
            return;
        }
        if (kinds.size() >= MAXIMUM_EVENTS) throw new IllegalStateException("event audit capacity exceeded");
        kinds.add(kind);
        facts.add(SemanticEventFacts.fingerprint(factKind, values));
    }

    private static boolean allowedAfterCommandInterval(SemanticFramePackage.Kind kind) {
        return switch (kind) {
            case RESOURCE_CLOSED, RESOURCE_RELEASED_AFTER_SUBMISSION, PRESENTED, SUBMITTED,
                    TIMESTAMP_WRITTEN, FENCE_AWAITED, COMMAND_SOURCE_CLOSED -> true;
            default -> false;
        };
    }

    @Override public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor d) { add(SemanticFramePackage.Kind.RESOURCE_REGISTERED, id, d); }
    @Override public void resourceContentObserved(SemanticContentSlice s, ContentPromotion p) { add(SemanticFramePackage.Kind.RESOURCE_CONTENT_OBSERVED, s, p); }
    @Override public void resourceContentPromoted(SemanticContentSlice s, ContentPromotion p, BorrowedByteWindow b) { if (p.changed()) add(SemanticFramePackage.Kind.RESOURCE_CONTENT_PROMOTED, s, p, b); else addFact(SemanticFramePackage.Kind.RESOURCE_CONTENT_PROMOTED, SemanticFramePackage.Kind.RESOURCE_CONTENT_OBSERVED, s, p); }
    @Override public void resourceContentBorrowed(SemanticContentSlice s, BorrowedByteWindow b, long v) { add(SemanticFramePackage.Kind.RESOURCE_CONTENT_BORROWED, s, v, b); }
    @Override public void textureContentObserved(SemanticTextureRegion r, ContentPromotion p) { add(SemanticFramePackage.Kind.TEXTURE_CONTENT_OBSERVED, r, p); }
    @Override public void textureContentPromoted(SemanticTextureRegion r, ContentPromotion p, BorrowedByteWindow b) { if (p.changed()) add(SemanticFramePackage.Kind.TEXTURE_CONTENT_PROMOTED, r, p, b); else addFact(SemanticFramePackage.Kind.TEXTURE_CONTENT_PROMOTED, SemanticFramePackage.Kind.TEXTURE_CONTENT_OBSERVED, r, p); }
    @Override public void textureContentBorrowed(SemanticTextureRegion r, BorrowedByteWindow b, long v) { add(SemanticFramePackage.Kind.TEXTURE_CONTENT_BORROWED, r, v, b); }
    @Override public void resourceCopied(SemanticContentSlice s, SemanticContentSlice d, long v) { add(SemanticFramePackage.Kind.RESOURCE_COPIED, s, d, v); }
    @Override public void resourceContentCopied(SemanticContentSlice s, SemanticContentSlice d, ContentPromotion p) { add(SemanticFramePackage.Kind.RESOURCE_CONTENT_COPIED, s, d, p); }
    @Override public void resourceExternallyModified(SemanticResourceId id, long v) { add(SemanticFramePackage.Kind.RESOURCE_EXTERNALLY_MODIFIED, id, v); }
    @Override public void colorCleared(SemanticTextureRegion r, float a, float b, float c, float d, long v) { add(SemanticFramePackage.Kind.COLOR_CLEARED, r, a, b, c, d, v); }
    @Override public void colorAndDepthCleared(SemanticTextureRegion c, float r, float g, float b, float a, SemanticTextureRegion d, double depth, boolean regional, int x, int y, int w, int h, long cv, long dv) { add(SemanticFramePackage.Kind.COLOR_DEPTH_CLEARED, c, r, g, b, a, d, depth, regional, x, y, w, h, cv, dv); }
    @Override public void depthCleared(SemanticTextureRegion r, double d, long v) { add(SemanticFramePackage.Kind.DEPTH_CLEARED, r, d, v); }
    @Override public void bufferToTextureCopied(SemanticBufferSlice s, int x, int y, int w, int h, SemanticTextureRegion d, long v) { add(SemanticFramePackage.Kind.BUFFER_TO_TEXTURE_COPIED, s, x, y, w, h, d, v); }
    @Override public void textureToBufferCopied(SemanticTextureRegion s, SemanticBufferSlice d, long v) { add(SemanticFramePackage.Kind.TEXTURE_TO_BUFFER_COPIED, s, d, v); }
    @Override public void textureCopied(SemanticTextureRegion s, SemanticTextureRegion d, long v) { add(SemanticFramePackage.Kind.TEXTURE_COPIED, s, d, v); }
    @Override public void resourceClosed(SemanticResourceId id) { add(SemanticFramePackage.Kind.RESOURCE_CLOSED, id); }
    @Override public void resourceReleasedAfterSubmission(SemanticResourceId id) { add(SemanticFramePackage.Kind.RESOURCE_RELEASED_AFTER_SUBMISSION, id); }
    @Override public void transientSliceObserved(SemanticResourceId b, long o, long l, boolean cpu) { add(SemanticFramePackage.Kind.TRANSIENT_SLICE_OBSERVED, b, o, l, cpu); }
    @Override public void renderPassStarted(RenderPassState p) { add(SemanticFramePackage.Kind.RENDER_PASS_STARTED, p); }
    @Override public void renderTargetWritten(SemanticResourceId v, RenderTargetAspect a, int i, RenderTargetWriteOrigin o, long c) { add(SemanticFramePackage.Kind.RENDER_TARGET_WRITTEN, v, a, i, o, c); }
    @Override public void pipelineBound(PipelineState p) { add(SemanticFramePackage.Kind.PIPELINE_BOUND, p); }
    @Override public void vertexBufferBound(int s, SemanticResourceId b, long o, long l) { add(SemanticFramePackage.Kind.VERTEX_BUFFER_BOUND, s, b, o, l); }
    @Override public void vertexBufferUnbound(int s) { add(SemanticFramePackage.Kind.VERTEX_BUFFER_UNBOUND, s); }
    @Override public void indexBufferBound(SemanticResourceId b, SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.INDEX_BUFFER_BOUND, b, e); }
    @Override public void indexBufferUnbound(SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.INDEX_BUFFER_UNBOUND, e); }
    @Override public void uniformBound(String n, SemanticResourceId b, long o, long l) { add(SemanticFramePackage.Kind.UNIFORM_BOUND, n, b, o, l); }
    @Override public void dynamicUniformBound(String n, SemanticResourceId b, long o, long l) { add(SemanticFramePackage.Kind.DYNAMIC_UNIFORM_BOUND, n, b, o, l); }
    @Override public void textureBound(String n, SemanticResourceId v, SemanticResourceId s) { add(SemanticFramePackage.Kind.TEXTURE_BOUND, n, v, s); }
    @Override public void textureUnbound(String n) { add(SemanticFramePackage.Kind.TEXTURE_UNBOUND, n); }
    @Override public void scissorChanged(boolean e, int x, int y, int w, int h) { add(SemanticFramePackage.Kind.SCISSOR_CHANGED, e, x, y, w, h); }
    @Override public void draw(SemanticDrawState s, int b, int f, int n, int i, int fi, boolean ix, SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.DRAW, SemanticDrawPacket.capture(s, b, f, n, i, fi, ix, e)); }
    @Override public void multiDraw(SemanticMultiDrawPacket packet) { add(SemanticFramePackage.Kind.MULTI_DRAW, packet); }
    @Override public void indirectDraw(SemanticDrawState s, SemanticResourceId b, long o, int n, boolean i, SemanticDrawState.IndexEncoding e) { add(SemanticFramePackage.Kind.INDIRECT_DRAW, new SemanticIndirectDrawPacket(SemanticDrawPacket.capture(s, 0, 0, 0, 1, 0, i, e), b, o, n)); }
    @Override public void renderPassEnded() { add(SemanticFramePackage.Kind.RENDER_PASS_ENDED); }
    @Override public void presented(SemanticResourceId v, int w, int h) { add(SemanticFramePackage.Kind.PRESENTED, v, w, h); }
    @Override public void submitted(long i, long c) { add(SemanticFramePackage.Kind.SUBMITTED, i, c); }
    @Override public void timestampWritten(SemanticResourceId q, int i) { add(SemanticFramePackage.Kind.TIMESTAMP_WRITTEN, q, i); }
    @Override public void fenceAwaited(long i, long t, boolean c) { add(SemanticFramePackage.Kind.FENCE_AWAITED, i, t, c); }
    @Override public void commandSourceClosed(boolean d) { add(SemanticFramePackage.Kind.COMMAND_SOURCE_CLOSED, d); }
}
