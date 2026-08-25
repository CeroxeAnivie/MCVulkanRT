package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The only complete semantic product exposed to a downstream renderer.
 *
 * <p>The package is sealed at the terminal submission boundary.  It contains the immutable
 * world facts, the complete ordered semantic command stream, exact submit boundaries, explicit
 * rejection evidence, and an owned byte view.  No backend object, renderer API type, host handle,
 * or borrowed callback window can enter this object.</p>
 */
public final class SemanticFramePackage implements AutoCloseable {
    private final SemanticWorldFrame world;
    /** Semantic events observed immediately before this frame and required to establish its baseline. */
    private final List<Event> baselineEvents;
    private final List<Event> events;
    private final List<Submission> submissions;
    private final List<Rejection> rejections;
    private final List<ExcludedEvent> excludedEvents;
    private final long excludedEventCount;
    private final SemanticAssetView assets;
    private final List<CapturedBytes> capturedBytes;
    private final OwnershipProof ownership;
    private final SemanticGeneration.Snapshot generation;
    /** A backend and the asynchronous high-observation verifier may own the same immutable package. */
    private final AtomicInteger references = new AtomicInteger(1);
    private boolean closed;

    private SemanticFramePackage(SemanticWorldFrame world, List<Event> baselineEvents,
            List<Event> events,
            List<Submission> submissions, List<Rejection> rejections, List<ExcludedEvent> excludedEvents,
            long excludedEventCount,
            SemanticAssetView assets,
            List<CapturedBytes> capturedBytes, OwnershipProof ownership,
            SemanticGeneration.Snapshot generation) {
        this.world = Objects.requireNonNull(world, "world");
        this.baselineEvents = freezeEvents(Objects.requireNonNull(baselineEvents, "baselineEvents"));
        this.events = freezeEvents(Objects.requireNonNull(events, "events"));
        this.submissions = List.copyOf(Objects.requireNonNull(submissions, "submissions"));
        this.rejections = List.copyOf(Objects.requireNonNull(rejections, "rejections"));
        this.excludedEvents = List.copyOf(Objects.requireNonNull(excludedEvents, "excludedEvents"));
        if (excludedEventCount < this.excludedEvents.size()) {
            throw new IllegalArgumentException("excluded event count is smaller than its samples");
        }
        this.excludedEventCount = excludedEventCount;
        this.assets = Objects.requireNonNull(assets, "assets");
        this.capturedBytes = List.copyOf(Objects.requireNonNull(capturedBytes, "capturedBytes"));
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.generation = Objects.requireNonNull(generation, "generation");
        validate();
    }

    private static List<Event> freezeEvents(List<Event> source) {
        // MergedEventList owns detached primitive arrays and is immutable after construction. Keep
        // it lazy so ordinary capture can seal and release a package without allocating one Event
        // object for every draw. All other callers retain the defensive immutable list boundary.
        return source instanceof MergedEventList ? source : List.copyOf(source);
    }

    public SemanticWorldFrame world() {
        requireOpen();
        return world;
    }

    public List<Event> events() {
        requireOpen();
        return events;
    }

    /**
     * Returns the bounded pre-frame resource-state checkpoint needed to establish current
     * resource state.  Completed prior pass/draw/submit transactions are deliberately not part of
     * this interval: replaying them would require historical input bytes that no longer belong to
     * the current frame and would make a valid current package fail ownership proof.
     */
    public List<Event> baselineEvents() {
        requireOpen();
        return baselineEvents;
    }

    /** Returns the number of current-interval events without materializing deferred draw markers. */
    public long eventCount() {
        requireOpen();
        return events.size();
    }

    /** Returns a scalar event count without allocating an iterator or Event envelope per draw. */
    public long eventCount(Kind kind) {
        requireOpen();
        Objects.requireNonNull(kind, "kind");
        if (events instanceof MergedEventList merged) return merged.countKind(kind);
        long count = 0L;
        for (Event event : events) if (event.kind() == kind) count++;
        return count;
    }

    /** Returns the bounded baseline size used by high-observation summaries. */
    public long baselineEventCount() {
        requireOpen();
        return baselineEvents.size();
    }

    public List<Submission> submissions() {
        requireOpen();
        return submissions;
    }

    public List<Rejection> rejections() {
        requireOpen();
        return rejections;
    }

    /**
     * Bounded evidence for callbacks observed after the world command interval was closed.
     * These callbacks are intentionally outside this world package (for example HUD/UI work),
     * but they must never disappear without a count and parameter digest.
     */
    public List<ExcludedEvent> excludedEvents() {
        requireOpen();
        return excludedEvents;
    }

    public long excludedEventCount() {
        requireOpen();
        return excludedEventCount;
    }

    public SemanticAssetView assets() {
        requireOpen();
        return assets;
    }

    public OwnershipProof ownership() {
        requireOpen();
        return ownership;
    }

    /** Immutable provenance snapshot for this exact package generation. */
    public SemanticGeneration.Snapshot generation() {
        requireOpen();
        return generation;
    }

    /** Retains the immutable package for a second consumer without copying its semantic bytes. */
    public synchronized SemanticFramePackage retain() {
        if (closed) throw new IllegalStateException("semantic frame package is closed");
        references.incrementAndGet();
        return this;
    }

    /**
     * Replays the immutable semantic history into a consumer after the package has been sealed.
     *
     * <p>This is the only supported way for a backend projector to observe a captured interval.
     * The replay includes the bounded baseline first, then the current interval, so resource
     * retirement or a terminal submit that arrived between two intervals cannot be reordered. Any
     * upload callback receives a fresh window backed by package-owned bytes; no source callback
     * object can cross this boundary.</p>
     */
    public void replayTo(SemanticCommandSink target) {
        requireOpen();
        Objects.requireNonNull(target, "target");
        target.frameView(world.view());
        replayEvents(baselineEvents, target);
        replayEvents(events, target);
    }

    /** Deterministic digest includes frame-global camera/environment facts as well as events. */
    public long frameFingerprint() {
        requireOpen();
        long result = SemanticFingerprint.begin();
        result = SemanticFingerprint.add(result, world.sequence());
        result = SemanticFingerprint.add(result, world.width());
        result = SemanticFingerprint.add(result, world.height());
        result = SemanticFingerprint.addView(result, world.view());
        for (Event event : baselineEvents) {
            result = SemanticFingerprint.add(result, SemanticEventFacts.fingerprint(event));
        }
        for (Event event : events) {
            result = SemanticFingerprint.add(result, SemanticEventFacts.fingerprint(event));
        }
        return result;
    }

    private void replayEvents(List<Event> source, SemanticCommandSink target) {
        for (Event event : source) replayEvent(event, target);
    }

    private void replayEvent(Event event, SemanticCommandSink target) {
        switch (event.kind()) {
            case RESOURCE_REGISTERED -> target.resourceRegistered(event.value(0, SemanticResourceId.class),
                    event.value(1, SemanticResourceDescriptor.class));
            case RESOURCE_CONTENT_OBSERVED -> target.resourceContentObserved(
                    event.value(0, SemanticContentSlice.class), event.value(1, ContentPromotion.class));
            case RESOURCE_CONTENT_PROMOTED -> {
                SemanticContentSlice slice = event.value(0, SemanticContentSlice.class);
                ContentPromotion promotion = event.value(1, ContentPromotion.class);
                if (!promotion.changed()) target.resourceContentObserved(slice, promotion);
                else replayBufferPromotion(target, slice, promotion,
                        event.value(2, CapturedBytes.class));
            }
            case RESOURCE_CONTENT_BORROWED -> {
                SemanticContentSlice slice = event.value(0, SemanticContentSlice.class);
                long version = event.value(1, Long.class);
                replayBufferBorrow(target, slice, version, event.value(2, CapturedBytes.class));
            }
            case TEXTURE_CONTENT_OBSERVED -> target.textureContentObserved(
                    event.value(0, SemanticTextureRegion.class), event.value(1, ContentPromotion.class));
            case TEXTURE_CONTENT_PROMOTED -> {
                SemanticTextureRegion region = event.value(0, SemanticTextureRegion.class);
                ContentPromotion promotion = event.value(1, ContentPromotion.class);
                if (!promotion.changed()) target.textureContentObserved(region, promotion);
                else replayTexturePromotion(target, region, promotion,
                        event.value(2, CapturedBytes.class));
            }
            case TEXTURE_CONTENT_BORROWED -> {
                SemanticTextureRegion region = event.value(0, SemanticTextureRegion.class);
                long version = event.value(1, Long.class);
                replayTextureBorrow(target, region, version, event.value(2, CapturedBytes.class));
            }
            case RESOURCE_COPIED -> target.resourceCopied(event.value(0, SemanticContentSlice.class),
                    event.value(1, SemanticContentSlice.class), event.value(2, Long.class));
            case RESOURCE_CONTENT_COPIED -> target.resourceContentCopied(event.value(0, SemanticContentSlice.class),
                    event.value(1, SemanticContentSlice.class), event.value(2, ContentPromotion.class));
            case RESOURCE_EXTERNALLY_MODIFIED -> target.resourceExternallyModified(
                    event.value(0, SemanticResourceId.class), event.value(1, Long.class));
            case COLOR_CLEARED -> target.colorCleared(event.value(0, SemanticTextureRegion.class),
                    event.value(1, Float.class), event.value(2, Float.class), event.value(3, Float.class),
                    event.value(4, Float.class), event.value(5, Long.class));
            case COLOR_DEPTH_CLEARED -> target.colorAndDepthCleared(event.value(0, SemanticTextureRegion.class),
                    event.value(1, Float.class), event.value(2, Float.class), event.value(3, Float.class),
                    event.value(4, Float.class), event.value(5, SemanticTextureRegion.class),
                    event.value(6, Double.class), event.value(7, Boolean.class), event.value(8, Integer.class),
                    event.value(9, Integer.class), event.value(10, Integer.class), event.value(11, Integer.class),
                    event.value(12, Long.class), event.value(13, Long.class));
            case DEPTH_CLEARED -> target.depthCleared(event.value(0, SemanticTextureRegion.class),
                    event.value(1, Double.class), event.value(2, Long.class));
            case BUFFER_TO_TEXTURE_COPIED -> target.bufferToTextureCopied(event.value(0, SemanticBufferSlice.class),
                    event.value(1, Integer.class), event.value(2, Integer.class), event.value(3, Integer.class),
                    event.value(4, Integer.class), event.value(5, SemanticTextureRegion.class), event.value(6, Long.class));
            case TEXTURE_TO_BUFFER_COPIED -> target.textureToBufferCopied(event.value(0, SemanticTextureRegion.class),
                    event.value(1, SemanticBufferSlice.class), event.value(2, Long.class));
            case TEXTURE_COPIED -> target.textureCopied(event.value(0, SemanticTextureRegion.class),
                    event.value(1, SemanticTextureRegion.class), event.value(2, Long.class));
            case RESOURCE_CLOSED -> target.resourceClosed(event.value(0, SemanticResourceId.class));
            case RESOURCE_RELEASED_AFTER_SUBMISSION -> target.resourceReleasedAfterSubmission(
                    event.value(0, SemanticResourceId.class));
            case TRANSIENT_SLICE_OBSERVED -> target.transientSliceObserved(event.value(0, SemanticResourceId.class),
                    event.value(1, Long.class), event.value(2, Long.class), event.value(3, Boolean.class));
            case RENDER_PASS_STARTED -> target.renderPassStarted(event.value(0, RenderPassState.class));
            case RENDER_TARGET_WRITTEN -> target.renderTargetWritten(event.value(0, SemanticResourceId.class),
                    event.value(1, SemanticCommandSink.RenderTargetAspect.class), event.value(2, Integer.class),
                    event.value(3, SemanticCommandSink.RenderTargetWriteOrigin.class), event.value(4, Long.class));
            case PIPELINE_BOUND -> target.pipelineBound(event.value(0, PipelineState.class));
            case VERTEX_BUFFER_BOUND -> target.vertexBufferBound(event.value(0, Integer.class),
                    event.value(1, SemanticResourceId.class), event.value(2, Long.class), event.value(3, Long.class));
            case VERTEX_BUFFER_UNBOUND -> target.vertexBufferUnbound(event.value(0, Integer.class));
            case INDEX_BUFFER_BOUND -> target.indexBufferBound(event.value(0, SemanticResourceId.class),
                    event.value(1, SemanticDrawState.IndexEncoding.class));
            case INDEX_BUFFER_UNBOUND -> target.indexBufferUnbound(event.value(0, SemanticDrawState.IndexEncoding.class));
            case UNIFORM_BOUND -> target.uniformBound(event.value(0, String.class), event.value(1, SemanticResourceId.class),
                    event.value(2, Long.class), event.value(3, Long.class));
            case DYNAMIC_UNIFORM_BOUND -> target.dynamicUniformBound(event.value(0, String.class),
                    event.value(1, SemanticResourceId.class), event.value(2, Long.class), event.value(3, Long.class));
            case TEXTURE_BOUND -> target.textureBound(event.value(0, String.class), event.value(1, SemanticResourceId.class),
                    event.value(2, SemanticResourceId.class));
            case TEXTURE_UNBOUND -> target.textureUnbound(event.value(0, String.class));
            case SCISSOR_CHANGED -> target.scissorChanged(event.value(0, Boolean.class), event.value(1, Integer.class),
                    event.value(2, Integer.class), event.value(3, Integer.class), event.value(4, Integer.class));
            case DRAW -> {
                SemanticDrawPacket packet = event.hasDeferredDraw()
                        ? SemanticDrawPacket.fromWorldDraw(world.draws().get(event.deferredDrawIndex()))
                        : event.value(0, SemanticDrawPacket.class);
                target.draw(packet.stateView(), packet.baseVertex(), packet.firstElement(), packet.elementCount(),
                        packet.instanceCount(), packet.firstInstance(), packet.indexed(), packet.indexEncoding());
            }
            case MULTI_DRAW -> target.multiDraw(event.value(0, SemanticMultiDrawPacket.class));
            case INDIRECT_DRAW -> {
                SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                SemanticDrawPacket state = packet.state();
                target.indirectDraw(state.stateView(), packet.commandBuffer(), packet.offset(), packet.drawCount(),
                        state.indexed(), state.indexEncoding(), packet.decodedDraws(), packet.decodeComplete());
            }
            case RENDER_PASS_ENDED -> target.renderPassEnded();
            case PRESENTED -> target.presented(event.value(0, SemanticResourceId.class), event.value(1, Integer.class),
                    event.value(2, Integer.class));
            case SUBMITTED -> target.submitted(event.value(0, Long.class), event.value(1, Long.class));
            case TIMESTAMP_WRITTEN -> target.timestampWritten(event.value(0, SemanticResourceId.class),
                    event.value(1, Integer.class));
            case FENCE_AWAITED -> target.fenceAwaited(event.value(0, Long.class), event.value(1, Long.class),
                    event.value(2, Boolean.class));
            case COMMAND_SOURCE_CLOSED -> target.commandSourceClosed(event.value(0, Boolean.class));
        }
    }

    private void replayBufferPromotion(SemanticCommandSink target, SemanticContentSlice slice,
            ContentPromotion promotion, CapturedBytes payload) {
        try (BorrowedByteWindow source = payload.openWindow()) {
            target.resourceContentPromoted(slice, promotion, source);
        }
    }

    private void replayBufferBorrow(SemanticCommandSink target, SemanticContentSlice slice, long version,
            CapturedBytes payload) {
        try (BorrowedByteWindow source = payload.openWindow()) {
            target.resourceContentBorrowed(slice, source, version);
        }
    }

    private void replayTexturePromotion(SemanticCommandSink target, SemanticTextureRegion region,
            ContentPromotion promotion, CapturedBytes payload) {
        try (BorrowedByteWindow source = payload.openWindow()) {
            target.textureContentPromoted(region, promotion, source);
        }
    }

    private void replayTextureBorrow(SemanticCommandSink target, SemanticTextureRegion region, long version,
            CapturedBytes payload) {
        try (BorrowedByteWindow source = payload.openWindow()) {
            target.textureContentBorrowed(region, source, version);
        }
    }

    public boolean complete() {
        return world.complete() && rejections.isEmpty() && hasCurrentEvent(Kind.SUBMITTED)
                && hasCurrentEvent(Kind.PRESENTED) && drawSemanticsComplete()
                && generation.sequence() == world.sequence()
                && generation.commandIntervalClosed() && generation.submitted() && generation.presented();
    }

    /** The package cannot be complete while any indirect command range lacks a decode proof. */
    private boolean drawSemanticsComplete() {
        if (events instanceof MergedEventList merged) {
            return merged.drawCount() == world.draws().size();
        }
        int drawCount = 0;
        for (Event event : events) {
            switch (event.kind()) {
                case DRAW -> ++drawCount;
                case MULTI_DRAW -> drawCount += event.value(0, SemanticMultiDrawPacket.class).draws().size();
                case INDIRECT_DRAW -> {
                    SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                    if (!packet.decodeComplete()) return false;
                    drawCount += packet.decodedDraws().size();
                }
                default -> { }
            }
        }
        return drawCount == world.draws().size();
    }

    private boolean hasCurrentEvent(Kind kind) {
        if (events instanceof MergedEventList merged) return merged.containsKind(kind);
        return events.stream().anyMatch(event -> event.kind() == kind);
    }

    public long sequence() { return world.sequence(); }
    public int width() { return world.width(); }
    public int height() { return world.height(); }

    private void validate() {
        long expectedOrdinal = 0L;
        for (Event event : baselineEvents) {
            if (event.ordinal() != expectedOrdinal++) {
                throw new IllegalArgumentException("semantic baseline event ordinals are not contiguous");
            }
        }
        long submitEvents;
        if (events instanceof MergedEventList merged) {
            expectedOrdinal = merged.validateOrdinals(expectedOrdinal);
            submitEvents = merged.countKind(Kind.SUBMITTED);
        } else {
            submitEvents = 0L;
            for (Event event : events) {
                if (event.ordinal() != expectedOrdinal++) {
                    throw new IllegalArgumentException("semantic event ordinals are not contiguous");
                }
                if (event.kind() == Kind.SUBMITTED) ++submitEvents;
            }
        }
        if (submitEvents != submissions.size()) {
            throw new IllegalArgumentException("submission event list and transaction list differ");
        }
        if (world.submissions() != submissions.size()) {
            throw new IllegalArgumentException("world submit count differs from semantic transactions");
        }
        for (Map.Entry<SemanticResourceId, SemanticWorldFrame.ResourceFact> entry
                : world.resources().entrySet()) {
            if (!entry.getKey().equals(entry.getValue().id())) {
                throw new IllegalArgumentException("resource identity mismatch");
            }
            if (entry.getValue().contentVersion() < -1L) {
                throw new IllegalArgumentException("resource has an invalid content version");
            }
        }
        ownership.validate();
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("semantic frame package is closed");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        int remaining = references.decrementAndGet();
        if (remaining < 0) {
            references.incrementAndGet();
            throw new IllegalStateException("semantic frame package closed too many times");
        }
        if (remaining != 0 || closed) return;
        closed = true;
        Set<CapturedBytes.PayloadStorage> storages = Collections.newSetFromMap(new IdentityHashMap<>());
        for (CapturedBytes bytes : capturedBytes) {
            bytes.close();
            if (storages.add(bytes.storageRef())) bytes.storageRef().close();
        }
        if (assets instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception failure) {
                throw new IllegalStateException("semantic frame ownership release failed", failure);
            }
        }
    }

    /**
     * Immutable bytes captured while a source callback was still valid.
     *
     * <p>The source window is intentionally reduced to a private heap copy at the callback
     * boundary.  A replay therefore never consults the final mutable asset store to reconstruct
     * an earlier write, and a closed package cannot leak the captured payload back to a backend.</p>
     */
    public static final class CapturedBytes implements AutoCloseable {
        private final PayloadStorage storage;
        private final SemanticContentSlice slice;
        private final SemanticTextureRegion textureRegion;
        private final long eventOrdinal;
        private final Object key;
        private boolean closed;

        private CapturedBytes(PayloadStorage storage, SemanticContentSlice slice, SemanticTextureRegion textureRegion,
                long eventOrdinal, Object key) {
            this.storage = Objects.requireNonNull(storage, "storage");
            this.slice = slice;
            this.textureRegion = textureRegion;
            this.eventOrdinal = eventOrdinal;
            this.key = Objects.requireNonNull(key, "key");
        }

        static CapturedBytes buffer(SemanticContentSlice slice, byte[] bytes, long eventOrdinal, Object key) {
            Objects.requireNonNull(slice, "slice");
            return new CapturedBytes(PayloadStorage.heap(bytes), slice, null, eventOrdinal, key);
        }

        static CapturedBytes buffer(SemanticContentSlice slice, PayloadStorage storage, long eventOrdinal, Object key) {
            Objects.requireNonNull(slice, "slice");
            return new CapturedBytes(storage, slice, null, eventOrdinal, key);
        }

        static CapturedBytes texture(SemanticTextureRegion region, byte[] bytes, long eventOrdinal, Object key) {
            Objects.requireNonNull(region, "region");
            return new CapturedBytes(PayloadStorage.heap(bytes), null, region, eventOrdinal, key);
        }

        private static byte[] copy(BorrowedByteWindow source) {
            Objects.requireNonNull(source, "source");
            byte[] copy = new byte[source.length()];
            source.copyTo(0, copy, 0, copy.length);
            return copy;
        }

        private static boolean matches(BorrowedByteWindow source, byte[] bytes) {
            Objects.requireNonNull(source, "source");
            return source.length() == bytes.length && source.contentEquals(0, bytes, 0, bytes.length);
        }

        public int length() {
            requireOpen();
            return storage.length();
        }

        public BorrowedByteWindow openWindow() {
            requireOpen();
            return BorrowedByteWindow.open(ByteBuffer.wrap(storage.materialize()).asReadOnlyBuffer());
        }

        SemanticContentSlice slice() { return slice; }
        SemanticTextureRegion textureRegion() { return textureRegion; }
        long eventOrdinal() { return eventOrdinal; }
        Object storage() { return storage.identity(); }
        PayloadStorage storageRef() { return storage; }
        Object key() { return key; }

        @Override
        public synchronized void close() {
            closed = true;
        }

        private void requireOpen() {
            if (closed) throw new IllegalStateException("captured semantic bytes are closed");
        }

        /** Shared immutable payload backing. Heap payloads are eager; owned payloads materialize on replay. */
        static final class PayloadStorage implements AutoCloseable {
            private final byte[] bytes;
            private final OwnedSemanticAssets.OwnedView ownedView;
            private final SemanticContentSlice ownedSlice;
            private final List<SemanticContentSlice> ownedRows;
            private final int length;
            private boolean closed;

            private PayloadStorage(byte[] bytes, OwnedSemanticAssets.OwnedView ownedView,
                    SemanticContentSlice ownedSlice, List<SemanticContentSlice> ownedRows, int length) {
                this.bytes = bytes;
                this.ownedView = ownedView;
                this.ownedSlice = ownedSlice;
                this.ownedRows = ownedRows;
                this.length = length;
            }

            static PayloadStorage heap(byte[] bytes) {
                return new PayloadStorage(Objects.requireNonNull(bytes, "bytes"), null, null, null, bytes.length);
            }

            static PayloadStorage owned(OwnedSemanticAssets.OwnedView view, SemanticContentSlice slice) {
                Objects.requireNonNull(view, "view");
                Objects.requireNonNull(slice, "slice");
                return new PayloadStorage(null, view, slice, null, Math.toIntExact(slice.length()));
            }

            static PayloadStorage ownedRows(OwnedSemanticAssets.OwnedView view,
                    List<SemanticContentSlice> rows, int length) {
                Objects.requireNonNull(view, "view");
                rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
                if (length < 0) throw new IllegalArgumentException("negative owned texture payload length");
                long total = 0L;
                for (SemanticContentSlice row : rows) total = Math.addExact(total, row.length());
                if (total != length) throw new IllegalArgumentException("owned texture rows do not cover payload");
                return new PayloadStorage(null, view, null, rows, length);
            }

            int length() { return length; }

            Object identity() { return bytes != null ? bytes : ownedView; }

            byte[] materialize() {
                if (closed) throw new IllegalStateException("semantic payload storage is closed");
                if (bytes != null) return bytes;
                byte[] result = new byte[length];
                if (ownedSlice != null) {
                    ownedView.readKnown(ownedSlice, ByteBuffer.wrap(result));
                } else {
                    int offset = 0;
                    for (SemanticContentSlice row : ownedRows) {
                        ByteBuffer target = ByteBuffer.wrap(result, offset, Math.toIntExact(row.length()));
                        ownedView.readKnown(row, target);
                        offset = Math.addExact(offset, Math.toIntExact(row.length()));
                    }
                }
                return result;
            }

            @Override
            public synchronized void close() {
                if (closed) return;
                closed = true;
                if (ownedView != null) ownedView.close();
            }
        }
    }

    /** Final-state view over base ownership plus immutable callback payloads. */
    private static final class CapturedAssetView implements SemanticAssetView, AutoCloseable {
        private final SemanticAssetView base;
        private final List<PayloadRange> ranges;
        private final boolean closeBase;
        private boolean closed;

        private CapturedAssetView(SemanticAssetView base, List<CapturedBytes> payloads,
                SemanticWorldFrame world, List<Event> baselineEvents, List<Event> events,
                boolean validateLifetimes) {
            this(base, payloads, world, baselineEvents, events, validateLifetimes, true);
        }

        private CapturedAssetView(SemanticAssetView base, List<CapturedBytes> payloads,
                SemanticWorldFrame world, List<Event> baselineEvents, List<Event> events,
                boolean validateLifetimes, boolean closeBase) {
            this.base = Objects.requireNonNull(base, "base");
            this.closeBase = closeBase;
            // Ordinary mode already consumed the same ownership facts synchronously and does not
            // perform lifetime invalidation against historical payloads. Do not materialize the
            // packed event arena merely to build an unused history list; high observation keeps
            // this exact history for its independent payload-lifetime proof.
            List<Event> history;
            if (validateLifetimes) {
                ArrayList<Event> materialized = new ArrayList<>(baselineEvents.size() + events.size());
                materialized.addAll(baselineEvents);
                materialized.addAll(events);
                history = materialized;
            } else {
                history = List.of();
            }
            ArrayList<PayloadRange> expanded = new ArrayList<>();
            for (CapturedBytes payload : payloads) {
                if (validateLifetimes && invalidatedAfter(payload, history)) continue;
                if (payload.slice() != null) {
                    expanded.add(new PayloadRange(payload.slice(), payload, 0L));
                    continue;
                }
                SemanticTextureRegion region = payload.textureRegion();
                SemanticWorldFrame.ResourceFact fact = world.resources().get(region.texture());
                if (fact == null || !(fact.descriptor() instanceof SemanticResourceDescriptor.Texture texture)) {
                    continue;
                }
                int texelBytes = texture.format().byteSize();
                long rowBytes = Math.multiplyExact((long) region.width(), texelBytes);
                int rowStride = Math.multiplyExact(texture.mipWidth(region.mipLevel()), texelBytes);
                long firstRowOffset = Math.addExact(Math.multiplyExact((long) region.y(), rowStride),
                        Math.multiplyExact((long) region.x(), texelBytes));
                long payloadOffset = 0L;
                for (int layer = region.layer(); layer < region.layer() + region.layerCount(); ++layer) {
                    int plane = texture.plane(region.mipLevel(), layer);
                    for (int row = 0; row < region.height(); ++row) {
                        long offset = Math.addExact(firstRowOffset, Math.multiplyExact((long) row, rowStride));
                        expanded.add(new PayloadRange(new SemanticContentSlice(region.texture(), plane, offset, rowBytes),
                                payload, payloadOffset));
                        payloadOffset = Math.addExact(payloadOffset, rowBytes);
                    }
                }
            }
            ranges = List.copyOf(expanded);
        }

        @Override
        public boolean hasKnownContent(SemanticContentSlice source) {
            requireOpen();
            return base.hasKnownContent(source) || payloadsCover(source);
        }

        @Override
        public void readKnown(SemanticContentSlice source, ByteBuffer destination) {
            requireOpen();
            if (base.hasKnownContent(source)) {
                base.readKnown(source, destination);
                return;
            }
            if (!payloadsCover(source)) {
                throw new IllegalStateException("captured content is unknown: " + source);
            }
            if (destination.remaining() < source.length()) {
                throw new IllegalArgumentException("Destination does not have enough remaining bytes");
            }
            long cursor = source.offset();
            long end = Math.addExact(source.offset(), source.length());
            while (cursor < end) {
                PayloadRange range = findRangeAt(source.resource(), source.plane(), cursor);
                if (range == null) {
                    throw new IllegalStateException("captured content has a coverage gap: " + source);
                }
                long rangeEnd = Math.addExact(range.slice.offset(), range.slice.length());
                long chunkEnd = Math.min(end, rangeEnd);
                int chunk = Math.toIntExact(chunkEnd - cursor);
                byte[] bytes = new byte[chunk];
                try (BorrowedByteWindow window = range.payload.openWindow()) {
                    long delta = Math.subtractExact(cursor, range.slice.offset());
                    window.copyTo(Math.toIntExact(Math.addExact(range.payloadOffset, delta)), bytes, 0, chunk);
                }
                destination.put(bytes);
                cursor = chunkEnd;
            }
        }

        @Override
        public int readIntKnown(SemanticContentSlice source, long relativeOffset, ByteOrder order) {
            requireOpen();
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(order, "order");
            if (relativeOffset < 0L || relativeOffset > source.length() - 4L) {
                throw new IllegalArgumentException("Integer read exceeds captured source range");
            }
            if (base.hasKnownContent(source)) return base.readIntKnown(source, relativeOffset, order);
            long absolute = Math.addExact(source.offset(), relativeOffset);
            int first = Byte.toUnsignedInt(payloadByte(source.resource(), source.plane(), absolute));
            int second = Byte.toUnsignedInt(payloadByte(source.resource(), source.plane(), absolute + 1L));
            int third = Byte.toUnsignedInt(payloadByte(source.resource(), source.plane(), absolute + 2L));
            int fourth = Byte.toUnsignedInt(payloadByte(source.resource(), source.plane(), absolute + 3L));
            return order == ByteOrder.BIG_ENDIAN
                    ? (first << 24) | (second << 16) | (third << 8) | fourth
                    : first | (second << 8) | (third << 16) | (fourth << 24);
        }

        private byte payloadByte(SemanticResourceId resource, int plane, long offset) {
            PayloadRange range = findRangeAt(resource, plane, offset);
            if (range == null) throw new IllegalStateException("captured content has a coverage gap");
            long delta = Math.subtractExact(offset, range.slice.offset());
            try (BorrowedByteWindow window = range.payload.openWindow()) {
                return window.get(Math.toIntExact(Math.addExact(range.payloadOffset, delta)));
            }
        }

        @Override
        public long ownedBytes() {
            requireOpen();
            long total = base.ownedBytes();
            Set<Object> uniquePayloads = Collections.newSetFromMap(new IdentityHashMap<>());
            for (PayloadRange range : ranges) {
                if (uniquePayloads.add(range.payload().storage())) {
                    total = Math.addExact(total, range.payload().length());
                }
            }
            return total;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (closeBase && base instanceof AutoCloseable closeable) {
                try { closeable.close(); }
                catch (Exception failure) { throw new IllegalStateException("base semantic view close failed", failure); }
            }
        }

        private PayloadRange findContaining(SemanticContentSlice source) {
            for (int index = ranges.size() - 1; index >= 0; --index) {
                PayloadRange range = ranges.get(index);
                SemanticContentSlice candidate = range.slice;
                if (candidate.resource().equals(source.resource()) && candidate.plane() == source.plane()
                        && candidate.offset() <= source.offset()
                        && source.offset() <= Math.addExact(candidate.offset(), candidate.length())
                        && source.length() <= Math.addExact(candidate.offset(), candidate.length()) - source.offset()) {
                    return range;
                }
            }
            return null;
        }

        /** Checks exact union coverage, allowing a large binding to be tiled by transient writes. */
        private boolean payloadsCover(SemanticContentSlice source) {
            if (source.length() == 0L) return true;
            long cursor = source.offset();
            long end = Math.addExact(source.offset(), source.length());
            while (cursor < end) {
                PayloadRange range = findRangeAt(source.resource(), source.plane(), cursor);
                if (range == null) return false;
                cursor = Math.min(end, Math.addExact(range.slice.offset(), range.slice.length()));
            }
            return true;
        }

        private PayloadRange findRangeAt(SemanticResourceId resource, int plane, long offset) {
            for (int index = ranges.size() - 1; index >= 0; --index) {
                PayloadRange range = ranges.get(index);
                SemanticContentSlice candidate = range.slice;
                if (candidate.resource().equals(resource) && candidate.plane() == plane
                        && candidate.offset() <= offset
                        && offset < Math.addExact(candidate.offset(), candidate.length())) {
                    return range;
                }
            }
            return null;
        }

        private void requireOpen() {
            if (closed) throw new IllegalStateException("captured semantic view is closed");
        }

        private static boolean invalidatedAfter(CapturedBytes payload, List<Event> history) {
            for (Event event : history) {
                if (event.ordinal() <= payload.eventOrdinal()) continue;
                if (payload.slice() != null && invalidatesBuffer(payload.slice(), event)) return true;
                if (payload.textureRegion() != null && invalidatesTexture(payload.textureRegion(), event)) return true;
            }
            return false;
        }

        private static boolean invalidatesBuffer(SemanticContentSlice payload, Event event) {
            return switch (event.kind()) {
                case RESOURCE_CONTENT_PROMOTED, RESOURCE_CONTENT_BORROWED ->
                        overlaps(payload, event.value(0, SemanticContentSlice.class));
                case RESOURCE_COPIED, RESOURCE_CONTENT_COPIED ->
                        overlaps(payload, event.value(1, SemanticContentSlice.class));
                case TEXTURE_TO_BUFFER_COPIED ->
                        overlaps(payload, bufferSlice(event.value(1, SemanticBufferSlice.class)));
                case RESOURCE_EXTERNALLY_MODIFIED, RENDER_TARGET_WRITTEN ->
                        event.value(0, SemanticResourceId.class).equals(payload.resource());
                default -> false;
            };
        }

        private static boolean invalidatesTexture(SemanticTextureRegion payload, Event event) {
            return switch (event.kind()) {
                case TEXTURE_CONTENT_PROMOTED, TEXTURE_CONTENT_BORROWED ->
                        event.value(0, SemanticTextureRegion.class).texture().equals(payload.texture());
                case BUFFER_TO_TEXTURE_COPIED ->
                        event.value(5, SemanticTextureRegion.class).texture().equals(payload.texture());
                case TEXTURE_COPIED ->
                        event.value(1, SemanticTextureRegion.class).texture().equals(payload.texture());
                case RENDER_TARGET_WRITTEN ->
                        event.value(0, SemanticResourceId.class).equals(payload.texture());
                case COLOR_CLEARED, DEPTH_CLEARED ->
                        event.value(0, SemanticTextureRegion.class).texture().equals(payload.texture());
                case COLOR_DEPTH_CLEARED ->
                        event.value(0, SemanticTextureRegion.class).texture().equals(payload.texture())
                                || event.value(5, SemanticTextureRegion.class).texture().equals(payload.texture());
                case RESOURCE_EXTERNALLY_MODIFIED ->
                        event.value(0, SemanticResourceId.class).equals(payload.texture());
                default -> false;
            };
        }

        private static SemanticContentSlice bufferSlice(SemanticBufferSlice slice) {
            return new SemanticContentSlice(slice.buffer(), 0, slice.offset(), slice.length());
        }

        private static boolean overlaps(SemanticContentSlice left, SemanticContentSlice right) {
            if (!left.resource().equals(right.resource()) || left.plane() != right.plane()) return false;
            long leftEnd = Math.addExact(left.offset(), left.length());
            long rightEnd = Math.addExact(right.offset(), right.length());
            return left.offset() < rightEnd && right.offset() < leftEnd;
        }

        private record PayloadRange(SemanticContentSlice slice, CapturedBytes payload, long payloadOffset) {
        }
    }

    /** Immutable event envelope; values are semantic records only and never borrowed windows. */
    public static final class Event {
        private static final int NO_DEFERRED_DRAW = -1;
        private static final Object[] EMPTY_VALUES = new Object[0];
        private final long ordinal;
        private final Kind kind;
        /**
         * The hot event shapes contain at most five values. Keep those values in fields so every
         * binding callback does not allocate a short-lived Object[] before the immutable event is
         * published. Larger command facts retain one private array, which is the bounded fallback
         * for clear/copy records with many scalar fields.
         */
        private final int valueCount;
        private final Object value0;
        private final Object value1;
        private final Object value2;
        private final Object value3;
        private final Object value4;
        private final Object[] overflowValues;
        private volatile List<Object> valuesView;
        private final int deferredDrawIndex;

        public Event(long ordinal, Kind kind, List<Object> values) {
            this(ordinal, kind, Objects.requireNonNull(values, "values").toArray(),
                    NO_DEFERRED_DRAW, false);
        }

        private Event(long ordinal, Kind kind, List<Object> values, int deferredDrawIndex) {
            this(ordinal, kind, Objects.requireNonNull(values, "values").toArray(),
                    deferredDrawIndex, false);
        }

        private Event(long ordinal, Kind kind, Object[] values, int deferredDrawIndex, boolean trusted) {
            if (ordinal < 0L) throw new IllegalArgumentException("event ordinal must be non-negative");
            this.ordinal = ordinal;
            this.kind = Objects.requireNonNull(kind, "kind");
            Object[] checked = Objects.requireNonNull(values, "values");
            this.valueCount = checked.length;
            this.value0 = checked.length > 0 ? checked[0] : null;
            this.value1 = checked.length > 1 ? checked[1] : null;
            this.value2 = checked.length > 2 ? checked[2] : null;
            this.value3 = checked.length > 3 ? checked[3] : null;
            this.value4 = checked.length > 4 ? checked[4] : null;
            this.overflowValues = checked.length > 5 ? (trusted ? checked : checked.clone()) : null;
            if (deferredDrawIndex < NO_DEFERRED_DRAW) {
                throw new IllegalArgumentException("deferred draw index must be non-negative");
            }
            if (deferredDrawIndex != NO_DEFERRED_DRAW && kind != Kind.DRAW) {
                throw new IllegalArgumentException("only draw events may be deferred");
            }
            this.deferredDrawIndex = deferredDrawIndex;
        }

        private Event(long ordinal, Kind kind, int valueCount, Object value0, Object value1,
                Object value2, Object value3, Object value4, int deferredDrawIndex) {
            if (ordinal < 0L) throw new IllegalArgumentException("event ordinal must be non-negative");
            if (valueCount < 0 || valueCount > 5) throw new IllegalArgumentException("invalid inline event arity");
            this.ordinal = ordinal;
            this.kind = Objects.requireNonNull(kind, "kind");
            this.valueCount = valueCount;
            this.value0 = value0;
            this.value1 = value1;
            this.value2 = value2;
            this.value3 = value3;
            this.value4 = value4;
            this.overflowValues = null;
            if (deferredDrawIndex < NO_DEFERRED_DRAW) {
                throw new IllegalArgumentException("deferred draw index must be non-negative");
            }
            if (deferredDrawIndex != NO_DEFERRED_DRAW && kind != Kind.DRAW) {
                throw new IllegalArgumentException("only draw events may be deferred");
            }
            this.deferredDrawIndex = deferredDrawIndex;
        }

        private static Event deferredDraw(long ordinal, int drawIndex) {
            if (drawIndex < 0) throw new IllegalArgumentException("draw index must be non-negative");
            return new Event(ordinal, Kind.DRAW, 0, null, null, null, null, null, drawIndex);
        }

        public long ordinal() { return ordinal; }
        public Kind kind() { return kind; }
        private int valueCount() { return valueCount; }
        private Object valueAtOrNull(int index) { return index < valueCount ? valueAt(index) : null; }
        public List<Object> values() {
            List<Object> view = valuesView;
            if (view == null) {
                view = switch (valueCount) {
                    case 0 -> List.of();
                    case 1 -> List.of(value0);
                    case 2 -> List.of(value0, value1);
                    case 3 -> List.of(value0, value1, value2);
                    case 4 -> List.of(value0, value1, value2, value3);
                    case 5 -> List.of(value0, value1, value2, value3, value4);
                    default -> Collections.unmodifiableList(Arrays.asList(overflowValues));
                };
                valuesView = view;
            }
            return view;
        }
        boolean hasDeferredDraw() { return deferredDrawIndex != NO_DEFERRED_DRAW; }
        int deferredDrawIndex() { return deferredDrawIndex; }
        /** Package-local audit accessors; no backend or mutable builder state is exposed. */
        boolean hasDeferredDrawMarker() { return hasDeferredDraw(); }
        int deferredDrawMarkerIndex() { return deferredDrawIndex(); }

        public <T> T value(int index, Class<T> type) {
            Objects.requireNonNull(type, "type");
            if (hasDeferredDraw() && index == 0 && type == SemanticDrawPacket.class) {
                throw new IllegalStateException("deferred draw must be resolved against its package world");
            }
            return type.cast(valueAt(index));
        }

        private Object valueAt(int index) {
            if (index < 0 || index >= valueCount) throw new IndexOutOfBoundsException(index);
            return switch (index) {
                case 0 -> value0;
                case 1 -> value1;
                case 2 -> value2;
                case 3 -> value3;
                case 4 -> value4;
                default -> overflowValues[index];
            };
        }

        private static Event packed(long ordinal, Kind kind, int valueCount, Object value0, Object value1,
                Object value2, Object value3, Object value4) {
            return new Event(ordinal, kind, valueCount, value0, value1, value2, value3, value4,
                    NO_DEFERRED_DRAW);
        }
    }

    /**
     * Immutable merge of ordinary non-draw events and primitive deferred-draw markers.  The
     * marker arrays are detached at seal time; iteration materializes an Event only for a caller
     * that actually replays or inspects the package.
     */
    private static final class MergedEventList extends java.util.AbstractList<Event> {
        private final List<Event> base;
        private final DrawRunArena drawRuns;
        private final int drawCount;

        private MergedEventList(List<Event> base, DrawRunArena drawRuns, int drawCount) {
            // PackedEventList is detached from the render-thread builder before this object is
            // published. Retaining its primitive storage avoids materializing one Event object
            // for every non-draw callback during ordinary sealing. Other callers still receive
            // the defensive immutable copy expected by the public package boundary.
            this.base = base instanceof PackedEventList packed
                    ? packed.sealReadOnly()
                    : List.copyOf(base);
            if (drawRuns == null || drawRuns.size() < 0 || drawCount < 0) {
                throw new IllegalArgumentException("invalid deferred draw run count");
            }
            this.drawRuns = drawRuns;
            this.drawCount = drawCount;
        }

        @Override public int size() { return base.size() + drawCount; }

        @Override public Event get(int index) {
            if (index < 0 || index >= size()) throw new IndexOutOfBoundsException(index);
            java.util.Iterator<Event> iterator = iterator();
            for (int current = 0; current < index; ++current) iterator.next();
            return iterator.next();
        }

        @Override public java.util.Iterator<Event> iterator() {
            return new java.util.Iterator<>() {
                private int baseIndex;
                private int drawRunIndex;
                private int drawRunOffset;
                private int drawIndex;

                @Override public boolean hasNext() {
                    return baseIndex < base.size() || drawIndex < drawCount;
                }

                @Override public Event next() {
                    if (!hasNext()) throw new java.util.NoSuchElementException();
                    boolean emitDraw = drawIndex < drawCount
                            && (baseIndex >= base.size()
                            || currentDrawOrdinal() < base.get(baseIndex).ordinal());
                    if (emitDraw) {
                        Event result = Event.deferredDraw(currentDrawOrdinal(), drawIndex++);
                        if (++drawRunOffset == drawRuns.countAt(drawRunIndex)) {
                            ++drawRunIndex;
                            drawRunOffset = 0;
                        }
                        return result;
                    }
                    return base.get(baseIndex++);
                }

                private long currentDrawOrdinal() {
            return Math.addExact(drawRuns.ordinalAt(drawRunIndex), drawRunOffset);
                }
            };
        }

        private int drawCount() { return drawCount; }

        private boolean containsKind(Kind kind) {
            if (kind == Kind.DRAW) return drawCount != 0;
            if (base instanceof PackedEventList packed) return packed.containsKind(kind);
            for (Event event : base) if (event.kind() == kind) return true;
            return false;
        }

        private long countKind(Kind kind) {
            if (base instanceof PackedEventList packed) return (kind == Kind.DRAW ? drawCount : 0L)
                    + packed.countKind(kind);
            long count = 0L;
            if (kind == Kind.DRAW) count += drawCount;
            for (Event event : base) if (event.kind() == kind) ++count;
            return count;
        }

        private long validateOrdinals(long expectedOrdinal) {
            if (base instanceof PackedEventList packed) {
                return validatePackedOrdinals(packed, expectedOrdinal);
            }
            int baseIndex = 0;
            int drawIndex = 0;
            int drawRunIndex = 0;
            int drawRunOffset = 0;
            while (baseIndex < base.size() || drawIndex < drawCount) {
                long baseOrdinal = baseIndex < base.size() ? base.get(baseIndex).ordinal() : Long.MAX_VALUE;
                long drawOrdinal = drawIndex < drawCount
                        ? Math.addExact(drawRuns.ordinalAt(drawRunIndex), drawRunOffset) : Long.MAX_VALUE;
                if (drawOrdinal < baseOrdinal) {
                    if (drawOrdinal != expectedOrdinal++) {
                        throw new IllegalArgumentException("semantic event ordinals are not contiguous");
                    }
                    ++drawIndex;
                    if (++drawRunOffset == drawRuns.countAt(drawRunIndex)) {
                        ++drawRunIndex;
                        drawRunOffset = 0;
                    }
                } else {
                    if (baseOrdinal != expectedOrdinal++) {
                        throw new IllegalArgumentException("semantic event ordinals are not contiguous");
                    }
                    ++baseIndex;
                }
            }
            return expectedOrdinal;
        }

        private long validatePackedOrdinals(PackedEventList packed, long expectedOrdinal) {
            int baseIndex = 0;
            int drawIndex = 0;
            int drawRunIndex = 0;
            int drawRunOffset = 0;
            while (baseIndex < packed.size() || drawIndex < drawCount) {
                long baseOrdinal = baseIndex < packed.size() ? packed.ordinalAt(baseIndex) : Long.MAX_VALUE;
                long drawOrdinal = drawIndex < drawCount
                        ? Math.addExact(drawRuns.ordinalAt(drawRunIndex), drawRunOffset) : Long.MAX_VALUE;
                if (drawOrdinal < baseOrdinal) {
                    if (drawOrdinal != expectedOrdinal++) {
                        throw new IllegalArgumentException("semantic event ordinals are not contiguous");
                    }
                    ++drawIndex;
                    if (++drawRunOffset == drawRuns.countAt(drawRunIndex)) {
                        ++drawRunIndex;
                        drawRunOffset = 0;
                    }
                } else {
                    if (baseOrdinal != expectedOrdinal++) {
                        throw new IllegalArgumentException("semantic event ordinals are not contiguous");
                    }
                    ++baseIndex;
                }
            }
            return expectedOrdinal;
        }
    }

    /** Chunked primitive draw-run storage; growing it never copies an earlier run. */
    private static final class DrawRunArena {
        private static final int CHUNK_SHIFT = 10;
        private static final int CHUNK_SIZE = 1 << CHUNK_SHIFT;
        private static final int CHUNK_MASK = CHUNK_SIZE - 1;
        private final ArrayList<long[]> ordinalChunks = new ArrayList<>();
        private final ArrayList<int[]> countChunks = new ArrayList<>();
        private int size;

        private int size() { return size; }

        private long ordinalAt(int index) {
            checkIndex(index);
            return ordinalChunks.get(index >>> CHUNK_SHIFT)[index & CHUNK_MASK];
        }

        private int countAt(int index) {
            checkIndex(index);
            return countChunks.get(index >>> CHUNK_SHIFT)[index & CHUNK_MASK];
        }

        private void incrementLastCount(int delta) {
            if (size == 0) throw new IllegalStateException("draw-run arena has no last run");
            int index = size - 1;
            int[] chunk = countChunks.get(index >>> CHUNK_SHIFT);
            chunk[index & CHUNK_MASK] = Math.addExact(chunk[index & CHUNK_MASK], delta);
        }

        private void append(long ordinal, int count) {
            if (ordinal < 0L || count <= 0) throw new IllegalArgumentException("invalid draw run");
            int chunkIndex = size >>> CHUNK_SHIFT;
            if (chunkIndex == ordinalChunks.size()) {
                ordinalChunks.add(new long[CHUNK_SIZE]);
                countChunks.add(new int[CHUNK_SIZE]);
            }
            int offset = size & CHUNK_MASK;
            ordinalChunks.get(chunkIndex)[offset] = ordinal;
            countChunks.get(chunkIndex)[offset] = count;
            ++size;
        }

        private void checkIndex(int index) {
            if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        }
    }

    /**
     * Render-thread event arena. It stores command facts in primitive ordinal/kind/arity arrays
     * and five object slots instead of allocating an immutable Event envelope for every callback.
     * The arena becomes read-only before publication; callers that need the legacy Event API get
     * a short-lived materialized view from get()/iterator(), while replay and audit remain exact.
     */
    private static final class PackedEventList extends java.util.AbstractList<Event> {
        private static final int INITIAL_CAPACITY = 1024;
        private long[] ordinals = new long[INITIAL_CAPACITY];
        private Kind[] kinds = new Kind[INITIAL_CAPACITY];
        private byte[] arities = new byte[INITIAL_CAPACITY];
        private Object[] value0 = new Object[INITIAL_CAPACITY];
        private Object[] value1 = new Object[INITIAL_CAPACITY];
        private Object[] value2 = new Object[INITIAL_CAPACITY];
        private Object[] value3 = new Object[INITIAL_CAPACITY];
        private Object[] value4 = new Object[INITIAL_CAPACITY];
        private Object[][] overflow;
        private int size;
        private boolean readOnly;

        private PackedEventList sealReadOnly() {
            readOnly = true;
            return this;
        }

        private void append(long ordinal, Kind kind, int valueCount, Object first, Object second,
                Object third, Object fourth, Object fifth, Object[] extra) {
            checkMutable();
            if (ordinal < 0L || valueCount < 0 || valueCount > 255) {
                throw new IllegalArgumentException("invalid packed semantic event");
            }
            ensureCapacity(size + 1);
            int index = size++;
            ordinals[index] = ordinal;
            kinds[index] = Objects.requireNonNull(kind, "kind");
            arities[index] = (byte)valueCount;
            value0[index] = valueCount > 0 ? first : null;
            value1[index] = valueCount > 1 ? second : null;
            value2[index] = valueCount > 2 ? third : null;
            value3[index] = valueCount > 3 ? fourth : null;
            value4[index] = valueCount > 4 ? fifth : null;
            if (valueCount > 5) {
                if (extra == null || extra.length != valueCount - 5) {
                    throw new IllegalArgumentException("packed event overflow arity mismatch");
                }
                if (overflow == null) overflow = new Object[ordinals.length][];
                overflow[index] = extra.clone();
            } else if (overflow != null) {
                overflow[index] = null;
            }
        }

        private void append(Event event) {
            Objects.requireNonNull(event, "event");
            int count = event.valueCount();
            Object[] extra = null;
            if (count > 5) {
                extra = new Object[count - 5];
                for (int index = 5; index < count; ++index) extra[index - 5] = event.valueAt(index);
            }
            append(event.ordinal(), event.kind(), count, event.valueAtOrNull(0), event.valueAtOrNull(1),
                    event.valueAtOrNull(2), event.valueAtOrNull(3), event.valueAtOrNull(4), extra);
        }

        @Override
        public Event get(int index) {
            checkIndex(index);
            int count = Byte.toUnsignedInt(arities[index]);
            if (count <= 5) {
                return Event.packed(ordinals[index], kinds[index], count, value0[index], value1[index],
                        value2[index], value3[index], value4[index]);
            }
            Object[] values = new Object[count];
            values[0] = value0[index];
            values[1] = value1[index];
            values[2] = value2[index];
            values[3] = value3[index];
            values[4] = value4[index];
            for (int value = 5; value < count; ++value) values[value] = overflow[index][value - 5];
            return new Event(ordinals[index], kinds[index], values, Event.NO_DEFERRED_DRAW, true);
        }

        @Override
        public Event set(int index, Event event) {
            checkMutable();
            checkIndex(index);
            Event previous = get(index);
            int count = event.valueCount();
            Object[] extra = null;
            if (count > 5) {
                extra = new Object[count - 5];
                for (int value = 5; value < count; ++value) extra[value - 5] = event.valueAt(value);
            }
            ordinals[index] = event.ordinal();
            kinds[index] = event.kind();
            arities[index] = (byte)count;
            value0[index] = event.valueAtOrNull(0);
            value1[index] = event.valueAtOrNull(1);
            value2[index] = event.valueAtOrNull(2);
            value3[index] = event.valueAtOrNull(3);
            value4[index] = event.valueAtOrNull(4);
            if (overflow != null) overflow[index] = extra;
            else if (extra != null) {
                overflow = new Object[ordinals.length][];
                overflow[index] = extra;
            }
            return previous;
        }

        @Override
        public int size() { return size; }

        @Override
        public void clear() {
            checkMutable();
            Arrays.fill(kinds, 0, size, null);
            Arrays.fill(value0, 0, size, null);
            Arrays.fill(value1, 0, size, null);
            Arrays.fill(value2, 0, size, null);
            Arrays.fill(value3, 0, size, null);
            Arrays.fill(value4, 0, size, null);
            if (overflow != null) Arrays.fill(overflow, 0, size, null);
            size = 0;
        }

        private boolean containsKind(Kind kind) {
            for (int index = 0; index < size; ++index) if (kinds[index] == kind) return true;
            return false;
        }

        private long countKind(Kind kind) {
            long count = 0L;
            for (int index = 0; index < size; ++index) if (kinds[index] == kind) ++count;
            return count;
        }

        private long ordinalAt(int index) { checkIndex(index); return ordinals[index]; }

        private void forEachPacked(PackedConsumer consumer) {
            Objects.requireNonNull(consumer, "consumer");
            PackedEventView view = new PackedEventView(this);
            for (int index = 0; index < size; ++index) consumer.accept(view.at(index));
        }

        private void ensureCapacity(int required) {
            if (required <= ordinals.length) return;
            int capacity = ordinals.length;
            while (capacity < required) {
                int next = capacity << 1;
                if (next <= capacity) { capacity = required; break; }
                capacity = next;
            }
            ordinals = grow(ordinals, capacity);
            kinds = grow(kinds, capacity);
            arities = grow(arities, capacity);
            value0 = grow(value0, capacity);
            value1 = grow(value1, capacity);
            value2 = grow(value2, capacity);
            value3 = grow(value3, capacity);
            value4 = grow(value4, capacity);
            if (overflow != null) overflow = grow(overflow, capacity);
        }

        private static long[] grow(long[] source, int capacity) {
            long[] result = new long[capacity];
            for (int index = 0; index < source.length; ++index) result[index] = source[index];
            return result;
        }

        private static byte[] grow(byte[] source, int capacity) {
            byte[] result = new byte[capacity];
            for (int index = 0; index < source.length; ++index) result[index] = source[index];
            return result;
        }

        private static Kind[] grow(Kind[] source, int capacity) {
            Kind[] result = new Kind[capacity];
            for (int index = 0; index < source.length; ++index) result[index] = source[index];
            return result;
        }

        private static Object[] grow(Object[] source, int capacity) {
            Object[] result = new Object[capacity];
            for (int index = 0; index < source.length; ++index) result[index] = source[index];
            return result;
        }

        private static Object[][] grow(Object[][] source, int capacity) {
            Object[][] result = new Object[capacity][];
            for (int index = 0; index < source.length; ++index) result[index] = source[index];
            return result;
        }

        private void checkMutable() {
            if (readOnly) throw new IllegalStateException("packed event list is sealed");
        }

        private void checkIndex(int index) {
            if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        }
    }

    @FunctionalInterface
    private interface PackedConsumer { void accept(PackedEventView event); }

    private static final class PackedEventView {
        private final PackedEventList owner;
        private int index;
        private PackedEventView(PackedEventList owner) { this.owner = owner; }
        private PackedEventView at(int index) { this.index = index; return this; }
        private Kind kind() { return owner.kinds[index]; }
        private long ordinal() { return owner.ordinals[index]; }
        private int valueCount() { return Byte.toUnsignedInt(owner.arities[index]); }
        private Object value(int value) {
            if (value < 0 || value >= valueCount()) throw new IndexOutOfBoundsException(value);
            return switch (value) {
                case 0 -> owner.value0[index];
                case 1 -> owner.value1[index];
                case 2 -> owner.value2[index];
                case 3 -> owner.value3[index];
                case 4 -> owner.value4[index];
                default -> owner.overflow[index][value - 5];
            };
        }
    }

    /** Lightweight boundary evidence; it never retains source handles or borrowed bytes. */
    public record ExcludedEvent(long observedOrdinal, Kind kind, long fact) {
        public ExcludedEvent {
            if (observedOrdinal < 0L) throw new IllegalArgumentException("excluded event ordinal is negative");
            Objects.requireNonNull(kind, "kind");
        }
    }

    public record Submission(long submitIndex, long commandCount, long eventOrdinal) {
        public Submission {
            if (submitIndex < 0L || commandCount < 0L || eventOrdinal < 0L) {
                throw new IllegalArgumentException("invalid semantic submission");
            }
        }
    }

    public record Rejection(long eventOrdinal, String reason) {
        public Rejection {
            if (eventOrdinal < 0L) throw new IllegalArgumentException("rejection ordinal must be non-negative");
            reason = Objects.requireNonNull(reason, "reason");
            if (reason.isBlank()) throw new IllegalArgumentException("rejection reason must not be blank");
        }
    }

    public record OwnershipProof(List<SemanticContentSlice> requestedSlices, long ownedBytes,
            long frameSequence, long uniqueCapturedPayloads, long capturedPayloadReferences) {
        public OwnershipProof {
            requestedSlices = List.copyOf(Objects.requireNonNull(requestedSlices, "requestedSlices"));
            if (ownedBytes < 0L || frameSequence < 0L || uniqueCapturedPayloads < 0L
                    || capturedPayloadReferences < uniqueCapturedPayloads) {
                throw new IllegalArgumentException("invalid ownership proof");
            }
            requestedSlices.forEach(Objects::requireNonNull);
        }

        private void validate() {
            if (ownedBytes < 0L) throw new IllegalArgumentException("owned byte count is negative");
        }
    }

    /** Aggregate ordered-replay coverage evidence emitted only by high-observation sealing. */
    private record CoverageSummary(long checks, long known, long unknown,
            long requiredBytes, long producedRanges, long invalidatedRanges) {
        private CoverageSummary {
            if (checks < 0L || known < 0L || unknown < 0L || requiredBytes < 0L
                    || producedRanges < 0L || invalidatedRanges < 0L || known + unknown > checks) {
                throw new IllegalArgumentException("invalid replay coverage summary");
            }
        }

        private static CoverageSummary disabled() {
            return new CoverageSummary(0L, 0L, 0L, 0L, 0L, 0L);
        }
    }

    public enum Kind {
        RESOURCE_REGISTERED,
        RESOURCE_CONTENT_OBSERVED,
        RESOURCE_CONTENT_PROMOTED,
        RESOURCE_CONTENT_BORROWED,
        TEXTURE_CONTENT_OBSERVED,
        TEXTURE_CONTENT_PROMOTED,
        TEXTURE_CONTENT_BORROWED,
        RESOURCE_COPIED,
        RESOURCE_CONTENT_COPIED,
        RESOURCE_EXTERNALLY_MODIFIED,
        COLOR_CLEARED,
        COLOR_DEPTH_CLEARED,
        DEPTH_CLEARED,
        BUFFER_TO_TEXTURE_COPIED,
        TEXTURE_TO_BUFFER_COPIED,
        TEXTURE_COPIED,
        RESOURCE_CLOSED,
        RESOURCE_RELEASED_AFTER_SUBMISSION,
        TRANSIENT_SLICE_OBSERVED,
        RENDER_PASS_STARTED,
        RENDER_TARGET_WRITTEN,
        PIPELINE_BOUND,
        VERTEX_BUFFER_BOUND,
        VERTEX_BUFFER_UNBOUND,
        INDEX_BUFFER_BOUND,
        INDEX_BUFFER_UNBOUND,
        UNIFORM_BOUND,
        DYNAMIC_UNIFORM_BOUND,
        TEXTURE_BOUND,
        TEXTURE_UNBOUND,
        SCISSOR_CHANGED,
        DRAW,
        MULTI_DRAW,
        INDIRECT_DRAW,
        RENDER_PASS_ENDED,
        PRESENTED,
        SUBMITTED,
        TIMESTAMP_WRITTEN,
        FENCE_AWAITED,
        COMMAND_SOURCE_CLOSED
    }

    /** Builder is render-thread confined and can be sealed exactly once per world interval. */
    public static final class Builder implements SemanticCommandSink {
        private static final int MAXIMUM_PENDING_EVENTS = 4_000_000;
        private static final boolean HIGH_OBSERVATION =
                Boolean.getBoolean("mcvulkanrt.semantic.audit");
        /** Exact replay coverage is reserved for the explicit high-observation integrity run. */
        /* Strict proof is an asynchronous consumer of the already-published package.  Keeping
         * it out of seal() is what makes high observation a verifier of production mode instead
         * of a second, slower production pipeline. */
        private static final boolean FULL_SEMANTIC_VALIDATION = false;
        private static final Logger OBSERVATION_LOGGER =
                LoggerFactory.getLogger("MCVulkanRT/G2Trace");
        private static final int MAXIMUM_RENDER_TARGET_CHECKPOINTS = 4096;
        private PackedEventList pendingEvents = new PackedEventList();
        private final List<CapturedBytes> pendingCapturedBytes = new ArrayList<>();
        private List<Event> baselineEvents = List.of();
        private PackedEventList events = new PackedEventList();
        /** Ordinary draw markers are stored as contiguous primitive runs, not one row per draw. */
        private DrawRunArena deferredDrawRuns = new DrawRunArena();
        private final List<Submission> submissions = new ArrayList<>();
        private final List<Rejection> rejections = new ArrayList<>();
        private static final int MAXIMUM_EXCLUDED_EVENT_SAMPLES = 256;
        private final List<ExcludedEvent> excludedEvents = new ArrayList<>();
        private final List<CapturedBytes> capturedBytes = new ArrayList<>();
        /** One heap copy per exact semantic range/version; event references remain independent. */
        private final Map<Object, CapturedBytes.PayloadStorage> payloadCache = new java.util.HashMap<>();
        /** Source ownership used to pin ordinary-mode payloads without a second heap copy. */
        private OwnedSemanticAssets sourceAssets;
        /** Generation-owned provenance; it survives source close and seal detachment. */
        private SemanticGeneration generation = new SemanticGeneration();
        private String generationFailure;
        /**
         * Content proofs which survive a sealed package boundary.  These are semantic range
         * facts only; they never smuggle a backend handle, event, or borrowed byte window into
         * the next frame.  The bound is deliberate because a renderer can create transient
         * attachments faster than a consumer can drain packages.
         */
        private final Map<CheckpointKey, RenderTargetCheckpoint> renderTargetCheckpoints =
                new java.util.HashMap<>();
        private final long[] eventCounts = new long[Kind.values().length];
        private SemanticEventSequenceRecorder independentAudit;
        private CoverageSummary coverageSummary = CoverageSummary.disabled();
        private long ordinal;
        private long observedOrdinal;
        private long excludedEventCount;
        /** Number of ordinary-mode draw markers resolved against the sealed world draw list. */
        private int deferredDrawCount;
        private long sequence = -1L;
        private boolean active;
        private boolean sealed;
        /** Seal owns the current event arena; concurrent post-submit facts roll to next baseline. */
        private volatile boolean sealing;
        /**
         * The package is sealed, but the ordered FRAME_SEALED control slot has not reached the
         * ingress worker yet. Terminal callbacks in this short interval must still use the
         * closed-world filter and never become the next frame's baseline.
         */
        private boolean awaitingSealBoundary;
        /** True only when an ingress FRAME_SEALING control slot established the barrier. */
        private boolean orderedSealPending;
        /**
         * World rendering ends before the native encoder submits.  Once this flag is set,
         * render-pass and draw events from hand/UI work are outside this package; terminal
         * resource retirement, presentation and submit evidence may still arrive before seal.
         */
        private boolean commandIntervalClosed;

        /** Attaches the sole capture ownership store before any frame is begun. */
        public void attachSourceAssets(OwnedSemanticAssets assets) {
            if (active) throw new IllegalStateException("cannot replace source assets during capture");
            this.sourceAssets = Objects.requireNonNull(assets, "assets");
        }

        public void begin(long frameSequence) {
            if (frameSequence < 0L) throw new IllegalArgumentException("frame sequence must be non-negative");
            if (active) throw new IllegalStateException("semantic package builder is already active");
            if (awaitingSealBoundary) {
                throw new IllegalStateException("semantic package seal boundary has not been consumed");
            }
            sequence = frameSequence;
            generation.begin(frameSequence);
            if (generationFailure != null) reject(generationFailure);
            List<Event> pendingHistory = List.copyOf(pendingEvents);
            baselineEvents = checkpointBaseline(pendingHistory);
            pendingEvents = new PackedEventList();
            if (HIGH_OBSERVATION) {
                OBSERVATION_LOGGER.info("semantic audit builder baseline sequence={} pendingEvents={} baselineEvents={} kinds={}",
                        frameSequence, pendingHistory.size(), baselineEvents.size(), kindSummary(baselineEvents));
                OBSERVATION_LOGGER.info("semantic audit builder pending projection sequence={} kinds={}",
                        frameSequence, kindSummary(pendingHistory));
            }
            // The independent recorder retains the physical callback sequence, but applies the
            // same checkpoint projection when it is compared at seal.  This keeps the audit
            // independent without asking it to retain backend objects or payload bytes.
            // The independent audit keeps only the bounded checkpoint kinds from the pending
            // history. Passing the projected baseline count avoids coupling it to discarded
            // terminal events and lets the recorder roll its storage after every sealed frame.
            if (independentAudit != null) independentAudit.beginFrame(baselineEvents.size());
            ordinal = baselineEvents.size();
            observedOrdinal = ordinal;
            events = new PackedEventList();
            deferredDrawRuns = new DrawRunArena();
            submissions.clear();
            rejections.clear();
            excludedEvents.clear();
            excludedEventCount = 0L;
            capturedBytes.clear();
            capturedBytes.addAll(payloadsOf(baselineEvents));
            pendingCapturedBytes.clear();
            payloadCache.clear();
            coverageSummary = CoverageSummary.disabled();
            for (CapturedBytes payload : capturedBytes) {
                payloadCache.putIfAbsent(payload.key(), payload.storageRef());
            }
            commandIntervalClosed = false;
            deferredDrawCount = 0;
            if (HIGH_OBSERVATION) java.util.Arrays.fill(eventCounts, 0L);
            active = true;
            sealed = false;
            sealing = false;
            if (HIGH_OBSERVATION) {
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN frame begin sequence={} baselineEvents={} pendingHistory={}",
                        sequence, baselineEvents.size(), pendingHistory.size());
            }
        }

        public void reject(String reason) {
            if (!active) return;
            Rejection rejection = new Rejection(ordinal, reason);
            rejections.add(rejection);
            if (HIGH_OBSERVATION && shouldSample(rejections.size())) {
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN rejection sequence={} ordinal={} index={} reason={}",
                        sequence, ordinal, rejections.size(), reason);
            }
        }

        @Override
        public void captureRejected(String reason) {
            reject(Objects.requireNonNull(reason, "reason"));
        }

        public SemanticFramePackage seal(SemanticWorldFrame world,
                OwnedSemanticAssets sourceAssets) {
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(sourceAssets, "sourceAssets");
            if (!active || sequence != world.sequence()) {
                throw new IllegalStateException("semantic package builder is not active for this frame");
            }
            sealing = true;
            List<SemanticContentSlice> requested;
            // Both modes use the same ordered ownership proof at the immutable package boundary.
            // This is off the Render thread and therefore does not turn high-frequency callbacks
            // into a replay reducer, while it still recognizes clear/copy/render-target facts as
            // produced content. High observation adds an independent replay after publication;
            // it must not receive a different requested-slice set from ordinary production.
            CapturedAssetView coverageAssets = new CapturedAssetView(sourceAssets, capturedBytes, world,
                    baselineEvents, events, false, false);
            try {
                requested = requestedSlices(world, sourceAssets, coverageAssets);
            } catch (RuntimeException failure) {
                // A stale baseline or terminal attachment must reject this immutable package,
                // never escape through the render thread and crash the host. The event history is
                // retained for diagnosis, while the explicit rejection keeps complete() false.
                reject("PACKAGE_SEAL_FAILED: " + failure.getMessage());
                requested = List.of();
            } finally {
                coverageAssets.close();
            }
            ArrayList<SemanticContentSlice> baseRequested = new ArrayList<>(requested.size());
            for (SemanticContentSlice slice : requested) {
                // Closed handles are expected after submit. Probe the ownership
                // table directly so this ordinary path never allocates an
                // exception or formats a slice just to learn that fact.
                boolean known = sourceAssets.hasKnownContentIfRetained(slice);
                if (HIGH_OBSERVATION && slice.length() <= 64L) {
                    OBSERVATION_LOGGER.info("SEMANTIC_CHAIN base ownership source={} offset={} length={} known={}",
                            slice.resource().value(), slice.offset(), slice.length(), known);
                }
                if (known) {
                    baseRequested.add(slice);
                }
            }
            // Topology and shader ABI are preserved as immutable facts in the package. A backend
            // may reject an unsupported executable representation, but capture must not turn a
            // valid source command into a capture rejection merely because one backend lacks it.
            SemanticAssetView base = sourceAssets.ownedViewFor(baseRequested);
            SemanticAssetView owned = new CapturedAssetView(base, capturedBytes, world,
                    baselineEvents, events, FULL_SEMANTIC_VALIDATION);
            Set<SemanticContentSlice> sourceOwned = new HashSet<>(baseRequested);
            ArrayList<SemanticContentSlice> ownedRequested = new ArrayList<>(requested.size());
            for (SemanticContentSlice slice : requested) {
                try {
                    // The source-store check above already established these exact ranges. Avoid
                    // reopening the bounded frame view for every repeated draw range; only payload
                    // overlays that were not present in the source store need a second lookup.
                    if (sourceOwned.contains(slice) || owned.hasKnownContent(slice)) ownedRequested.add(slice);
                    else reject("UNOWNED_CONTENT: " + slice);
                } catch (RuntimeException failure) {
                    reject("PAYLOAD_COVERAGE_FAILED: " + failure.getMessage());
                }
            }
            if (!commandIntervalClosed) {
                reject("COMMAND_INTERVAL_NOT_CLOSED");
            }
            if (!world.complete() && world.rejection() != null) reject(world.rejection());
            if (!world.view().environment().available()) {
                reject("ENVIRONMENT_FACTS_UNAVAILABLE");
            }
            if (!events.containsKind(Kind.SUBMITTED)) {
                reject("MISSING_TERMINAL_SUBMIT");
            }
            if (!events.containsKind(Kind.PRESENTED)) {
                reject("MISSING_PRESENTATION");
            }
            // Publish the same immutable deferred-draw view in both modes. Ordinary mode uses it
            // for low-allocation replay; high observation uses the exact same view to compare the
            // worker-owned world facts and the independent callback recorder.
            List<Event> packagedEvents = new MergedEventList(events, deferredDrawRuns, deferredDrawCount);
            if (independentAudit != null) {
                try {
                    SemanticFrameAudit.verifyEventSequence(baselineEvents, packagedEvents,
                            independentAudit.currentFrameEvents());
                    SemanticFrameAudit.verifyEventFacts(baselineEvents, packagedEvents, world,
                            independentAudit.currentFrameFacts());
                } catch (RuntimeException mismatch) {
                    reject("G1_G2_EVENT_SEQUENCE_MISMATCH: " + mismatch.getMessage());
                }
            }
            Set<Object> uniquePayloads = Collections.newSetFromMap(new IdentityHashMap<>());
            for (CapturedBytes payload : capturedBytes) uniquePayloads.add(payload.storage());
            OwnershipProof proof = new OwnershipProof(ownedRequested, owned.ownedBytes(), world.sequence(),
                    uniquePayloads.size(), capturedBytes.size());
            // Draw cardinality, indirect decode completeness, and the world/package boundary
            // are production invariants.  They run for both modes on the seal worker; high
            // observation only adds the expensive independent replay/oracle comparison after
            // publication.  This keeps normal mode fast without allowing a structurally hollow
            // package to pass as a valid semantic input.
            validateMandatoryDrawFacts(world);
            if (FULL_SEMANTIC_VALIDATION) validateDrawEvents(world, true);
            Map<CheckpointKey, RenderTargetCheckpoint> nextCheckpoints =
                    new java.util.HashMap<>(renderTargetCheckpoints);
            try {
                DescriptorLookup checkpointDescriptors = descriptorLookup(sourceAssets);
                boolean retainWrites = world.complete() && rejections.isEmpty();
                // Startup/loader work (notably atlas sprite blits) is projected into the
                // immutable baseline before the world interval begins.  Its checkpoint is
                // independent of unrelated world-frame rejection; coupling both intervals
                // made a valid baseline write disappear whenever a later draw was rejected.
                // This publication is mandatory in normal mode too; high observation only
                // adds the post-publication oracle and never changes the package's state.
                applyCheckpointEvents(nextCheckpoints, baselineEvents, checkpointDescriptors, true);
                applyCheckpointEvents(nextCheckpoints, events, checkpointDescriptors, retainWrites);
                if (nextCheckpoints.size() > MAXIMUM_RENDER_TARGET_CHECKPOINTS) {
                    throw new IllegalStateException("render-target checkpoint capacity exceeded: "
                            + nextCheckpoints.size());
                }
            } catch (RuntimeException failure) {
                // A package that cannot establish new attachment facts must not publish them.
                // We still invalidate old proofs touched by this interval, so an incomplete
                // package cannot make a later frame read stale render-target content as valid.
                reject("RENDER_TARGET_CHECKPOINT_FAILED: " + failure.getMessage());
                nextCheckpoints = new java.util.HashMap<>(renderTargetCheckpoints);
                try {
                    DescriptorLookup checkpointDescriptors = descriptorLookup(sourceAssets);
                    applyCheckpointEvents(nextCheckpoints, baselineEvents, checkpointDescriptors, false);
                    applyCheckpointEvents(nextCheckpoints, events, checkpointDescriptors, false);
                } catch (RuntimeException unableToLocateAffectedRange) {
                    // Without an exact descriptor, the only sound bounded fallback is to drop
                    // every prior attachment proof.  Keeping an unknown proof would be worse
                    // than forcing the next frame to re-establish ownership.
                    nextCheckpoints.clear();
                }
            }
            if (independentAudit != null) {
                try {
                    SemanticFrameAudit.verifyExcludedEvents(excludedEvents,
                            excludedEventCount, independentAudit.currentExcludedEvents(),
                            independentAudit.currentExcludedEventCount());
                } catch (RuntimeException mismatch) {
                    reject("G1_G2_EXCLUDED_EVENT_MISMATCH: " + mismatch.getMessage());
                }
            }
            events.sealReadOnly();
            SemanticFramePackage result = new SemanticFramePackage(world, baselineEvents, packagedEvents, submissions, rejections,
                    excludedEvents, excludedEventCount, owned, capturedBytes, proof, generation.snapshot());
            renderTargetCheckpoints.clear();
            renderTargetCheckpoints.putAll(nextCheckpoints);
            if (HIGH_OBSERVATION) {
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN frame seal sequence={} complete={} worldComplete={} events={} baselineEvents={} "
                                + "submissions={} presents={} rejections={} requestedSlices={} ownedBytes={} "
                                + "uniquePayloads={} payloadRefs={} commandIntervalClosed={}",
                        sequence, result.complete(), world.complete(), events.size(), baselineEvents.size(),
                        submissions.size(), count(Kind.PRESENTED), rejections.size(), ownedRequested.size(),
                        proof.ownedBytes(), proof.uniqueCapturedPayloads(), proof.capturedPayloadReferences(),
                        commandIntervalClosed);
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN excluded events sequence={} count={} samples={}",
                        sequence, excludedEventCount, excludedEvents.size());
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN coverage sequence={} checks={} known={} unknown={} "
                                + "requiredBytes={} producedRanges={} invalidatedRanges={} validation=ordered-replay",
                        sequence, coverageSummary.checks(), coverageSummary.known(), coverageSummary.unknown(),
                        coverageSummary.requiredBytes(), coverageSummary.producedRanges(),
                        coverageSummary.invalidatedRanges());
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN render-target checkpoints sequence={} count={} complete={}",
                        sequence, renderTargetCheckpoints.size(), result.complete());
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN event counts sequence={} counts={}", sequence, eventCountsSummary());
            }
            payloadCache.clear();
            active = false;
            sealed = true;
            sealing = false;
            awaitingSealBoundary = orderedSealPending;
            orderedSealPending = false;
            ordinal = 0L;
            observedOrdinal = 0L;
            excludedEventCount = 0L;
            return result;
        }

        /** Publishes the sealing ownership before the asynchronous seal task is scheduled. */
        public void beginSeal() {
            if (!active || sealed) throw new IllegalStateException("semantic package builder is not active");
            sealing = true;
            orderedSealPending = true;
            if (HIGH_OBSERVATION) {
                OBSERVATION_LOGGER.info("semantic audit builder seal boundary events={} pendingEvents={} "
                                + "commandIntervalClosed={} ordinal={}",
                        events.size(), pendingEvents.size(), commandIntervalClosed, ordinal);
            }
        }

        /** Opens the pending-history arena after the ordered FRAME_SEALED control slot. */
        public void finishSealBoundary() {
            if (!awaitingSealBoundary) return;
            awaitingSealBoundary = false;
            orderedSealPending = false;
            commandIntervalClosed = false;
            if (HIGH_OBSERVATION) {
                OBSERVATION_LOGGER.info("semantic audit builder frame boundary opened sequence={} pendingEvents={}",
                        sequence, pendingEvents.size());
            }
        }

        /**
         * Detaches the completed frame after the ordered FRAME_SEALING barrier.
         *
         * <p>The ingress worker must keep accepting the next world frame while the expensive
         * immutable package seal runs.  Reusing this mutable builder for both generations used to
         * force the coordinator to close admission until seal completed.  The detached builder
         * owns the old event arena and payload references; this instance is reset to an empty
         * boundary state and is the only builder the ingress will touch from now on.</p>
         */
        public Builder detachForSeal() {
            if (!active || !sealing || sealed) {
                throw new IllegalStateException("semantic package builder is not sealing an active frame");
            }
            Builder detached = new Builder();
            detached.sourceAssets = sourceAssets;
            detached.pendingEvents = pendingEvents;
            detached.baselineEvents = baselineEvents;
            detached.events = events;
            detached.deferredDrawRuns = deferredDrawRuns;
            detached.submissions.addAll(submissions);
            detached.rejections.addAll(rejections);
            detached.excludedEvents.addAll(excludedEvents);
            detached.capturedBytes.addAll(capturedBytes);
            detached.pendingCapturedBytes.addAll(pendingCapturedBytes);
            detached.payloadCache.putAll(payloadCache);
            detached.generation = generation.detachedCopy();
            detached.generationFailure = generationFailure;
            detached.renderTargetCheckpoints.putAll(renderTargetCheckpoints);
            detached.coverageSummary = coverageSummary;
            detached.ordinal = ordinal;
            detached.observedOrdinal = observedOrdinal;
            detached.excludedEventCount = excludedEventCount;
            detached.deferredDrawCount = deferredDrawCount;
            detached.sequence = sequence;
            detached.active = true;
            detached.sealed = false;
            detached.sealing = true;
            detached.awaitingSealBoundary = false;
            detached.orderedSealPending = orderedSealPending;
            detached.commandIntervalClosed = commandIntervalClosed;

            // Reset only the mutable frame state.  The checkpoint map is deliberately kept
            // as the next frame's cross-frame baseline; the detached copy above is isolated.
            pendingEvents = new PackedEventList();
            baselineEvents = List.of();
            events = new PackedEventList();
            deferredDrawRuns = new DrawRunArena();
            submissions.clear();
            rejections.clear();
            excludedEvents.clear();
            capturedBytes.clear();
            pendingCapturedBytes.clear();
            payloadCache.clear();
            // Descriptor provenance belongs to the live generation ledger and must survive the
            // detach. Clearing it here was the source of post-close checkpoint type loss.
            coverageSummary = CoverageSummary.disabled();
            ordinal = 0L;
            observedOrdinal = 0L;
            excludedEventCount = 0L;
            deferredDrawCount = 0;
            sequence = -1L;
            active = false;
            sealed = false;
            sealing = false;
            awaitingSealBoundary = true;
            orderedSealPending = true;
            commandIntervalClosed = false;
            return detached;
        }

        /**
         * Closes the world command interval without sealing the package.  The native command
         * encoder submits later, so terminal events must remain admissible while subsequent
         * hand/UI render commands must not contaminate this world package.
         */
        public void closeCommandInterval() {
            if (!active) return;
            commandIntervalClosed = true;
            generation.commandIntervalClosed();
            if (independentAudit != null) independentAudit.closeCommandInterval();
            if (HIGH_OBSERVATION) {
                OBSERVATION_LOGGER.info("SEMANTIC_CHAIN command interval closed sequence={} events={} draws={} indirectDraws={}",
                        sequence, events.size(), count(Kind.DRAW), count(Kind.INDIRECT_DRAW));
            }
        }

        /** Returns whether this builder can seal the specified interval exactly once. */
        public boolean activeFor(long frameSequence) {
            return active && sequence == frameSequence && !sealed;
        }

        /**
         * Aborts a failed seal without leaving the builder active for a later frame. A seal can
         * fail after payload promotion or checkpoint validation; retaining those temporary views
         * would pin source pages and make the next frame either mix history or fail permanently.
         * The builder is deliberately reset to an empty, fail-closed baseline.
         */
        public void abort() {
            if (!active) return;
            java.util.Set<CapturedBytes.PayloadStorage> storages =
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (CapturedBytes payload : capturedBytes) {
                payload.close();
                if (storages.add(payload.storageRef())) payload.storageRef().close();
            }
            for (CapturedBytes payload : pendingCapturedBytes) {
                payload.close();
                if (storages.add(payload.storageRef())) payload.storageRef().close();
            }
            capturedBytes.clear();
            pendingCapturedBytes.clear();
            payloadCache.clear();
            // Seal validation can fail after the current event arena has been made read-only.
            // Reset by replacement instead of calling clear(), because clearing a sealed arena
            // masks the original fail-closed reason with a second exception on the seal worker.
            pendingEvents = new PackedEventList();
            events = new PackedEventList();
            baselineEvents = List.of();
            submissions.clear();
            rejections.clear();
            excludedEvents.clear();
            renderTargetCheckpoints.clear();
            active = false;
            sealed = true;
            sealing = false;
            awaitingSealBoundary = false;
            orderedSealPending = false;
            commandIntervalClosed = false;
            deferredDrawCount = 0;
            deferredDrawRuns = new DrawRunArena();
            sequence = -1L;
        }

        /** Enables the independent event recorder before the first command is observed. */
        public void attachIndependentAudit(SemanticEventSequenceRecorder audit) {
            Objects.requireNonNull(audit, "audit");
            if (active) throw new IllegalStateException("cannot attach audit during a semantic frame");
            if (independentAudit != null && independentAudit != audit) {
                throw new IllegalStateException("semantic package already has an independent audit");
            }
            independentAudit = audit;
        }

        private void validateDrawEvents(SemanticWorldFrame world, boolean compareFacts) {
            int drawIndex = 0;
            List<Event> validationEvents = new MergedEventList(events, deferredDrawRuns, deferredDrawCount);
            for (Event event : validationEvents) {
                if (event.kind() == Kind.DRAW) {
                    if (drawIndex >= world.draws().size()) {
                        reject("DRAW_EVENT_COUNT_EXCEEDS_WORLD_SNAPSHOT index=" + drawIndex);
                        continue;
                    }
                    SemanticDrawPacket packet = event.hasDeferredDraw()
                            ? SemanticDrawPacket.fromWorldDraw(world.draws().get(event.deferredDrawIndex()))
                            : event.value(0, SemanticDrawPacket.class);
                    if (compareFacts && !packetMatches(packet, world.draws().get(drawIndex))) {
                        reject("DRAW_EVENT_SNAPSHOT_MISMATCH draw=" + drawIndex);
                    }
                    ++drawIndex;
                } else if (event.kind() == Kind.MULTI_DRAW) {
                    SemanticMultiDrawPacket packet = event.value(0, SemanticMultiDrawPacket.class);
                    for (SemanticDrawPacket child : packet.draws()) {
                        if (drawIndex >= world.draws().size()
                                || compareFacts && !packetMatches(child, world.draws().get(drawIndex))) {
                            reject("MULTI_DRAW_SNAPSHOT_MISMATCH draw=" + drawIndex);
                        }
                        ++drawIndex;
                    }
                } else if (event.kind() == Kind.INDIRECT_DRAW) {
                    SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                    if (!packet.decodeComplete()) reject("INDIRECT_DRAW_BYTES_NOT_DECODED drawCount=" + packet.drawCount());
                    for (SemanticDrawPacket decoded : packet.decodedDraws()) {
                        if (drawIndex >= world.draws().size()
                                || compareFacts && !packetMatches(decoded, world.draws().get(drawIndex))) {
                            reject("INDIRECT_DRAW_SNAPSHOT_MISMATCH draw=" + drawIndex);
                        }
                        ++drawIndex;
                    }
                }
            }
            if (drawIndex != world.draws().size()) {
                reject("DRAW_EVENT_COUNT_DIFFERS_FROM_WORLD_SNAPSHOT events=" + drawIndex
                        + " world=" + world.draws().size());
            }
        }

        private void validateMandatoryDrawFacts(SemanticWorldFrame world) {
            long observedDraws = deferredDrawCount;
            for (Event event : events) {
                switch (event.kind()) {
                    case DRAW -> observedDraws++;
                    case MULTI_DRAW -> observedDraws += event.value(0, SemanticMultiDrawPacket.class).draws().size();
                    case INDIRECT_DRAW -> {
                        SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                        if (!packet.decodeComplete()) {
                            reject("INDIRECT_DRAW_BYTES_NOT_DECODED drawCount=" + packet.drawCount());
                        }
                        if (packet.decodedDraws().size() != packet.drawCount()) {
                            reject("INDIRECT_DRAW_DECODE_COUNT_MISMATCH decoded="
                                    + packet.decodedDraws().size() + " drawCount=" + packet.drawCount());
                        }
                        observedDraws += packet.decodedDraws().size();
                    }
                    default -> { }
                }
            }
            if (observedDraws != world.draws().size()) {
                reject("DRAW_EVENT_COUNT_DIFFERS_FROM_WORLD_SNAPSHOT events=" + observedDraws
                        + " world=" + world.draws().size());
            }
        }

        private static boolean packetMatches(SemanticDrawPacket packet, SemanticWorldFrame.Draw draw) {
            if (packet.baseVertex() != draw.baseVertex() || packet.firstElement() != draw.firstElement()
                    || packet.elementCount() != draw.elementCount() || packet.instanceCount() != draw.instanceCount()
                    || packet.firstInstance() != draw.firstInstance() || packet.indexed() != draw.indexed()
                    || packet.indexEncoding() != draw.indexEncoding() || !packet.pipeline().equals(draw.pipeline())) {
                return false;
            }
            if (packet.vertexBindings().size() != draw.vertexBuffers().size()
                    || packet.uniforms().size() != draw.uniforms().size()
                    || packet.textures().size() != draw.textures().size()) return false;
            for (int index = 0; index < packet.vertexBindings().size(); ++index) {
                SemanticDrawPacket.VertexBinding actual = packet.vertexBindings().get(index);
                SemanticWorldFrame.BufferBinding expected = draw.vertexBuffers().get(index);
                if (actual.slot() != expected.slot() || !actual.resource().equals(expected.resource())
                        || actual.offset() != expected.offset() || actual.length() != expected.length()) return false;
            }
            for (int index = 0; index < packet.uniforms().size(); ++index) {
                SemanticDrawPacket.UniformBinding actual = packet.uniforms().get(index);
                SemanticWorldFrame.UniformBinding expected = draw.uniforms().get(index);
                if (!actual.name().equals(expected.name()) || !actual.resource().equals(expected.resource())
                        || actual.offset() != expected.offset() || actual.length() != expected.length()
                        || actual.dynamic() != expected.dynamic() || actual.arrayElement() != expected.arrayElement()) return false;
            }
            for (int index = 0; index < packet.textures().size(); ++index) {
                SemanticDrawPacket.TextureBinding actual = packet.textures().get(index);
                SemanticWorldFrame.TextureBinding expected = draw.textures().get(index);
                if (!actual.name().equals(expected.name()) || !actual.textureView().equals(expected.textureView())
                        || !actual.sampler().equals(expected.sampler())
                        || actual.arrayElement() != expected.arrayElement()) return false;
            }
            SemanticDrawPacket.ScissorState scissor = packet.scissor();
            return scissor.enabled() == draw.scissorEnabled() && scissor.x() == draw.scissorX()
                    && scissor.y() == draw.scissorY() && scissor.width() == draw.scissorWidth()
                    && scissor.height() == draw.scissorHeight();
        }

        private List<SemanticContentSlice> requestedSlices(SemanticWorldFrame world,
                OwnedSemanticAssets sourceAssets, SemanticAssetView readableAssets) {
            DeduplicatingSliceList result = new DeduplicatingSliceList();
            DescriptorLookup descriptors = descriptorLookup(sourceAssets);
            ReplayCoverage coverage = new ReplayCoverage(readableAssets, renderTargetCheckpoints.values());
            // Replay is an ordered data-flow, not a set of final resource snapshots. A clear or
            // a known copy establishes content for later LOAD/read events; an unknown source is
            // still reported at the exact first read. This prevents a complete render-target
            // clear from being misclassified as missing CPU bytes while remaining fail-closed for
            // genuinely unknown initial content.
            try {
                analyzeEvents(baselineEvents, descriptors, coverage, result);
                analyzeEvents(events, descriptors, coverage, result);
                for (SemanticWorldFrame.Draw draw : world.draws()) {
                    requireWorldDraw(draw, descriptors, coverage, result);
                }
            } finally {
                coverageSummary = coverage.summary();
            }
            return List.copyOf(result);
        }

        private void analyzeEvents(List<Event> source, DescriptorLookup descriptors,
                ReplayCoverage coverage, List<SemanticContentSlice> required) {
            for (Event event : source) {
                switch (event.kind()) {
                    case RESOURCE_CONTENT_PROMOTED, RESOURCE_CONTENT_BORROWED ->
                            coverage.add(event.value(0, SemanticContentSlice.class));
                    case TEXTURE_CONTENT_PROMOTED, TEXTURE_CONTENT_BORROWED ->
                            coverage.addTexture(event.value(0, SemanticTextureRegion.class), descriptors);
                    case RESOURCE_COPIED -> {
                        SemanticContentSlice sourceSlice = event.value(0, SemanticContentSlice.class);
                        boolean known = require(sourceSlice, coverage, required);
                        if (known) coverage.add(event.value(1, SemanticContentSlice.class));
                    }
                    case RESOURCE_CONTENT_COPIED -> {
                        SemanticContentSlice sourceSlice = event.value(0, SemanticContentSlice.class);
                        boolean known = require(sourceSlice, coverage, required);
                        if (known) coverage.add(event.value(1, SemanticContentSlice.class));
                    }
                    case RESOURCE_EXTERNALLY_MODIFIED ->
                            coverage.invalidate(event.value(0, SemanticResourceId.class));
                    case COLOR_CLEARED -> coverage.addTexture(event.value(0, SemanticTextureRegion.class), descriptors);
                    case COLOR_DEPTH_CLEARED -> {
                        coverage.addTexture(event.value(0, SemanticTextureRegion.class), descriptors);
                        coverage.addTexture(event.value(5, SemanticTextureRegion.class), descriptors);
                    }
                    case DEPTH_CLEARED -> coverage.addTexture(event.value(0, SemanticTextureRegion.class), descriptors);
                    case BUFFER_TO_TEXTURE_COPIED -> {
                        SemanticBufferSlice sourceSlice = event.value(0, SemanticBufferSlice.class);
                        boolean known = require(sourceSlice.content(), coverage, required);
                        if (known) coverage.addTexture(event.value(5, SemanticTextureRegion.class), descriptors);
                    }
                    case TEXTURE_TO_BUFFER_COPIED -> {
                        boolean known = requireTexture(event.value(0, SemanticTextureRegion.class), descriptors,
                                coverage, required);
                        if (known) coverage.add(event.value(1, SemanticBufferSlice.class).content());
                    }
                    case TEXTURE_COPIED -> {
                        boolean known = requireTexture(event.value(0, SemanticTextureRegion.class), descriptors,
                                coverage, required);
                        if (known) coverage.addTexture(event.value(1, SemanticTextureRegion.class), descriptors);
                    }
                    case RENDER_PASS_STARTED -> requireLoadAttachments(event.value(0, RenderPassState.class),
                            descriptors, coverage, required);
                    case RENDER_TARGET_WRITTEN -> {
                        SemanticCommandSink.RenderTargetWriteOrigin origin =
                                event.value(3, SemanticCommandSink.RenderTargetWriteOrigin.class);
                        SemanticResourceId view = event.value(0, SemanticResourceId.class);
                        if (origin == SemanticCommandSink.RenderTargetWriteOrigin.PASS_CLEAR
                                || origin == SemanticCommandSink.RenderTargetWriteOrigin.RESOLVE
                                || origin == SemanticCommandSink.RenderTargetWriteOrigin.DRAW) {
                            coverage.addView(view, descriptors);
                        } else if (origin == SemanticCommandSink.RenderTargetWriteOrigin.DISCARD) {
                            coverage.invalidateView(view, descriptors);
                        }
                    }
                    case DRAW -> requireDrawPacket(event.value(0, SemanticDrawPacket.class), descriptors,
                            coverage, required);
                    case INDIRECT_DRAW -> {
                        SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                        long commandBytes = Math.multiplyExact((long) packet.drawCount(),
                                packet.state().indexed() ? 20L : 16L);
                        require(new SemanticContentSlice(packet.commandBuffer(), 0, packet.offset(), commandBytes),
                                coverage, required);
                        requireDrawPacket(packet.state(), descriptors, coverage, required);
                        for (SemanticDrawPacket decoded : packet.decodedDraws()) {
                            requireDrawPacket(decoded, descriptors, coverage, required);
                        }
                    }
                    default -> { }
                }
            }
        }

        /**
         * Applies resource mutations to the cross-frame attachment proof.  A complete package
         * may publish new render-target writes; an incomplete package only invalidates proofs
         * touched by writes.  This distinction prevents a rejected frame from extending a proof
         * that a later frame could mistake for a valid source image.
         */
        private void applyCheckpointEvents(Map<CheckpointKey, RenderTargetCheckpoint> checkpoints,
                List<Event> source, DescriptorLookup descriptors, boolean retainWrites) {
            for (Event event : source) {
                switch (event.kind()) {
                    case RESOURCE_CONTENT_PROMOTED -> {
                        if (event.value(1, ContentPromotion.class).changed()) {
                            invalidateCheckpointSlice(checkpoints, event.value(0, SemanticContentSlice.class));
                        }
                    }
                    case RESOURCE_CONTENT_BORROWED ->
                            invalidateCheckpointSlice(checkpoints, event.value(0, SemanticContentSlice.class));
                    case TEXTURE_CONTENT_PROMOTED -> {
                        if (event.value(1, ContentPromotion.class).changed()) {
                            invalidateCheckpointRegion(checkpoints,
                                    event.value(0, SemanticTextureRegion.class), descriptors);
                        }
                    }
                    case TEXTURE_CONTENT_BORROWED -> invalidateCheckpointRegion(checkpoints,
                            event.value(0, SemanticTextureRegion.class), descriptors);
                    case RESOURCE_COPIED, RESOURCE_CONTENT_COPIED ->
                            invalidateCheckpointSlice(checkpoints, event.value(1, SemanticContentSlice.class));
                    case BUFFER_TO_TEXTURE_COPIED -> invalidateCheckpointRegion(checkpoints,
                            event.value(5, SemanticTextureRegion.class), descriptors);
                    case TEXTURE_COPIED -> invalidateCheckpointRegion(checkpoints,
                            event.value(1, SemanticTextureRegion.class), descriptors);
                    case COLOR_CLEARED, DEPTH_CLEARED -> invalidateCheckpointRegion(checkpoints,
                            event.value(0, SemanticTextureRegion.class), descriptors);
                    case COLOR_DEPTH_CLEARED -> {
                        invalidateCheckpointRegion(checkpoints, event.value(0, SemanticTextureRegion.class), descriptors);
                        invalidateCheckpointRegion(checkpoints, event.value(5, SemanticTextureRegion.class), descriptors);
                    }
                    case RESOURCE_EXTERNALLY_MODIFIED, RESOURCE_CLOSED, RESOURCE_RELEASED_AFTER_SUBMISSION ->
                            removeCheckpointResource(checkpoints, event.value(0, SemanticResourceId.class));
                    case COMMAND_SOURCE_CLOSED -> checkpoints.clear();
                    case RENDER_TARGET_WRITTEN -> {
                        SemanticResourceId view = event.value(0, SemanticResourceId.class);
                        SemanticCommandSink.RenderTargetAspect aspect =
                                event.value(1, SemanticCommandSink.RenderTargetAspect.class);
                        int attachmentIndex = event.value(2, Integer.class);
                        SemanticCommandSink.RenderTargetWriteOrigin origin =
                                event.value(3, SemanticCommandSink.RenderTargetWriteOrigin.class);
                        CheckpointKey key = new CheckpointKey(view, aspect, attachmentIndex);
                        if (!retainWrites) {
                            // The rejected interval is not allowed to publish a new proof.  The
                            // attachment view itself is still invalidated even if its descriptor
                            // was retired before the terminal callback arrived.
                            checkpoints.remove(key);
                            continue;
                        }
                        List<SemanticContentSlice> slices = checkpointViewSlices(view, descriptors);
                        invalidateCheckpointSlices(checkpoints, slices);
                        checkpoints.remove(key);
                        if (retainWrites && origin != SemanticCommandSink.RenderTargetWriteOrigin.DISCARD) {
                            long contentVersion = event.value(4, Long.class);
                            if (contentVersion < 0L || slices.isEmpty()) {
                                throw new IllegalStateException("render-target write lacks exact content proof: " + key);
                            }
                            checkpoints.put(key, new RenderTargetCheckpoint(key, origin, contentVersion, slices));
                        }
                    }
                    default -> { }
                }
            }
        }

        private static List<SemanticContentSlice> checkpointViewSlices(SemanticResourceId view,
                DescriptorLookup descriptors) {
            ArrayList<SemanticContentSlice> result = new ArrayList<>();
            appendTextureViewSlices(result, view, descriptors);
            return List.copyOf(result);
        }

        private static void invalidateCheckpointRegion(Map<CheckpointKey, RenderTargetCheckpoint> checkpoints,
                SemanticTextureRegion region, DescriptorLookup descriptors) {
            ArrayList<SemanticContentSlice> affected = new ArrayList<>();
            appendTextureRegion(affected, region, descriptors);
            invalidateCheckpointSlices(checkpoints, affected);
        }

        private static void invalidateCheckpointSlice(Map<CheckpointKey, RenderTargetCheckpoint> checkpoints,
                SemanticContentSlice slice) {
            invalidateCheckpointSlices(checkpoints, List.of(slice));
        }

        private static void invalidateCheckpointSlices(Map<CheckpointKey, RenderTargetCheckpoint> checkpoints,
                List<SemanticContentSlice> affected) {
            if (affected.isEmpty() || checkpoints.isEmpty()) return;
            checkpoints.entrySet().removeIf(entry -> {
                for (SemanticContentSlice existing : entry.getValue().slices()) {
                    for (SemanticContentSlice changed : affected) {
                        if (overlaps(existing, changed)) return true;
                    }
                }
                return false;
            });
        }

        private static void removeCheckpointResource(Map<CheckpointKey, RenderTargetCheckpoint> checkpoints,
                SemanticResourceId resource) {
            checkpoints.entrySet().removeIf(entry -> entry.getKey().view().equals(resource)
                    || entry.getValue().slices().stream().anyMatch(slice -> slice.resource().equals(resource)));
        }

        private static boolean overlaps(SemanticContentSlice left, SemanticContentSlice right) {
            if (!left.resource().equals(right.resource()) || left.plane() != right.plane()) return false;
            long leftEnd = Math.addExact(left.offset(), left.length());
            long rightEnd = Math.addExact(right.offset(), right.length());
            return left.offset() < rightEnd && right.offset() < leftEnd;
        }

        private static void requireLoadAttachments(RenderPassState pass, DescriptorLookup descriptors,
                ReplayCoverage coverage, List<SemanticContentSlice> required) {
            for (RenderPassState.ColorAttachment attachment : pass.colorAttachments()) {
                if (attachment.lifecycle().map(value -> value.loadOperation() == RenderPassState.LoadOperation.LOAD)
                        .orElse(false)) {
                    attachment.textureView().ifPresent(view -> requireView(view, descriptors, coverage, required));
                }
            }
            pass.depthAttachment().ifPresent(attachment -> {
                if (attachment.lifecycle().loadOperation() == RenderPassState.LoadOperation.LOAD) {
                    requireView(attachment.textureView(), descriptors, coverage, required);
                }
            });
        }

        private static void requireDrawPacket(SemanticDrawPacket packet, DescriptorLookup descriptors,
                ReplayCoverage coverage, List<SemanticContentSlice> required) {
            coverage.requireVertexRanges(packet.pipeline(), packet.vertexBindings().stream()
                    .map(vertex -> new VertexAccess(vertex.slot(), vertex.resource(), vertex.offset(), vertex.length()))
                    .toList(), packet.indexed(), packet.indexBinding() == null ? null : packet.indexBinding().resource(),
                    packet.firstElement(), packet.elementCount(), packet.instanceCount(), packet.firstInstance(),
                    packet.baseVertex(), packet.indexEncoding(), descriptors, coverage, required);
            for (SemanticDrawPacket.UniformBinding uniform : packet.uniforms()) {
                require(new SemanticContentSlice(uniform.resource(), 0, uniform.offset(), uniform.length()),
                        coverage, required);
            }
            if (packet.indexed() && packet.indexBinding() != null && packet.indexEncoding() != null) {
                long offset = Math.multiplyExact((long) packet.firstElement(), packet.indexEncoding().bytes());
                long length = Math.multiplyExact((long) packet.elementCount(), packet.indexEncoding().bytes());
                require(new SemanticContentSlice(packet.indexBinding().resource(), 0, offset, length),
                        coverage, required);
            }
            for (SemanticDrawPacket.TextureBinding binding : packet.textures()) {
                requireView(binding.textureView(), descriptors, coverage, required);
            }
        }

        private static void requireWorldDraw(SemanticWorldFrame.Draw draw, DescriptorLookup descriptors,
                ReplayCoverage coverage, List<SemanticContentSlice> required) {
            coverage.requireVertexRanges(draw.pipeline(), draw.vertexBuffers().stream()
                    .map(vertex -> new VertexAccess(vertex.slot(), vertex.resource(), vertex.offset(), vertex.length()))
                    .toList(), draw.indexed(), draw.indexBuffer(), draw.firstElement(), draw.elementCount(),
                    draw.instanceCount(), draw.firstInstance(), draw.baseVertex(), draw.indexEncoding(), descriptors,
                    coverage, required);
            for (SemanticWorldFrame.UniformBinding uniform : draw.uniforms()) {
                require(new SemanticContentSlice(uniform.resource(), 0, uniform.offset(), uniform.length()),
                        coverage, required);
            }
            if (draw.indexed() && draw.indexBuffer() != null && draw.indexEncoding() != null) {
                long offset = Math.multiplyExact((long) draw.firstElement(), draw.indexEncoding().bytes());
                long length = Math.multiplyExact((long) draw.elementCount(), draw.indexEncoding().bytes());
                require(new SemanticContentSlice(draw.indexBuffer(), 0, offset, length), coverage, required);
            }
            for (SemanticWorldFrame.TextureBinding binding : draw.textures()) {
                requireView(binding.textureView(), descriptors, coverage, required);
            }
        }

        private static boolean requireTexture(SemanticTextureRegion region, DescriptorLookup descriptors,
                ReplayCoverage coverage, List<SemanticContentSlice> required) {
            ArrayList<SemanticContentSlice> slices = new ArrayList<>();
            appendTextureRegion(slices, region, descriptors);
            boolean known = true;
            for (SemanticContentSlice slice : slices) known &= require(slice, coverage, required);
            return known;
        }

        private static void requireView(SemanticResourceId view, DescriptorLookup descriptors,
                ReplayCoverage coverage, List<SemanticContentSlice> required) {
            ArrayList<SemanticContentSlice> slices = new ArrayList<>();
            appendTextureViewSlices(slices, view, descriptors);
            for (SemanticContentSlice slice : slices) require(slice, coverage, required);
        }

        private static boolean require(SemanticContentSlice slice, ReplayCoverage coverage,
                List<SemanticContentSlice> required) {
            boolean known = slice.length() == 0 || coverage.known(slice);
            coverage.recordRequirement(slice, known);
            // Keep CPU/callback-backed inputs in the package-owned view. A range already produced
            // by an ordered clear/copy/render-target write is represented by its semantic command,
            // so retaining a second heap/page copy would both waste memory and blur provenance.
            if (slice.length() > 0 && !coverage.produced(slice)) required.add(slice);
            return known;
        }

        /** Bounded de-duplication prevents one slice record per draw in large Minecraft frames. */
        private static final class DeduplicatingSliceList extends ArrayList<SemanticContentSlice> {
            private final Set<SemanticContentSlice> seen = new HashSet<>();

            @Override
            public boolean add(SemanticContentSlice slice) {
                return seen.add(Objects.requireNonNull(slice, "slice")) && super.add(slice);
            }
        }

        /**
         * Ordered replay coverage for byte ranges. CPU-owned bytes seed the coverage; semantic
         * clear/copy/render-target commands extend it without inventing a byte payload. Unknown
         * initial content remains a hard requirement until an ordered command produces it.
         */
        private record CheckpointKey(SemanticResourceId view,
                SemanticCommandSink.RenderTargetAspect aspect, int attachmentIndex) {
            private CheckpointKey {
                Objects.requireNonNull(view, "view");
                Objects.requireNonNull(aspect, "aspect");
                if (aspect == SemanticCommandSink.RenderTargetAspect.COLOR && attachmentIndex < 0) {
                    throw new IllegalArgumentException("color attachment index is negative");
                }
                if (aspect == SemanticCommandSink.RenderTargetAspect.DEPTH && attachmentIndex != -1) {
                    throw new IllegalArgumentException("depth attachment index must be -1");
                }
            }
        }

        private record RenderTargetCheckpoint(CheckpointKey key,
                SemanticCommandSink.RenderTargetWriteOrigin origin, long contentVersion,
                List<SemanticContentSlice> slices) {
            private RenderTargetCheckpoint {
                Objects.requireNonNull(key, "key");
                Objects.requireNonNull(origin, "origin");
                slices = List.copyOf(Objects.requireNonNull(slices, "slices"));
                if (contentVersion < 0L || slices.isEmpty()) {
                    throw new IllegalArgumentException("invalid render-target checkpoint");
                }
            }
        }

        private static final class ReplayCoverage {
            private final SemanticAssetView sourceAssets;
            private final Map<RangeKey, List<Range>> produced = new java.util.HashMap<>();
            private final Map<RangeKey, List<Range>> invalidated = new java.util.HashMap<>();
            private final Set<SemanticResourceId> invalidatedResources = new HashSet<>();
            private long checks;
            private long knownChecks;
            private long unknownChecks;
            private long requiredBytes;
            /** Reused because indexed draws are validated synchronously on one render thread. */
            private byte[] indexScratchBytes = new byte[0];
            private ByteBuffer indexScratch = ByteBuffer.wrap(indexScratchBytes).order(ByteOrder.LITTLE_ENDIAN);
            private long indexMinimum;
            private long indexMaximum;

            private ReplayCoverage(SemanticAssetView sourceAssets,
                    Iterable<RenderTargetCheckpoint> checkpoints) {
                this.sourceAssets = Objects.requireNonNull(sourceAssets, "sourceAssets");
                Objects.requireNonNull(checkpoints, "checkpoints");
                for (RenderTargetCheckpoint checkpoint : checkpoints) {
                    for (SemanticContentSlice slice : checkpoint.slices()) add(slice);
                }
            }

            /**
             * Requires only the bytes a draw can address. A GL buffer binding is an addressable
             * backing allocation, not proof that every byte in that allocation is read by this
             * draw. The interval is derived from draw parameters, reflected layouts, instancing
             * divisors, and (for indexed draws) the owned index values.
             */
            private void requireVertexRanges(PipelineState pipeline, List<VertexAccess> vertices,
                    boolean indexed, SemanticResourceId indexBuffer, int firstElement, int elementCount,
                    int instanceCount, int firstInstance, int baseVertex,
                    SemanticDrawState.IndexEncoding indexEncoding, DescriptorLookup descriptors,
                    ReplayCoverage coverage, List<SemanticContentSlice> required) {
                if (elementCount == 0 || vertices.isEmpty()) return;
                Objects.requireNonNull(pipeline, "pipeline");
                long minimumVertex;
                long maximumVertex;
                if (indexed) {
                    if (indexBuffer == null || indexEncoding == null) {
                        throw new IllegalStateException("indexed draw is missing index facts");
                    }
                    long indexOffset = Math.multiplyExact((long) firstElement, indexEncoding.bytes());
                    long indexLength = Math.multiplyExact((long) elementCount, indexEncoding.bytes());
                    SemanticContentSlice indexSlice = new SemanticContentSlice(indexBuffer, 0, indexOffset,
                            indexLength);
                    if (HIGH_OBSERVATION && indexLength <= 64L) {
                        boolean sourceKnown;
                        try {
                            sourceKnown = sourceAssets.hasKnownContent(indexSlice);
                        } catch (RuntimeException unavailable) {
                            sourceKnown = false;
                        }
                        OBSERVATION_LOGGER.info("SEMANTIC_CHAIN indexed coverage source={} offset={} length={} sourceKnown={} ",
                                indexSlice.resource().value(), indexSlice.offset(), indexSlice.length(), sourceKnown);
                    }
                    if (!require(indexSlice, coverage, required)) return;
                    if (indexLength > Integer.MAX_VALUE || !readableFromSource(indexSlice)) {
                        throw new IllegalStateException(
                                "indexed vertex range cannot be derived without owned index bytes: " + indexSlice);
                    }
                    indexBounds(indexSlice, indexEncoding, elementCount, baseVertex);
                    minimumVertex = indexMinimum;
                    maximumVertex = indexMaximum;
                } else {
                    minimumVertex = Math.addExact((long) baseVertex, firstElement);
                    maximumVertex = Math.addExact(minimumVertex, elementCount - 1L);
                }
                if (minimumVertex < 0L || maximumVertex < minimumVertex) {
                    throw new IllegalStateException("draw addresses a negative vertex index");
                }
                for (VertexAccess vertex : vertices) {
                    VertexLayout layout = pipeline.vertexBindings().stream()
                            .filter(binding -> binding.slot() == vertex.slot())
                            .map(PipelineState.VertexBinding::layout)
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException(
                                    "draw vertex slot is absent from pipeline: " + vertex.slot()));
                    long elementStart;
                    long elementEnd;
                    if (layout.stepRate() == 0) {
                        elementStart = minimumVertex;
                        elementEnd = maximumVertex;
                    } else {
                        elementStart = Math.floorDiv((long) firstInstance, layout.stepRate());
                        elementEnd = Math.floorDiv(Math.addExact((long) firstInstance, instanceCount - 1L),
                                layout.stepRate());
                    }
                    long attributeEnd = 0L;
                    for (VertexLayout.Attribute attribute : layout.attributes()) {
                        attributeEnd = Math.max(attributeEnd,
                                Math.addExact((long) attribute.offset(), attribute.format().byteSize()));
                    }
                    long start = Math.addExact(vertex.offset(), Math.multiplyExact(elementStart, layout.stride()));
                    long end = Math.addExact(vertex.offset(), Math.addExact(
                            Math.multiplyExact(elementEnd, layout.stride()), attributeEnd));
                    long bindingEnd = Math.addExact(vertex.offset(), vertex.length());
                    if (end > bindingEnd) {
                        throw new IllegalStateException("draw reads beyond vertex binding: slot=" + vertex.slot()
                                + " requiredEnd=" + end + " bindingEnd=" + bindingEnd);
                    }
                    require(new SemanticContentSlice(vertex.resource(), 0, start, Math.subtractExact(end, start)),
                            coverage, required);
                }
            }

            private boolean readableFromSource(SemanticContentSlice slice) {
                try {
                    return sourceAssets.hasKnownContent(slice);
                } catch (RuntimeException unavailable) {
                    return false;
                }
            }

            private void recordRequirement(SemanticContentSlice slice, boolean known) {
                if (slice.length() == 0L) return;
                ++checks;
                if (known) {
                    ++knownChecks;
                } else {
                    ++unknownChecks;
                    requiredBytes = Math.addExact(requiredBytes, slice.length());
                }
            }

            private CoverageSummary summary() {
                long producedRanges = produced.values().stream().mapToLong(List::size).sum();
                long invalidatedRanges = invalidated.values().stream().mapToLong(List::size).sum();
                return new CoverageSummary(checks, knownChecks, unknownChecks, requiredBytes,
                        producedRanges, invalidatedRanges);
            }

            private void indexBounds(SemanticContentSlice slice, SemanticDrawState.IndexEncoding encoding,
                    int count, int baseVertex) {
                int length = Math.toIntExact(slice.length());
                if (length > indexScratchBytes.length) {
                    indexScratchBytes = new byte[length];
                    indexScratch = ByteBuffer.wrap(indexScratchBytes).order(ByteOrder.LITTLE_ENDIAN);
                }
                indexScratch.clear();
                indexScratch.limit(length);
                sourceAssets.readKnown(slice, indexScratch);
                indexScratch.flip();
                long minimum = Long.MAX_VALUE;
                long maximum = Long.MIN_VALUE;
                for (int index = 0; index < count; ++index) {
                    long value = encoding == SemanticDrawState.IndexEncoding.UINT16
                            ? Short.toUnsignedLong(indexScratch.getShort())
                            : Integer.toUnsignedLong(indexScratch.getInt());
                    long vertex = Math.addExact((long) baseVertex, value);
                    minimum = Math.min(minimum, vertex);
                    maximum = Math.max(maximum, vertex);
                }
                indexMinimum = minimum;
                indexMaximum = maximum;
            }

            private boolean known(SemanticContentSlice slice) {
                if (invalidatedResources.contains(slice.resource()) || overlaps(invalidated, slice)) {
                    return covers(produced, slice);
                }
                try {
                    return sourceAssets.hasKnownContent(slice) || covers(produced, slice);
                } catch (RuntimeException unavailable) {
                    return covers(produced, slice);
                }
            }

            private boolean produced(SemanticContentSlice slice) {
                return slice.length() > 0 && covers(produced, slice);
            }

            private void add(SemanticContentSlice slice) {
                if (slice.length() == 0) return;
                addRange(produced, slice);
            }

            private void addTexture(SemanticTextureRegion region, DescriptorLookup descriptors) {
                SemanticResourceDescriptor.Texture texture = requireTexture(descriptors, region.texture());
                int texelBytes = texture.format().byteSize();
                int rowBytes = Math.multiplyExact(region.width(), texelBytes);
                int rowStride = Math.multiplyExact(texture.mipWidth(region.mipLevel()), texelBytes);
                long firstRowOffset = Math.addExact(Math.multiplyExact((long) region.y(), rowStride),
                        Math.multiplyExact((long) region.x(), texelBytes));
                for (int layer = region.layer(); layer < Math.addExact(region.layer(), region.layerCount()); ++layer) {
                    int plane = texture.plane(region.mipLevel(), layer);
                    for (int row = 0; row < region.height(); ++row) {
                        long offset = Math.addExact(firstRowOffset, Math.multiplyExact((long) row, rowStride));
                        add(new SemanticContentSlice(region.texture(), plane, offset, rowBytes));
                    }
                }
            }

            private void addView(SemanticResourceId viewId, DescriptorLookup descriptors) {
                SemanticResourceDescriptor.TextureView view = requireTextureView(descriptors, viewId);
                SemanticResourceDescriptor.Texture texture = requireTexture(descriptors, view.texture());
                int lastMip = Math.addExact(view.baseMipLevel(), view.mipLevels());
                int lastLayer = Math.addExact(view.baseArrayLayer(), view.arrayLayerCount());
                for (int mip = view.baseMipLevel(); mip < lastMip; ++mip) {
                    for (int layer = view.baseArrayLayer(); layer < lastLayer; ++layer) {
                        int plane = texture.plane(mip, layer);
                        add(new SemanticContentSlice(view.texture(), plane, 0L,
                                texture.contentPlaneCapacity(plane)));
                    }
                }
            }

            private void invalidate(SemanticResourceId resource) {
                invalidatedResources.add(resource);
            }

            private void invalidateView(SemanticResourceId viewId, DescriptorLookup descriptors) {
                SemanticResourceDescriptor.TextureView view = requireTextureView(descriptors, viewId);
                SemanticResourceDescriptor.Texture texture = requireTexture(descriptors, view.texture());
                int lastMip = Math.addExact(view.baseMipLevel(), view.mipLevels());
                int lastLayer = Math.addExact(view.baseArrayLayer(), view.arrayLayerCount());
                for (int mip = view.baseMipLevel(); mip < lastMip; ++mip) {
                    for (int layer = view.baseArrayLayer(); layer < lastLayer; ++layer) {
                        int plane = texture.plane(mip, layer);
                        addRange(invalidated, new SemanticContentSlice(view.texture(), plane, 0L,
                                texture.contentPlaneCapacity(plane)));
                    }
                }
            }

            private static boolean covers(Map<RangeKey, List<Range>> ranges, SemanticContentSlice slice) {
                List<Range> values = ranges.get(new RangeKey(slice.resource(), slice.plane()));
                if (values == null) return false;
                long end = Math.addExact(slice.offset(), slice.length());
                for (Range value : values) {
                    if (value.start() <= slice.offset() && value.end() >= end) return true;
                }
                return false;
            }

            private static boolean overlaps(Map<RangeKey, List<Range>> ranges, SemanticContentSlice slice) {
                List<Range> values = ranges.get(new RangeKey(slice.resource(), slice.plane()));
                if (values == null) return false;
                long end = Math.addExact(slice.offset(), slice.length());
                for (Range value : values) {
                    if (value.start() < end && slice.offset() < value.end()) return true;
                }
                return false;
            }

            private static void addRange(Map<RangeKey, List<Range>> ranges, SemanticContentSlice slice) {
                RangeKey key = new RangeKey(slice.resource(), slice.plane());
                List<Range> values = ranges.computeIfAbsent(key, ignored -> new ArrayList<>());
                long start = slice.offset();
                long end = Math.addExact(slice.offset(), slice.length());
                for (int index = 0; index < values.size();) {
                    Range current = values.get(index);
                    if (current.end() < start || end < current.start()) {
                        ++index;
                        continue;
                    }
                    start = Math.min(start, current.start());
                    end = Math.max(end, current.end());
                    values.remove(index);
                }
                values.add(new Range(start, end));
            }

            private record RangeKey(SemanticResourceId resource, int plane) { }
            private record Range(long start, long end) { }
        }

        private void appendEventSlices(List<SemanticContentSlice> result, List<Event> source,
                DescriptorLookup descriptors) {
            for (Event event : source) {
                // Only source ranges are inputs to replay. Destinations of
                // copies, clears and render-target writes are defined by their
                // command and must not be reported as missing prior content.
                switch (event.kind()) {
                    case RESOURCE_COPIED, RESOURCE_CONTENT_COPIED ->
                            result.add(event.value(0, SemanticContentSlice.class));
                    case BUFFER_TO_TEXTURE_COPIED ->
                            result.add(new SemanticContentSlice(
                                    event.value(0, SemanticBufferSlice.class).buffer(), 0,
                                    event.value(0, SemanticBufferSlice.class).offset(),
                                    event.value(0, SemanticBufferSlice.class).length()));
                    case TEXTURE_TO_BUFFER_COPIED, TEXTURE_COPIED ->
                            appendTextureRegion(result, event.value(0, SemanticTextureRegion.class), descriptors);
                    case RENDER_PASS_STARTED ->
                            appendPassAttachmentSlices(result, event.value(0, RenderPassState.class), descriptors);
                    case DRAW -> appendDrawPacketSlices(result, event.value(0, SemanticDrawPacket.class), descriptors);
                    case INDIRECT_DRAW -> {
                        SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                        long commandBytes = Math.multiplyExact((long) packet.drawCount(),
                                packet.state().indexed() ? 20L : 16L);
                        if (commandBytes > 0L) {
                            result.add(new SemanticContentSlice(packet.commandBuffer(), 0,
                                    packet.offset(), commandBytes));
                        }
                        appendDrawPacketSlices(result, packet.state(), descriptors);
                        for (SemanticDrawPacket decoded : packet.decodedDraws()) {
                            appendDrawPacketSlices(result, decoded, descriptors);
                        }
                    }
                    default -> { }
                }
            }
        }

        private static void appendDrawPacketSlices(List<SemanticContentSlice> result,
                SemanticDrawPacket packet, DescriptorLookup descriptors) {
            for (SemanticDrawPacket.VertexBinding vertex : packet.vertexBindings()) {
                result.add(new SemanticContentSlice(vertex.resource(), 0, vertex.offset(), vertex.length()));
            }
            for (SemanticDrawPacket.UniformBinding uniform : packet.uniforms()) {
                result.add(new SemanticContentSlice(uniform.resource(), 0, uniform.offset(), uniform.length()));
            }
            if (packet.indexed() && packet.indexBinding() != null && packet.indexEncoding() != null) {
                long offset = Math.multiplyExact((long) packet.firstElement(), packet.indexEncoding().bytes());
                long length = Math.multiplyExact((long) packet.elementCount(), packet.indexEncoding().bytes());
                result.add(new SemanticContentSlice(packet.indexBinding().resource(), 0, offset, length));
            }
            appendTextureBindings(result, packet.textures(), descriptors);
        }

        private static void appendPassAttachmentSlices(List<SemanticContentSlice> result,
                RenderPassState pass, DescriptorLookup descriptors) {
            for (RenderPassState.ColorAttachment attachment : pass.colorAttachments()) {
                if (attachment.lifecycle().map(value -> value.loadOperation() == RenderPassState.LoadOperation.LOAD)
                        .orElse(false)) {
                    attachment.textureView().ifPresent(view -> appendTextureViewSlices(result, view, descriptors));
                }
            }
            pass.depthAttachment().ifPresent(attachment -> {
                if (attachment.lifecycle().loadOperation() == RenderPassState.LoadOperation.LOAD) {
                    appendTextureViewSlices(result, attachment.textureView(), descriptors);
                }
            });
        }

        private static void appendTextureViewSlices(List<SemanticContentSlice> result,
                SemanticResourceId viewId, DescriptorLookup descriptors) {
            SemanticResourceDescriptor.TextureView view = requireTextureView(descriptors, viewId);
            SemanticResourceDescriptor.Texture texture = requireTexture(descriptors, view.texture());
            if (!view.executable()) {
                throw new IllegalStateException("texture view facts are incomplete: " + viewId);
            }
            int lastMip = Math.addExact(view.baseMipLevel(), view.mipLevels());
            int lastLayer = Math.addExact(view.baseArrayLayer(), view.arrayLayerCount());
            if (lastMip > texture.mipLevels()
                    || (texture.dimension() == SemanticTextureDimension.TEXTURE_3D
                            ? view.baseArrayLayer() != 0 || view.arrayLayerCount() != 1
                            : lastLayer > texture.layers())) {
                throw new IllegalStateException("texture view range is outside its parent texture: " + viewId);
            }
            for (int mip = view.baseMipLevel(); mip < lastMip; ++mip) {
                for (int layer = view.baseArrayLayer(); layer < lastLayer; ++layer) {
                    int plane = texture.plane(mip, layer);
                    result.add(new SemanticContentSlice(view.texture(), plane, 0L,
                            texture.contentPlaneCapacity(plane)));
                }
            }
        }

        private static void appendTextureBindings(List<SemanticContentSlice> result,
                List<SemanticDrawPacket.TextureBinding> bindings, DescriptorLookup descriptors) {
            for (SemanticDrawPacket.TextureBinding binding : bindings) {
                SemanticResourceDescriptor.TextureView view = requireTextureView(descriptors, binding.textureView());
                SemanticResourceDescriptor.Texture texture = requireTexture(descriptors, view.texture());
                if (!view.executable()) throw new IllegalStateException("texture binding view facts are incomplete: "
                        + binding.textureView());
                for (int mip = view.baseMipLevel(); mip < view.baseMipLevel() + view.mipLevels(); ++mip) {
                    int firstLayer = view.baseArrayLayer();
                    int lastLayer = Math.addExact(firstLayer, view.arrayLayerCount());
                    for (int layer = firstLayer; layer < lastLayer; ++layer) {
                        result.add(new SemanticContentSlice(view.texture(), texture.plane(mip, layer), 0L,
                                texture.contentPlaneCapacity(texture.plane(mip, layer))));
                    }
                }
            }
        }

        private static void appendCapturedTextureBindings(List<SemanticContentSlice> result,
                List<SemanticWorldFrame.TextureBinding> bindings, DescriptorLookup descriptors) {
            for (SemanticWorldFrame.TextureBinding binding : bindings) {
                SemanticResourceDescriptor.TextureView view = requireTextureView(descriptors, binding.textureView());
                SemanticResourceDescriptor.Texture texture = requireTexture(descriptors, view.texture());
                if (!view.executable()) throw new IllegalStateException("texture binding view facts are incomplete: "
                        + binding.textureView());
                for (int mip = view.baseMipLevel(); mip < view.baseMipLevel() + view.mipLevels(); ++mip) {
                    int firstLayer = view.baseArrayLayer();
                    int lastLayer = Math.addExact(firstLayer, view.arrayLayerCount());
                    for (int layer = firstLayer; layer < lastLayer; ++layer) {
                        int plane = texture.plane(mip, layer);
                        result.add(new SemanticContentSlice(view.texture(), plane, 0L,
                                texture.contentPlaneCapacity(plane)));
                    }
                }
            }
        }

        private static void appendTextureRegion(List<SemanticContentSlice> result, SemanticTextureRegion region,
                DescriptorLookup descriptors) {
            SemanticResourceDescriptor.Texture texture = requireTexture(descriptors, region.texture());
            int texelBytes = texture.format().byteSize();
            int rowBytes = Math.multiplyExact(region.width(), texelBytes);
            int rowStride = Math.multiplyExact(texture.mipWidth(region.mipLevel()), texelBytes);
            long firstRowOffset = Math.addExact(Math.multiplyExact((long) region.y(), rowStride),
                    Math.multiplyExact((long) region.x(), texelBytes));
            for (int layer = region.layer(); layer < Math.addExact(region.layer(), region.layerCount()); ++layer) {
                int plane = texture.plane(region.mipLevel(), layer);
                for (int row = 0; row < region.height(); ++row) {
                    long offset = Math.addExact(firstRowOffset, Math.multiplyExact((long) row, rowStride));
                    result.add(new SemanticContentSlice(region.texture(), plane, offset, rowBytes));
                }
            }
        }

        private static SemanticResourceDescriptor.TextureView requireTextureView(DescriptorLookup descriptors,
                SemanticResourceId id) {
            SemanticResourceDescriptor descriptor = descriptors.descriptor(id);
            if (!(descriptor instanceof SemanticResourceDescriptor.TextureView view)) {
                throw new IllegalStateException("texture binding does not reference a texture view: " + id);
            }
            return view;
        }

        private static SemanticResourceDescriptor.Texture requireTexture(DescriptorLookup descriptors,
                SemanticResourceId id) {
            SemanticResourceDescriptor descriptor = descriptors.descriptor(id);
            if (!(descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
                throw new IllegalStateException("texture content reference is not a texture: " + id);
            }
            return texture;
        }

        private DescriptorLookup descriptorLookup(OwnedSemanticAssets sourceAssets) {
            // The argument is retained for source compatibility with old callers, but it is
            // deliberately not consulted.  A detached generation must never reinterpret history
            // through a mutable/closed asset table.
            return generation::descriptor;
        }

        @FunctionalInterface
        private interface DescriptorLookup {
            SemanticResourceDescriptor descriptor(SemanticResourceId id);
        }

        private record VertexAccess(int slot, SemanticResourceId resource, long offset, long length) {
            private VertexAccess {
                Objects.requireNonNull(resource, "resource");
            }
        }

        private void add(Kind kind) {
            appendInline(kind, 0, null, null, null, null, null);
        }

        private void add(Kind kind, Object value) {
            appendInline(kind, 1, value, null, null, null, null);
        }

        private void add(Kind kind, Object first, Object second) {
            appendInline(kind, 2, first, second, null, null, null);
        }

        private void add(Kind kind, Object first, Object second, Object third) {
            appendInline(kind, 3, first, second, third, null, null);
        }

        private void add(Kind kind, Object first, Object second, Object third, Object fourth) {
            appendInline(kind, 4, first, second, third, fourth, null);
        }

        private void add(Kind kind, Object first, Object second, Object third, Object fourth, Object fifth) {
            appendInline(kind, 5, first, second, third, fourth, fifth);
        }

        private void add(Kind kind, Object... values) {
            addValues(kind, values);
        }

        private void addValues(Kind kind, Object[] values) {
            long observed = observedOrdinal++;
            if ((active || awaitingSealBoundary) && commandIntervalClosed && !allowedAfterCommandInterval(kind)) {
                // The host legitimately emits hand/UI work after LevelRenderer returns.  It is
                // not part of this world package and must be excluded rather than turning a
                // valid world capture into a false rejection.  Terminal resource and submit
                // evidence remains recorded below until the encoder closes.
                if (!sealing && active) recordExcluded(kind, observed, values);
                return;
            }
            if (sealing) {
                appendPacked(kind, values.length, values.length > 0 ? values[0] : null,
                        values.length > 1 ? values[1] : null, values.length > 2 ? values[2] : null,
                        values.length > 3 ? values[3] : null, values.length > 4 ? values[4] : null,
                        values.length > 5 ? tail(values) : null);
                return;
            }
            appendPacked(kind, values.length, values.length > 0 ? values[0] : null,
                    values.length > 1 ? values[1] : null, values.length > 2 ? values[2] : null,
                    values.length > 3 ? values[3] : null, values.length > 4 ? values[4] : null,
                    values.length > 5 ? tail(values) : null);
        }

        private void appendInline(Kind kind, int valueCount, Object value0, Object value1,
                Object value2, Object value3, Object value4) {
            long observed = observedOrdinal++;
            if ((active || awaitingSealBoundary) && commandIntervalClosed && !allowedAfterCommandInterval(kind)) {
                // This branch is cold after the world interval.  Materialize values only when
                // recording an excluded command; ordinary in-interval callbacks remain array-free.
                Object[] values = switch (valueCount) {
                    case 0 -> Event.EMPTY_VALUES;
                    case 1 -> new Object[] { value0 };
                    case 2 -> new Object[] { value0, value1 };
                    case 3 -> new Object[] { value0, value1, value2 };
                    case 4 -> new Object[] { value0, value1, value2, value3 };
                    case 5 -> new Object[] { value0, value1, value2, value3, value4 };
                    default -> throw new IllegalArgumentException("invalid inline event arity");
                };
                if (!sealing && active) recordExcluded(kind, observed, values);
                return;
            }
            if (sealing) {
                appendPacked(kind, valueCount, value0, value1, value2, value3, value4, null);
                return;
            }
            appendPacked(kind, valueCount, value0, value1, value2, value3, value4, null);
        }

        private void appendPacked(Kind kind, int valueCount, Object value0, Object value1,
                Object value2, Object value3, Object value4, Object[] overflow) {
            PackedEventList target = active && !sealing ? events : pendingEvents;
            if (target.size() >= MAXIMUM_PENDING_EVENTS) {
                throw new IllegalStateException("semantic package event history exceeded bounded capacity: "
                        + MAXIMUM_PENDING_EVENTS);
            }
            target.append(ordinal++, kind, valueCount, value0, value1, value2, value3, value4, overflow);
            generation.commandObserved(kind, 1L);
            if (HIGH_OBSERVATION) {
                long count = eventCounts[kind.ordinal()] = Math.addExact(eventCounts[kind.ordinal()], 1L);
                // Do not materialize an Event for every callback merely to decide whether it is
                // sampled. The packed arena already owns the values; object materialization is a
                // diagnostic operation and must remain limited to the bounded samples below.
                if (shouldLog(kind, count)) {
                    Event event = target.get(target.size() - 1);
                    logEvent(event, eventCounts[kind.ordinal()]);
                }
            }
        }

        private static Object[] tail(Object[] values) {
            Object[] result = new Object[values.length - 5];
            for (int index = 5; index < values.length; ++index) result[index - 5] = values[index];
            return result;
        }

        /** Collects only the addressable vertex interval for non-indexed draws. */
        private static void appendReferencedDrawSlices(List<SemanticContentSlice> result,
                SemanticDrawPacket packet, DescriptorLookup descriptors) {
            if (packet.indexed()) {
                // Indexed vertex bounds require reading the owned index bytes.  Retain the exact
                // index range here; the integrity path derives the narrower vertex interval.
                appendDrawPacketSlices(result, packet, descriptors);
            } else if (packet.elementCount() > 0) {
                long minimum = Math.addExact((long) packet.baseVertex(), packet.firstElement());
                long maximum = Math.addExact(minimum, packet.elementCount() - 1L);
                for (SemanticDrawPacket.VertexBinding vertex : packet.vertexBindings()) {
                    VertexLayout layout = packet.pipeline().vertexBindings().stream()
                            .filter(binding -> binding.slot() == vertex.slot())
                            .map(PipelineState.VertexBinding::layout)
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException(
                                    "draw vertex slot is absent from pipeline: " + vertex.slot()));
                    long elementStart;
                    long elementEnd;
                    if (layout.stepRate() == 0) {
                        elementStart = minimum;
                        elementEnd = maximum;
                    } else {
                        elementStart = Math.floorDiv((long) packet.firstInstance(), layout.stepRate());
                        elementEnd = Math.floorDiv(Math.addExact((long) packet.firstInstance(),
                                packet.instanceCount() - 1L), layout.stepRate());
                    }
                    long attributeEnd = 0L;
                    for (VertexLayout.Attribute attribute : layout.attributes()) {
                        attributeEnd = Math.max(attributeEnd,
                                Math.addExact((long) attribute.offset(), attribute.format().byteSize()));
                    }
                    long start = Math.addExact(vertex.offset(), Math.multiplyExact(elementStart, layout.stride()));
                    long end = Math.addExact(vertex.offset(), Math.addExact(
                            Math.multiplyExact(elementEnd, layout.stride()), attributeEnd));
                    long bindingEnd = Math.addExact(vertex.offset(), vertex.length());
                    if (start < vertex.offset() || end > bindingEnd) {
                        throw new IllegalStateException("draw reads beyond vertex binding: slot=" + vertex.slot());
                    }
                    result.add(new SemanticContentSlice(vertex.resource(), 0, start,
                            Math.subtractExact(end, start)));
                }
                for (SemanticDrawPacket.UniformBinding uniform : packet.uniforms()) {
                    result.add(new SemanticContentSlice(uniform.resource(), 0, uniform.offset(), uniform.length()));
                }
                appendTextureBindings(result, packet.textures(), descriptors);
            } else {
                for (SemanticDrawPacket.UniformBinding uniform : packet.uniforms()) {
                    result.add(new SemanticContentSlice(uniform.resource(), 0, uniform.offset(), uniform.length()));
                }
                appendTextureBindings(result, packet.textures(), descriptors);
            }
        }

        private long count(Kind kind) {
            return eventCounts[kind.ordinal()];
        }

        private String eventCountsSummary() {
            StringBuilder result = new StringBuilder(256);
            for (Kind kind : Kind.values()) {
                long count = eventCounts[kind.ordinal()];
                if (count == 0L) continue;
                if (result.length() != 0) result.append(',');
                result.append(kind.name()).append('=').append(count);
            }
            return result.toString();
        }

        private static boolean shouldSample(long count) {
            return count <= 2L || (count & (count - 1L)) == 0L;
        }

        private static boolean shouldLog(Kind kind, long count) {
            // Every physical callback is already represented in the package arena. Logging all
            // terminal callbacks (especially fences and resource closes) creates an unbounded
            // Log4j allocation queue and changes high observation into a second workload. Keep
            // the evidence logarithmic per event kind; the frame summary below carries totals.
            return shouldSample(count);
        }

        private void logEvent(Event event, long count) {
            String detail = eventDetail(event);
            OBSERVATION_LOGGER.info("SEMANTIC_CHAIN event sequence={} ordinal={} kind={} count={} {}",
                    sequence, event.ordinal(), event.kind(), count, detail);
        }

        private static String eventDetail(Event event) {
            Object[] values = event.values().toArray();
            return switch (event.kind()) {
                case RESOURCE_REGISTERED -> "resource=" + values[0] + " descriptor=" + values[1];
                case RESOURCE_CONTENT_BORROWED -> "slice=" + values[0] + " version=" + values[1];
                case TEXTURE_CONTENT_BORROWED -> "region=" + values[0] + " version=" + values[1];
                case RESOURCE_COPIED, RESOURCE_CONTENT_COPIED -> "source=" + values[0] + " destination=" + values[1];
                case RESOURCE_EXTERNALLY_MODIFIED -> "resource=" + values[0] + " version=" + values[1];
                case COLOR_CLEARED, DEPTH_CLEARED -> "target=" + values[0];
                case COLOR_DEPTH_CLEARED -> "color=" + values[0] + " depth=" + values[5];
                case BUFFER_TO_TEXTURE_COPIED -> "source=" + values[0] + " destination=" + values[5];
                case TEXTURE_TO_BUFFER_COPIED, TEXTURE_COPIED ->
                        "source=" + values[0] + " destination=" + values[1];
                case RESOURCE_CLOSED, RESOURCE_RELEASED_AFTER_SUBMISSION -> "resource=" + values[0];
                case RENDER_PASS_STARTED -> "pass=" + passSummary((RenderPassState) values[0]);
                case PRESENTED -> "view=" + values[0] + " width=" + values[1] + " height=" + values[2];
                case SUBMITTED -> "submit=" + values[0] + " commandCount=" + values[1];
                case FENCE_AWAITED -> "submit=" + values[0] + " completed=" + values[2];
                case COMMAND_SOURCE_CLOSED -> "device=" + values[0];
                case DRAW -> "draw=" + drawSummary((SemanticDrawPacket) values[0]);
                case MULTI_DRAW -> "multiDraws=" + ((SemanticMultiDrawPacket) values[0]).draws().size();
                case INDIRECT_DRAW -> "indirect=" + indirectSummary((SemanticIndirectDrawPacket) values[0]);
                default -> "";
            };
        }

        private static String passSummary(RenderPassState pass) {
            return "label=" + pass.label() + " colors=" + pass.colorAttachments().size()
                    + " depth=" + pass.depthAttachment().isPresent() + " area=" + pass.area().width()
                    + "x" + pass.area().height();
        }

        private static String drawSummary(SemanticDrawPacket draw) {
            return "pipeline=" + draw.pipeline().label() + " vertices=" + draw.vertexBindings().size()
                    + " uniforms=" + draw.uniforms().size() + " textures=" + draw.textures().size()
                    + " indexed=" + draw.indexed() + " baseVertex=" + draw.baseVertex()
                    + " firstElement=" + draw.firstElement() + " elementCount=" + draw.elementCount()
                    + " instances=" + draw.instanceCount();
        }

        private static String indirectSummary(SemanticIndirectDrawPacket packet) {
            return "commandBuffer=" + packet.commandBuffer() + " offset=" + packet.offset()
                    + " drawCount=" + packet.drawCount() + " indexed=" + packet.state().indexed()
                    + " decoded=" + packet.decodedDraws().size();
        }

        /**
         * Produces the only valid pre-frame baseline: a resource-state checkpoint.  Old command
         * transactions are already complete and their draw inputs may have been retired; keeping
         * them as replay commands would turn lifecycle retirement into false UNOWNED_CONTENT
         * failures.  The current frame remains fully ordered in {@link #events}.
         */
        private static List<Event> checkpointBaseline(List<Event> source) {
            ArrayList<Event> result = new ArrayList<>();
            for (Event event : source) {
                if (!isBaselineCheckpointKind(event.kind())) continue;
                result.add(rebaseEvent(event, result.size()));
            }
            return List.copyOf(result);
        }

        private static String kindSummary(List<Event> source) {
            long[] counts = new long[Kind.values().length];
            for (Event event : source) counts[event.kind().ordinal()]++;
            StringBuilder result = new StringBuilder();
            for (Kind kind : Kind.values()) {
                long count = counts[kind.ordinal()];
                if (count != 0L) {
                    if (result.length() != 0) result.append(',');
                    result.append(kind).append('=').append(count);
                }
            }
            return result.toString();
        }

        private static Event rebaseEvent(Event source, long ordinal) {
            if (source.hasDeferredDraw()) return Event.deferredDraw(ordinal, source.deferredDrawIndex());
            ArrayList<Object> values = new ArrayList<>(source.values().size());
            for (Object value : source.values()) {
                if (value instanceof CapturedBytes payload) {
                    values.add(rebasePayload(payload, ordinal));
                } else {
                    values.add(value);
                }
            }
            return new Event(ordinal, source.kind(), values);
        }

        private static CapturedBytes rebasePayload(CapturedBytes payload, long ordinal) {
            if (payload.slice() != null) {
                return CapturedBytes.buffer(payload.slice(), payload.storageRef(), ordinal, payload.key());
            }
            return new CapturedBytes(payload.storageRef(), null, payload.textureRegion(), ordinal, payload.key());
        }

        private static List<CapturedBytes> payloadsOf(List<Event> source) {
            ArrayList<CapturedBytes> result = new ArrayList<>();
            for (Event event : source) {
                for (Object value : event.values()) {
                    if (value instanceof CapturedBytes payload) result.add(payload);
                }
            }
            return result;
        }

        /** Shared with the independent callback recorder so both audits apply one boundary rule. */
        static boolean isBaselineCheckpointKind(Kind kind) {
            return switch (Objects.requireNonNull(kind, "kind")) {
                case RESOURCE_REGISTERED, RESOURCE_CONTENT_OBSERVED, RESOURCE_CONTENT_PROMOTED,
                        RESOURCE_CONTENT_BORROWED, TEXTURE_CONTENT_OBSERVED, TEXTURE_CONTENT_PROMOTED,
                        TEXTURE_CONTENT_BORROWED, RESOURCE_COPIED, RESOURCE_CONTENT_COPIED,
                        RESOURCE_EXTERNALLY_MODIFIED, COLOR_CLEARED, COLOR_DEPTH_CLEARED, DEPTH_CLEARED,
                        BUFFER_TO_TEXTURE_COPIED, TEXTURE_TO_BUFFER_COPIED, TEXTURE_COPIED,
                        RESOURCE_CLOSED, RESOURCE_RELEASED_AFTER_SUBMISSION, TRANSIENT_SLICE_OBSERVED,
                        RENDER_TARGET_WRITTEN, COMMAND_SOURCE_CLOSED -> true;
                default -> false;
            };
        }

        private static boolean allowedAfterCommandInterval(Kind kind) {
            return switch (kind) {
                case RESOURCE_CLOSED, RESOURCE_RELEASED_AFTER_SUBMISSION, PRESENTED, SUBMITTED,
                        TIMESTAMP_WRITTEN, FENCE_AWAITED, COMMAND_SOURCE_CLOSED -> true;
                default -> false;
            };
        }

        /**
         * Verifies the coordinator's independent indirect decode against the already recorded
         * packet.  A second decoder is evidence only when it agrees; it may never overwrite a
         * first observation and hide a divergence.
         */
        public void enrichLastIndirectDraw(List<SemanticDrawPacket> decoded, boolean decodeComplete) {
            Objects.requireNonNull(decoded, "decoded");
            if (!active || events.isEmpty()) throw new IllegalStateException("no active indirect draw event");
            Event last = events.get(events.size() - 1);
            if (last.kind() != Kind.INDIRECT_DRAW) throw new IllegalStateException("last semantic event is not indirect draw");
            SemanticIndirectDrawPacket packet = last.value(0, SemanticIndirectDrawPacket.class);
            if (packet.decodeComplete() && (packet.decodeComplete() != decodeComplete
                    || !packet.decodedDraws().equals(List.copyOf(decoded)))) {
                reject("INDIRECT_DRAW_DECODER_MISMATCH");
                return;
            }
            if (packet.decodeComplete() == decodeComplete && packet.decodedDraws().equals(List.copyOf(decoded))) return;
            packet = packet.withDecodedDraws(decoded, decodeComplete);
            events.set(events.size() - 1, new Event(last.ordinal(), last.kind(), List.of(packet)));
        }

        @Override public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor d) {
            try {
                generation.register(id, d);
            } catch (RuntimeException conflict) {
                generationFailure = "GENERATION_DESCRIPTOR_CONFLICT: " + conflict.getMessage();
                if (active) reject(generationFailure);
            }
            add(Kind.RESOURCE_REGISTERED, id, d);
        }
        @Override public void resourceContentObserved(SemanticContentSlice s, ContentPromotion p) { add(Kind.RESOURCE_CONTENT_OBSERVED, s, p); }
        @Override public void resourceContentPromoted(SemanticContentSlice s, ContentPromotion p, BorrowedByteWindow b) {
            if (recordExcludedIfNeeded(Kind.RESOURCE_CONTENT_PROMOTED, s, p, b)) return;
            if (p.changed()) generation.contentObserved(s, p.resourceVersion());
            if (p.changed()) add(Kind.RESOURCE_CONTENT_PROMOTED, s, p,
                    captureBuffer(s, b, ordinal, p.resourceVersion()));
            else add(Kind.RESOURCE_CONTENT_PROMOTED, s, p);
        }
        /**
         * Worker-ingress form of a promoted buffer payload. The source callback has already
         * ended, so the ingress owns the detached bytes and this method never touches a borrowed
         * window from the worker thread.
         */
        /** Accepts an already detached payload from the capture worker ingress. */
        public void resourceContentPromotedBytes(SemanticContentSlice s, ContentPromotion p, byte[] bytes) {
            if (recordExcludedIfNeeded(Kind.RESOURCE_CONTENT_PROMOTED, s, p, bytes)) return;
            if (p.changed()) generation.contentObserved(s, p.resourceVersion());
            if (p.changed()) add(Kind.RESOURCE_CONTENT_PROMOTED, s, p,
                    captureBufferBytes(s, bytes, ordinal, p.resourceVersion()));
            else add(Kind.RESOURCE_CONTENT_PROMOTED, s, p);
        }
        @Override public void resourceContentBorrowed(SemanticContentSlice s, BorrowedByteWindow b, long v) {
            if (recordExcludedIfNeeded(Kind.RESOURCE_CONTENT_BORROWED, s, v, b)) return;
            generation.contentObserved(s, v);
            add(Kind.RESOURCE_CONTENT_BORROWED, s, v, captureBuffer(s, b, ordinal, v));
        }
        /** Accepts an already detached borrowed payload from the capture worker ingress. */
        public void resourceContentBorrowedBytes(SemanticContentSlice s, long v, byte[] bytes) {
            if (recordExcludedIfNeeded(Kind.RESOURCE_CONTENT_BORROWED, s, v, bytes)) return;
            generation.contentObserved(s, v);
            add(Kind.RESOURCE_CONTENT_BORROWED, s, v, captureBufferBytes(s, bytes, ordinal, v));
        }
        @Override public void textureContentObserved(SemanticTextureRegion r, ContentPromotion p) { add(Kind.TEXTURE_CONTENT_OBSERVED, r, p); }
        @Override public void textureContentPromoted(SemanticTextureRegion r, ContentPromotion p, BorrowedByteWindow b) {
            if (recordExcludedIfNeeded(Kind.TEXTURE_CONTENT_PROMOTED, r, p, b)) return;
            if (p.changed()) observeTextureContent(r, p.resourceVersion());
            if (p.changed()) add(Kind.TEXTURE_CONTENT_PROMOTED, r, p,
                    captureTexture(r, b, ordinal, p.resourceVersion()));
            else add(Kind.TEXTURE_CONTENT_PROMOTED, r, p);
        }
        /** Accepts an already detached texture payload from the capture worker ingress. */
        public void textureContentPromotedBytes(SemanticTextureRegion r, ContentPromotion p, byte[] bytes) {
            if (recordExcludedIfNeeded(Kind.TEXTURE_CONTENT_PROMOTED, r, p, bytes)) return;
            if (p.changed()) observeTextureContent(r, p.resourceVersion());
            if (p.changed()) add(Kind.TEXTURE_CONTENT_PROMOTED, r, p,
                    captureTextureBytes(r, bytes, ordinal, p.resourceVersion()));
            else add(Kind.TEXTURE_CONTENT_PROMOTED, r, p);
        }
        @Override public void textureContentBorrowed(SemanticTextureRegion r, BorrowedByteWindow b, long v) {
            if (recordExcludedIfNeeded(Kind.TEXTURE_CONTENT_BORROWED, r, v, b)) return;
            observeTextureContent(r, v);
            add(Kind.TEXTURE_CONTENT_BORROWED, r, v, captureTexture(r, b, ordinal, v));
        }
        /** Accepts an already detached borrowed texture payload from the capture worker ingress. */
        public void textureContentBorrowedBytes(SemanticTextureRegion r, long v, byte[] bytes) {
            if (recordExcludedIfNeeded(Kind.TEXTURE_CONTENT_BORROWED, r, v, bytes)) return;
            observeTextureContent(r, v);
            add(Kind.TEXTURE_CONTENT_BORROWED, r, v, captureTextureBytes(r, bytes, ordinal, v));
        }

        private void observeTextureContent(SemanticTextureRegion region, long version) {
            SemanticResourceDescriptor descriptor = generation.descriptor(region.texture());
            if (descriptor instanceof SemanticResourceDescriptor.Texture texture) {
                generation.contentObserved(region, texture, version);
            } else {
                generationFailure = "GENERATION_TEXTURE_DESCRIPTOR_UNAVAILABLE: " + region.texture();
                if (active) reject(generationFailure);
            }
        }

        /** Adds a run of ordinary draw markers without creating one queue item per draw. */
        /** Records a normal-mode primitive draw run produced by the capture ingress. */
        public void drawDeferredCount(int count) {
            if (count < 0) throw new IllegalArgumentException("negative deferred draw count");
            addDeferredDrawRun(count);
        }

        /** Adds a draw packet captured at the callback boundary for full observation mode. */
        /** Records a high-observation draw packet produced by the capture ingress. */
        public void drawCaptured(SemanticDrawPacket packet) {
            add(Kind.DRAW, Objects.requireNonNull(packet, "packet"));
        }

        /** Records an indirect draw packet produced by the capture ingress. */
        public void indirectCaptured(SemanticIndirectDrawPacket packet) {
            add(Kind.INDIRECT_DRAW, Objects.requireNonNull(packet, "packet"));
        }
        @Override public void resourceCopied(SemanticContentSlice s, SemanticContentSlice d, long v) { add(Kind.RESOURCE_COPIED, s, d, v); }
        @Override public void resourceContentCopied(SemanticContentSlice s, SemanticContentSlice d, ContentPromotion p) { add(Kind.RESOURCE_CONTENT_COPIED, s, d, p); }
        @Override public void resourceExternallyModified(SemanticResourceId id, long v) { add(Kind.RESOURCE_EXTERNALLY_MODIFIED, id, v); }
        @Override public void colorCleared(SemanticTextureRegion r, float a, float b, float c, float d, long v) { add(Kind.COLOR_CLEARED, r, a, b, c, d, v); }
        @Override public void colorAndDepthCleared(SemanticTextureRegion c, float r, float g, float b, float a, SemanticTextureRegion d, double depth, boolean regional, int x, int y, int w, int h, long cv, long dv) { add(Kind.COLOR_DEPTH_CLEARED, c, r, g, b, a, d, depth, regional, x, y, w, h, cv, dv); }
        @Override public void depthCleared(SemanticTextureRegion r, double d, long v) { add(Kind.DEPTH_CLEARED, r, d, v); }
        @Override public void bufferToTextureCopied(SemanticBufferSlice s, int x, int y, int w, int h, SemanticTextureRegion d, long v) { add(Kind.BUFFER_TO_TEXTURE_COPIED, s, x, y, w, h, d, v); }
        @Override public void textureToBufferCopied(SemanticTextureRegion s, SemanticBufferSlice d, long v) { add(Kind.TEXTURE_TO_BUFFER_COPIED, s, d, v); }
        @Override public void textureCopied(SemanticTextureRegion s, SemanticTextureRegion d, long v) { add(Kind.TEXTURE_COPIED, s, d, v); }
        @Override public void resourceClosed(SemanticResourceId id) { add(Kind.RESOURCE_CLOSED, id); }
        @Override public void resourceReleasedAfterSubmission(SemanticResourceId id) { add(Kind.RESOURCE_RELEASED_AFTER_SUBMISSION, id); }
        @Override public void transientSliceObserved(SemanticResourceId id, long o, long l, boolean m) { add(Kind.TRANSIENT_SLICE_OBSERVED, id, o, l, m); }
        @Override public void renderPassStarted(RenderPassState p) { add(Kind.RENDER_PASS_STARTED, p); }
        @Override public void renderTargetWritten(SemanticResourceId id, RenderTargetAspect a, int i, RenderTargetWriteOrigin o, long v) { add(Kind.RENDER_TARGET_WRITTEN, id, a, i, o, v); }
        @Override public void pipelineBound(PipelineState p) { add(Kind.PIPELINE_BOUND, p); }
        @Override public void vertexBufferBound(int s, SemanticResourceId id, long o, long l) { add(Kind.VERTEX_BUFFER_BOUND, s, id, o, l); }
        @Override public void vertexBufferUnbound(int s) { add(Kind.VERTEX_BUFFER_UNBOUND, s); }
        @Override public void indexBufferBound(SemanticResourceId id, SemanticDrawState.IndexEncoding e) { add(Kind.INDEX_BUFFER_BOUND, id, e); }
        @Override public void indexBufferUnbound(SemanticDrawState.IndexEncoding e) { add(Kind.INDEX_BUFFER_UNBOUND, e); }
        @Override public void uniformBound(String n, SemanticResourceId id, long o, long l) { add(Kind.UNIFORM_BOUND, n, id, o, l); }
        @Override public void dynamicUniformBound(String n, SemanticResourceId id, long o, long l) { add(Kind.DYNAMIC_UNIFORM_BOUND, n, id, o, l); }
        @Override public void textureBound(String n, SemanticResourceId t, SemanticResourceId s) { add(Kind.TEXTURE_BOUND, n, t, s); }
        @Override public void textureUnbound(String n) { add(Kind.TEXTURE_UNBOUND, n); }
        @Override public void scissorChanged(boolean e, int x, int y, int w, int h) { add(Kind.SCISSOR_CHANGED, e, x, y, w, h); }
        @Override public void draw(SemanticDrawState s, int b, int f, int e, int i, int fi, boolean ix, SemanticDrawState.IndexEncoding ie) {
            // The package always stores a compact marker. The immutable world draw list owns the
            // exact immutable draw fact; high observation resolves and compares it at seal time.
            // Keeping one representation prevents diagnostic mode from changing producer load.
            addDeferredDraw();
        }

        /**
         * Ordinary capture keeps the exact draw position but defers the nested binding graph to
         * the immutable world list.  The coordinator already records that compact source while
         * this callback is open; replay materializes one packet only when a consumer asks for it.
         */
        private void addDeferredDraw() {
            addDeferredDrawRun(1);
        }

        /** Appends one contiguous draw run while retaining one ordinal range for the whole run. */
        private void addDeferredDrawRun(int count) {
            if (count < 0) throw new IllegalArgumentException("negative deferred draw count");
            if (count == 0) return;
            long observed = observedOrdinal;
            observedOrdinal = Math.addExact(observedOrdinal, count);
            if (sealing) return;
            if ((active || awaitingSealBoundary) && commandIntervalClosed
                    && !allowedAfterCommandInterval(Kind.DRAW)) {
                recordExcluded(Kind.DRAW, observed);
                return;
            }
            if (!active) return;
            if (events.size() > MAXIMUM_PENDING_EVENTS - deferredDrawCount - count) {
                throw new IllegalStateException("semantic package event history exceeded bounded capacity: "
                        + MAXIMUM_PENDING_EVENTS);
            }
            if (deferredDrawRuns.size() > 0
                    && Math.addExact(deferredDrawRuns.ordinalAt(deferredDrawRuns.size() - 1),
                            deferredDrawRuns.countAt(deferredDrawRuns.size() - 1)) == ordinal) {
                deferredDrawRuns.incrementLastCount(count);
            } else {
                deferredDrawRuns.append(ordinal, count);
            }
            ordinal = Math.addExact(ordinal, count);
            deferredDrawCount = Math.addExact(deferredDrawCount, count);
            generation.commandObserved(Kind.DRAW, count);
        }
        @Override public void multiDraw(SemanticMultiDrawPacket packet) { add(Kind.MULTI_DRAW, packet); }
        @Override public void indirectDraw(SemanticDrawState s, SemanticResourceId c, long o, int n, boolean ix, SemanticDrawState.IndexEncoding ie) {
            add(Kind.INDIRECT_DRAW, new SemanticIndirectDrawPacket(
                    SemanticDrawPacket.capture(s, 0, 0, 0, 1, 0, ix, ie), c, o, n));
        }
        @Override public void indirectDraw(SemanticDrawState s, SemanticResourceId c, long o, int n, boolean ix, SemanticDrawState.IndexEncoding ie, List<SemanticDrawPacket> decoded) {
            add(Kind.INDIRECT_DRAW, new SemanticIndirectDrawPacket(
                    SemanticDrawPacket.capture(s, 0, 0, 0, 1, 0, ix, ie), c, o, n, decoded));
        }
        @Override public void indirectDraw(SemanticDrawState s, SemanticResourceId c, long o, int n, boolean ix,
                SemanticDrawState.IndexEncoding ie, List<SemanticDrawPacket> decoded, boolean complete) {
            add(Kind.INDIRECT_DRAW, new SemanticIndirectDrawPacket(
                    SemanticDrawPacket.capture(s, 0, 0, 0, 1, 0, ix, ie), c, o, n, decoded, complete));
        }
        @Override public void renderPassEnded() { add(Kind.RENDER_PASS_ENDED); }
        @Override public void presented(SemanticResourceId id, int w, int h) {
            generation.presented();
            add(Kind.PRESENTED, id, w, h);
        }
        @Override public void submitted(long i, long c) {
            generation.submitted();
            add(Kind.SUBMITTED, i, c);
            submissions.add(new Submission(i, c, ordinal - 1));
        }
        @Override public void timestampWritten(SemanticResourceId id, int i) { add(Kind.TIMESTAMP_WRITTEN, id, i); }
        @Override public void fenceAwaited(long i, long t, boolean c) { add(Kind.FENCE_AWAITED, i, t, c); }
        @Override public void commandSourceClosed(boolean d) { add(Kind.COMMAND_SOURCE_CLOSED, d); }

        private CapturedBytes captureBuffer(SemanticContentSlice slice, BorrowedByteWindow source,
                long eventOrdinal, long version) {
            PayloadKey key = new BufferPayloadKey(slice, version);
            CapturedBytes.PayloadStorage storage = payloadCache.get(key);
            if (storage == null) {
                if (sourceAssets != null) {
                    try {
                        // The promotion callback has already committed these bytes to the
                        // bounded store. Pin the resulting COW pages instead of copying the
                        // same payload a second time on the render thread.
                        storage = CapturedBytes.PayloadStorage.owned(sourceAssets.ownedSnapshot(slice), slice);
                    } catch (RuntimeException unavailable) {
                        // A source-store inconsistency is exceptional. Preserve exact replay
                        // semantics with the callback bytes and make the failure observable.
                        reject("PAYLOAD_SNAPSHOT_UNAVAILABLE: " + unavailable.getMessage());
                        storage = CapturedBytes.PayloadStorage.heap(CapturedBytes.copy(source));
                    }
                } else {
                    storage = CapturedBytes.PayloadStorage.heap(CapturedBytes.copy(source));
                }
                payloadCache.put(key, storage);
            } else if (storage.identity() instanceof OwnedSemanticAssets.OwnedView) {
                // A content version is immutable by contract; repeated callbacks for this key
                // must reuse the same pinned pages and never compare/copy them again.
            } else if (storage.identity() instanceof byte[] bytes && !CapturedBytes.matches(source, bytes)) {
                reject("PAYLOAD_VERSION_CONTENT_MISMATCH: " + key);
                storage = CapturedBytes.PayloadStorage.heap(CapturedBytes.copy(source));
                payloadCache.put(key, storage);
            }
            CapturedBytes payload = CapturedBytes.buffer(slice, storage, eventOrdinal, key);
            (active && !sealing ? capturedBytes : pendingCapturedBytes).add(payload);
            return payload;
        }

        private CapturedBytes captureBufferBytes(SemanticContentSlice slice, byte[] bytes,
                long eventOrdinal, long version) {
            Objects.requireNonNull(bytes, "bytes");
            PayloadKey key = new BufferPayloadKey(slice, version);
            CapturedBytes.PayloadStorage storage = payloadCache.get(key);
            if (storage == null) {
                // The ingress has already detached this exact callback payload before it reaches
                // the worker. Re-reading sourceAssets here would bind a historical event to a
                // later mutable page revision and make the independent audit fingerprint drift.
                // Keep the detached array directly: this is one ownership copy, not a second one.
                storage = CapturedBytes.PayloadStorage.heap(bytes);
                payloadCache.put(key, storage);
            }
            CapturedBytes payload = CapturedBytes.buffer(slice, storage, eventOrdinal, key);
            (active && !sealing ? capturedBytes : pendingCapturedBytes).add(payload);
            return payload;
        }

        private boolean recordExcludedIfNeeded(Kind kind, Object... values) {
            if (!(active && commandIntervalClosed && !allowedAfterCommandInterval(kind))) return false;
            long observed = observedOrdinal++;
            if (!sealing && active) recordExcluded(kind, observed, values);
            return true;
        }

        private void recordExcluded(Kind kind, long observed, Object... values) {
            excludedEventCount = Math.addExact(excludedEventCount, 1L);
            if (excludedEvents.size() < MAXIMUM_EXCLUDED_EVENT_SAMPLES) {
                // Compare only stable callback facts. Borrowed windows and detached payloads
                // are ownership transports and must not affect the independent boundary audit.
                Object[] normalized = SemanticEventFacts.excludedValues(kind, values);
                excludedEvents.add(new ExcludedEvent(observed, kind,
                        SemanticEventFacts.fingerprint(
                                SemanticEventFacts.excludedFactKind(kind, factKind(kind, normalized), normalized),
                                normalized)));
            }
        }

        private static Object[] factValues(Kind kind, Object[] values) {
            if (values.length > 1 && values[1] instanceof ContentPromotion promotion
                    && !promotion.changed()
                    && (kind == Kind.RESOURCE_CONTENT_PROMOTED || kind == Kind.TEXTURE_CONTENT_PROMOTED)) {
                return new Object[] { values[0], values[1] };
            }
            return values;
        }

        private static Kind factKind(Kind kind, Object... values) {
            if (values.length > 1 && values[1] instanceof ContentPromotion promotion
                    && !promotion.changed()) {
                if (kind == Kind.RESOURCE_CONTENT_PROMOTED) return Kind.RESOURCE_CONTENT_OBSERVED;
                if (kind == Kind.TEXTURE_CONTENT_PROMOTED) return Kind.TEXTURE_CONTENT_OBSERVED;
            }
            return kind;
        }

        private CapturedBytes captureTexture(SemanticTextureRegion region, BorrowedByteWindow source,
                long eventOrdinal, long version) {
            PayloadKey key = new TexturePayloadKey(region, version);
            CapturedBytes.PayloadStorage storage = payloadCache.get(key);
            if (storage == null) {
                if (sourceAssets != null) {
                    try {
                        SemanticResourceDescriptor descriptor = sourceAssets.descriptorForCapture(region.texture());
                        if (!(descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
                            throw new IllegalStateException("texture payload resource is not a texture");
                        }
                        List<SemanticContentSlice> rows = texturePayloadRows(region, texture);
                        storage = CapturedBytes.PayloadStorage.ownedRows(
                                sourceAssets.ownedViewForOwned(rows), rows, source.length());
                    } catch (RuntimeException unavailable) {
                        // A missing or partial row is an integrity failure. Keep the exact
                        // callback bytes only as a diagnostic fallback and reject the package;
                        // ordinary mode must never turn an unknown texture region into defaults.
                        reject("TEXTURE_PAYLOAD_SNAPSHOT_UNAVAILABLE: " + unavailable.getMessage());
                        storage = CapturedBytes.PayloadStorage.heap(CapturedBytes.copy(source));
                    }
                } else {
                    // A source store is unavailable only in isolated fixtures; retain the
                    // already-detached callback bytes and reject the package above when needed.
                    storage = CapturedBytes.PayloadStorage.heap(CapturedBytes.copy(source));
                }
                payloadCache.put(key, storage);
            } else if (storage.identity() instanceof byte[] bytes && !CapturedBytes.matches(source, bytes)) {
                reject("PAYLOAD_VERSION_CONTENT_MISMATCH: " + key);
                storage = CapturedBytes.PayloadStorage.heap(CapturedBytes.copy(source));
                payloadCache.put(key, storage);
            }
            CapturedBytes payload = new CapturedBytes(storage, null, region, eventOrdinal, key);
            (active && !sealing ? capturedBytes : pendingCapturedBytes).add(payload);
            return payload;
        }

        private CapturedBytes captureTextureBytes(SemanticTextureRegion region, byte[] bytes,
                long eventOrdinal, long version) {
            Objects.requireNonNull(bytes, "bytes");
            PayloadKey key = new TexturePayloadKey(region, version);
            CapturedBytes.PayloadStorage storage = payloadCache.get(key);
            if (storage == null) {
                storage = CapturedBytes.PayloadStorage.heap(bytes);
                payloadCache.put(key, storage);
            }
            CapturedBytes payload = new CapturedBytes(storage, null, region, eventOrdinal, key);
            (active && !sealing ? capturedBytes : pendingCapturedBytes).add(payload);
            return payload;
        }

        private static List<SemanticContentSlice> texturePayloadRows(SemanticTextureRegion region,
                SemanticResourceDescriptor.Texture texture) {
            int texelBytes = texture.format().byteSize();
            int rowBytes = Math.multiplyExact(region.width(), texelBytes);
            int rowStride = Math.multiplyExact(texture.mipWidth(region.mipLevel()), texelBytes);
            long firstRowOffset = Math.addExact(Math.multiplyExact((long)region.y(), rowStride),
                    Math.multiplyExact((long)region.x(), texelBytes));
            ArrayList<SemanticContentSlice> rows = new ArrayList<>(
                    Math.multiplyExact(region.layerCount(), region.height()));
            for (int layer = region.layer(); layer < region.layer() + region.layerCount(); ++layer) {
                int plane = texture.plane(region.mipLevel(), layer);
                for (int row = 0; row < region.height(); ++row) {
                    long offset = Math.addExact(firstRowOffset, Math.multiplyExact((long)row, rowStride));
                    rows.add(new SemanticContentSlice(region.texture(), plane, offset, rowBytes));
                }
            }
            return List.copyOf(rows);
        }

        private sealed interface PayloadKey permits BufferPayloadKey, TexturePayloadKey { }
        private record BufferPayloadKey(SemanticContentSlice slice, long version) implements PayloadKey { }
        private record TexturePayloadKey(SemanticTextureRegion region, long version) implements PayloadKey { }
    }
}
