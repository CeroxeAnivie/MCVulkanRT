package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
    private boolean closed;

    private SemanticFramePackage(SemanticWorldFrame world, List<Event> baselineEvents,
            List<Event> events,
            List<Submission> submissions, List<Rejection> rejections, List<ExcludedEvent> excludedEvents,
            long excludedEventCount,
            SemanticAssetView assets,
            List<CapturedBytes> capturedBytes, OwnershipProof ownership) {
        this.world = Objects.requireNonNull(world, "world");
        this.baselineEvents = List.copyOf(Objects.requireNonNull(baselineEvents, "baselineEvents"));
        this.events = List.copyOf(Objects.requireNonNull(events, "events"));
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
        validate();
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
        replayEvents(baselineEvents, target);
        replayEvents(events, target);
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
                SemanticDrawPacket packet = event.value(0, SemanticDrawPacket.class);
                target.draw(packet.stateView(), packet.baseVertex(), packet.firstElement(), packet.elementCount(),
                        packet.instanceCount(), packet.firstInstance(), packet.indexed(), packet.indexEncoding());
            }
            case MULTI_DRAW -> target.multiDraw(event.value(0, SemanticMultiDrawPacket.class));
            case INDIRECT_DRAW -> {
                SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                SemanticDrawPacket state = packet.state();
                target.indirectDraw(state.stateView(), packet.commandBuffer(), packet.offset(), packet.drawCount(),
                        state.indexed(), state.indexEncoding());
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
                && hasCurrentEvent(Kind.PRESENTED);
    }

    private boolean hasCurrentEvent(Kind kind) {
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
        long submitEvents = 0L;
        for (Event event : events) {
            if (event.ordinal() != expectedOrdinal++) {
                throw new IllegalArgumentException("semantic event ordinals are not contiguous");
            }
            if (event.kind() == Kind.SUBMITTED) ++submitEvents;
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
        closed = true;
        for (CapturedBytes bytes : capturedBytes) bytes.close();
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
        private final byte[] bytes;
        private final SemanticContentSlice slice;
        private final SemanticTextureRegion textureRegion;
        private final long eventOrdinal;
        private final Object key;
        private boolean closed;

        private CapturedBytes(byte[] bytes, SemanticContentSlice slice, SemanticTextureRegion textureRegion,
                long eventOrdinal, Object key) {
            this.bytes = Objects.requireNonNull(bytes, "bytes");
            this.slice = slice;
            this.textureRegion = textureRegion;
            this.eventOrdinal = eventOrdinal;
            this.key = Objects.requireNonNull(key, "key");
        }

        static CapturedBytes buffer(SemanticContentSlice slice, byte[] bytes, long eventOrdinal, Object key) {
            Objects.requireNonNull(slice, "slice");
            return new CapturedBytes(bytes, slice, null, eventOrdinal, key);
        }

        static CapturedBytes texture(SemanticTextureRegion region, byte[] bytes, long eventOrdinal, Object key) {
            Objects.requireNonNull(region, "region");
            return new CapturedBytes(bytes, null, region, eventOrdinal, key);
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
            return bytes.length;
        }

        public BorrowedByteWindow openWindow() {
            requireOpen();
            return BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer());
        }

        SemanticContentSlice slice() { return slice; }
        SemanticTextureRegion textureRegion() { return textureRegion; }
        long eventOrdinal() { return eventOrdinal; }
        byte[] storage() { return bytes; }
        Object key() { return key; }

        @Override
        public synchronized void close() {
            closed = true;
        }

        private void requireOpen() {
            if (closed) throw new IllegalStateException("captured semantic bytes are closed");
        }
    }

    /** Final-state view over base ownership plus immutable callback payloads. */
    private static final class CapturedAssetView implements SemanticAssetView, AutoCloseable {
        private final SemanticAssetView base;
        private final List<PayloadRange> ranges;
        private boolean closed;

        private CapturedAssetView(SemanticAssetView base, List<CapturedBytes> payloads,
                SemanticWorldFrame world, List<Event> baselineEvents, List<Event> events,
                boolean validateLifetimes) {
            this.base = Objects.requireNonNull(base, "base");
            ArrayList<Event> history = new ArrayList<>(baselineEvents.size() + events.size());
            history.addAll(baselineEvents);
            history.addAll(events);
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
        public long ownedBytes() {
            requireOpen();
            long total = base.ownedBytes();
            Set<byte[]> uniquePayloads = Collections.newSetFromMap(new IdentityHashMap<>());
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
            if (base instanceof AutoCloseable closeable) {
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
    public record Event(long ordinal, Kind kind, List<Object> values) {
        public Event {
            if (ordinal < 0L) throw new IllegalArgumentException("event ordinal must be non-negative");
            kind = Objects.requireNonNull(kind, "kind");
            values = List.copyOf(Objects.requireNonNull(values, "values"));
        }

        public <T> T value(int index, Class<T> type) {
            Objects.requireNonNull(type, "type");
            return type.cast(values.get(index));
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
        private static final boolean FULL_SEMANTIC_VALIDATION = HIGH_OBSERVATION
                || Boolean.getBoolean("mcvulkanrt.semantic.replay");
        private static final Logger OBSERVATION_LOGGER =
                LoggerFactory.getLogger("MCVulkanRT/G2Trace");
        private static final int MAXIMUM_RENDER_TARGET_CHECKPOINTS = 4096;
        private static final Set<Kind> ALWAYS_LOGGED_KINDS = Set.of(
                Kind.RESOURCE_CLOSED,
                Kind.RESOURCE_RELEASED_AFTER_SUBMISSION,
                Kind.RENDER_PASS_STARTED,
                Kind.RENDER_PASS_ENDED,
                Kind.PRESENTED,
                Kind.SUBMITTED,
                Kind.FENCE_AWAITED,
                Kind.COMMAND_SOURCE_CLOSED);
        private final List<Event> pendingEvents = new ArrayList<>();
        private final List<CapturedBytes> pendingCapturedBytes = new ArrayList<>();
        private List<Event> baselineEvents = List.of();
        private final List<Event> events = new ArrayList<>();
        private final List<Submission> submissions = new ArrayList<>();
        private final List<Rejection> rejections = new ArrayList<>();
        private static final int MAXIMUM_EXCLUDED_EVENT_SAMPLES = 256;
        private final List<ExcludedEvent> excludedEvents = new ArrayList<>();
        private final List<CapturedBytes> capturedBytes = new ArrayList<>();
        /** One heap copy per exact semantic range/version; event references remain independent. */
        private final Map<Object, byte[]> payloadCache = new java.util.HashMap<>();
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
        private long sequence = -1L;
        private boolean active;
        private boolean sealed;
        /**
         * World rendering ends before the native encoder submits.  Once this flag is set,
         * render-pass and draw events from hand/UI work are outside this package; terminal
         * resource retirement, presentation and submit evidence may still arrive before seal.
         */
        private boolean commandIntervalClosed;

        public void begin(long frameSequence) {
            if (frameSequence < 0L) throw new IllegalArgumentException("frame sequence must be non-negative");
            if (active) throw new IllegalStateException("semantic package builder is already active");
            sequence = frameSequence;
            List<Event> pendingHistory = List.copyOf(pendingEvents);
            baselineEvents = checkpointBaseline(pendingHistory);
            pendingEvents.clear();
            // The independent recorder retains the physical callback sequence, but applies the
            // same checkpoint projection when it is compared at seal.  This keeps the audit
            // independent without asking it to retain backend objects or payload bytes.
            // The independent audit keeps only the bounded checkpoint kinds from the pending
            // history. Passing the projected baseline count avoids coupling it to discarded
            // terminal events and lets the recorder roll its storage after every sealed frame.
            if (independentAudit != null) independentAudit.beginFrame(baselineEvents.size());
            ordinal = baselineEvents.size();
            observedOrdinal = ordinal;
            events.clear();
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
                payloadCache.putIfAbsent(payload.key(), payload.storage());
            }
            commandIntervalClosed = false;
            if (HIGH_OBSERVATION) java.util.Arrays.fill(eventCounts, 0L);
            active = true;
            sealed = false;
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
            List<SemanticContentSlice> requested;
            if (!FULL_SEMANTIC_VALIDATION) {
                // The performance capture path records immutable facts and terminal ownership only.  Ordered
                // replay coverage is an explicit integrity probe and must not execute on the
                // render thread during the performance run.
                requested = List.of();
            } else {
                try {
                    requested = requestedSlices(world, sourceAssets);
                } catch (RuntimeException failure) {
                    // A stale baseline or terminal attachment must reject this immutable package,
                    // never escape through the render thread and crash the host. The event history is
                    // retained for diagnosis, while the explicit rejection keeps complete() false.
                    reject("PACKAGE_SEAL_FAILED: " + failure.getMessage());
                    requested = List.of();
                }
            }
            ArrayList<SemanticContentSlice> baseRequested = new ArrayList<>(requested.size());
            for (SemanticContentSlice slice : requested) {
                boolean known = false;
                try {
                    known = sourceAssets.hasKnownContent(slice);
                } catch (IllegalStateException unavailable) {
                    // A closed source handle may still be fully represented by
                    // an immutable historical payload. Treat the live store as
                    // unknown and let the exact payload proof decide below.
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
            ArrayList<SemanticContentSlice> ownedRequested = new ArrayList<>(requested.size());
            for (SemanticContentSlice slice : requested) {
                try {
                    if (owned.hasKnownContent(slice)) ownedRequested.add(slice);
                    else reject("UNOWNED_CONTENT: " + slice);
                } catch (RuntimeException failure) {
                    reject("PAYLOAD_COVERAGE_FAILED: " + failure.getMessage());
                }
            }
            if (!commandIntervalClosed) {
                reject("COMMAND_INTERVAL_NOT_CLOSED");
            }
            if (!world.complete() && world.rejection() != null) reject(world.rejection());
            if (!events.stream().anyMatch(event -> event.kind() == Kind.SUBMITTED)) {
                reject("MISSING_TERMINAL_SUBMIT");
            }
            if (!events.stream().anyMatch(event -> event.kind() == Kind.PRESENTED)) {
                reject("MISSING_PRESENTATION");
            }
            if (independentAudit != null) {
                try {
                    SemanticFrameAudit.verifyEventSequence(baselineEvents, events,
                            independentAudit.currentFrameEvents());
                    SemanticFrameAudit.verifyEventFacts(baselineEvents, events,
                            independentAudit.currentFrameFacts());
                } catch (RuntimeException mismatch) {
                    reject("G1_G2_EVENT_SEQUENCE_MISMATCH: " + mismatch.getMessage());
                }
            }
            Set<byte[]> uniquePayloads = Collections.newSetFromMap(new IdentityHashMap<>());
            for (CapturedBytes payload : capturedBytes) uniquePayloads.add(payload.storage());
            OwnershipProof proof = new OwnershipProof(ownedRequested, owned.ownedBytes(), world.sequence(),
                    uniquePayloads.size(), capturedBytes.size());
            if (FULL_SEMANTIC_VALIDATION) validateDrawEvents(world);
            Map<CheckpointKey, RenderTargetCheckpoint> nextCheckpoints =
                    new java.util.HashMap<>(renderTargetCheckpoints);
            try {
                if (FULL_SEMANTIC_VALIDATION) {
                    DescriptorLookup checkpointDescriptors = descriptorLookup(sourceAssets);
                    boolean retainWrites = world.complete() && rejections.isEmpty();
                    applyCheckpointEvents(nextCheckpoints, baselineEvents, checkpointDescriptors, retainWrites);
                    applyCheckpointEvents(nextCheckpoints, events, checkpointDescriptors, retainWrites);
                    if (nextCheckpoints.size() > MAXIMUM_RENDER_TARGET_CHECKPOINTS) {
                        throw new IllegalStateException("render-target checkpoint capacity exceeded: "
                                + nextCheckpoints.size());
                    }
                }
            } catch (RuntimeException failure) {
                // A package that cannot establish new attachment facts must not publish them.
                // We still invalidate old proofs touched by this interval, so an incomplete
                // package cannot make a later frame read stale render-target content as valid.
                reject("RENDER_TARGET_CHECKPOINT_FAILED: " + failure.getMessage());
                nextCheckpoints = new java.util.HashMap<>(renderTargetCheckpoints);
                try {
                    if (!FULL_SEMANTIC_VALIDATION) throw failure;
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
            SemanticFramePackage result = new SemanticFramePackage(world, baselineEvents, events, submissions, rejections,
                    excludedEvents, excludedEventCount, owned, capturedBytes, proof);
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
            if (independentAudit != null) independentAudit.finishFrame();
            active = false;
            sealed = true;
            ordinal = 0L;
            observedOrdinal = 0L;
            excludedEventCount = 0L;
            return result;
        }

        /**
         * Closes the world command interval without sealing the package.  The native command
         * encoder submits later, so terminal events must remain admissible while subsequent
         * hand/UI render commands must not contaminate this world package.
         */
        public void closeCommandInterval() {
            if (!active) return;
            commandIntervalClosed = true;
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

        /** Enables the independent event recorder before the first command is observed. */
        public void attachIndependentAudit(SemanticEventSequenceRecorder audit) {
            Objects.requireNonNull(audit, "audit");
            if (active) throw new IllegalStateException("cannot attach audit during a semantic frame");
            if (independentAudit != null && independentAudit != audit) {
                throw new IllegalStateException("semantic package already has an independent audit");
            }
            independentAudit = audit;
        }

        private void validateDrawEvents(SemanticWorldFrame world) {
            int drawIndex = 0;
            for (Event event : events) {
                if (event.kind() == Kind.DRAW) {
                    if (drawIndex >= world.draws().size()) {
                        reject("DRAW_EVENT_COUNT_EXCEEDS_WORLD_SNAPSHOT index=" + drawIndex);
                        continue;
                    }
                    SemanticDrawPacket packet = event.value(0, SemanticDrawPacket.class);
                    if (!packetMatches(packet, world.draws().get(drawIndex))) {
                        reject("DRAW_EVENT_SNAPSHOT_MISMATCH draw=" + drawIndex);
                    }
                    ++drawIndex;
                } else if (event.kind() == Kind.MULTI_DRAW) {
                    SemanticMultiDrawPacket packet = event.value(0, SemanticMultiDrawPacket.class);
                    for (SemanticDrawPacket child : packet.draws()) {
                        if (drawIndex >= world.draws().size()
                                || !packetMatches(child, world.draws().get(drawIndex))) {
                            reject("MULTI_DRAW_SNAPSHOT_MISMATCH draw=" + drawIndex);
                        }
                        ++drawIndex;
                    }
                } else if (event.kind() == Kind.INDIRECT_DRAW) {
                    SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                    if (packet.decodedDraws().isEmpty() && packet.drawCount() != 0) {
                        reject("INDIRECT_DRAW_BYTES_NOT_DECODED drawCount=" + packet.drawCount());
                    }
                    for (SemanticDrawPacket decoded : packet.decodedDraws()) {
                        if (drawIndex >= world.draws().size()
                                || !packetMatches(decoded, world.draws().get(drawIndex))) {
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
                OwnedSemanticAssets sourceAssets) {
            ArrayList<SemanticContentSlice> result = new ArrayList<>();
            DescriptorLookup descriptors = descriptorLookup(sourceAssets);
            ReplayCoverage coverage = new ReplayCoverage(sourceAssets, renderTargetCheckpoints.values());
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
            if (!known) required.add(slice);
            return known;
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
            private final OwnedSemanticAssets sourceAssets;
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

            private ReplayCoverage(OwnedSemanticAssets sourceAssets,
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
            Map<SemanticResourceId, SemanticResourceDescriptor> historical = new java.util.HashMap<>();
            for (Event event : baselineEvents) recordDescriptor(historical, event);
            for (Event event : events) recordDescriptor(historical, event);
            return id -> {
                SemanticResourceDescriptor live = sourceAssets.descriptorForCaptureIfRetained(id);
                return live != null ? live : historical.get(id);
            };
        }

        private static void recordDescriptor(Map<SemanticResourceId, SemanticResourceDescriptor> descriptors,
                Event event) {
            if (event.kind() == Kind.RESOURCE_REGISTERED) {
                descriptors.put(event.value(0, SemanticResourceId.class),
                        event.value(1, SemanticResourceDescriptor.class));
            }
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

        private void add(Kind kind, Object... values) {
            long observed = observedOrdinal++;
            if (active && commandIntervalClosed && !allowedAfterCommandInterval(kind)) {
                // The host legitimately emits hand/UI work after LevelRenderer returns.  It is
                // not part of this world package and must be excluded rather than turning a
                // valid world capture into a false rejection.  Terminal resource and submit
                // evidence remains recorded below until the encoder closes.
                recordExcluded(kind, observed, values);
                return;
            }
            Event event = new Event(ordinal++, kind, List.of(values));
            List<Event> target = active ? events : pendingEvents;
            if (target.size() >= MAXIMUM_PENDING_EVENTS) {
                throw new IllegalStateException("semantic package event history exceeded bounded capacity: "
                        + MAXIMUM_PENDING_EVENTS);
            }
            target.add(event);
            if (HIGH_OBSERVATION) {
                eventCounts[kind.ordinal()] = Math.addExact(eventCounts[kind.ordinal()], 1L);
                if (shouldLog(kind, eventCounts[kind.ordinal()])) {
                    logEvent(event, eventCounts[kind.ordinal()]);
                }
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
            return count <= 4L || (count & (count - 1L)) == 0L;
        }

        private static boolean shouldLog(Kind kind, long count) {
            return ALWAYS_LOGGED_KINDS.contains(kind) || shouldSample(count);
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

        private static Event rebaseEvent(Event source, long ordinal) {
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
                return CapturedBytes.buffer(payload.slice(), payload.storage(), ordinal, payload.key());
            }
            return CapturedBytes.texture(payload.textureRegion(), payload.storage(), ordinal, payload.key());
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

        /** Adds the exact decoded indirect children to the just-emitted source packet. */
        public void enrichLastIndirectDraw(List<SemanticDrawPacket> decoded) {
            Objects.requireNonNull(decoded, "decoded");
            if (!active || events.isEmpty()) throw new IllegalStateException("no active indirect draw event");
            Event last = events.get(events.size() - 1);
            if (last.kind() != Kind.INDIRECT_DRAW) throw new IllegalStateException("last semantic event is not indirect draw");
            SemanticIndirectDrawPacket packet = last.value(0, SemanticIndirectDrawPacket.class)
                    .withDecodedDraws(decoded);
            events.set(events.size() - 1, new Event(last.ordinal(), last.kind(), List.of(packet)));
        }

        @Override public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor d) { add(Kind.RESOURCE_REGISTERED, id, d); }
        @Override public void resourceContentObserved(SemanticContentSlice s, ContentPromotion p) { add(Kind.RESOURCE_CONTENT_OBSERVED, s, p); }
        @Override public void resourceContentPromoted(SemanticContentSlice s, ContentPromotion p, BorrowedByteWindow b) {
            if (recordExcludedIfNeeded(Kind.RESOURCE_CONTENT_PROMOTED, s, p, b)) return;
            if (p.changed()) add(Kind.RESOURCE_CONTENT_PROMOTED, s, p,
                    captureBuffer(s, b, ordinal, p.resourceVersion()));
            else add(Kind.RESOURCE_CONTENT_PROMOTED, s, p);
        }
        @Override public void resourceContentBorrowed(SemanticContentSlice s, BorrowedByteWindow b, long v) {
            if (recordExcludedIfNeeded(Kind.RESOURCE_CONTENT_BORROWED, s, v, b)) return;
            add(Kind.RESOURCE_CONTENT_BORROWED, s, v, captureBuffer(s, b, ordinal, v));
        }
        @Override public void textureContentObserved(SemanticTextureRegion r, ContentPromotion p) { add(Kind.TEXTURE_CONTENT_OBSERVED, r, p); }
        @Override public void textureContentPromoted(SemanticTextureRegion r, ContentPromotion p, BorrowedByteWindow b) {
            if (recordExcludedIfNeeded(Kind.TEXTURE_CONTENT_PROMOTED, r, p, b)) return;
            if (p.changed()) add(Kind.TEXTURE_CONTENT_PROMOTED, r, p,
                    captureTexture(r, b, ordinal, p.resourceVersion()));
            else add(Kind.TEXTURE_CONTENT_PROMOTED, r, p);
        }
        @Override public void textureContentBorrowed(SemanticTextureRegion r, BorrowedByteWindow b, long v) {
            if (recordExcludedIfNeeded(Kind.TEXTURE_CONTENT_BORROWED, r, v, b)) return;
            add(Kind.TEXTURE_CONTENT_BORROWED, r, v, captureTexture(r, b, ordinal, v));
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
            add(Kind.DRAW, SemanticDrawPacket.capture(s, b, f, e, i, fi, ix, ie));
        }
        @Override public void multiDraw(SemanticMultiDrawPacket packet) { add(Kind.MULTI_DRAW, packet); }
        @Override public void indirectDraw(SemanticDrawState s, SemanticResourceId c, long o, int n, boolean ix, SemanticDrawState.IndexEncoding ie) {
            add(Kind.INDIRECT_DRAW, new SemanticIndirectDrawPacket(
                    SemanticDrawPacket.capture(s, 0, 0, 0, 1, 0, ix, ie), c, o, n));
        }
        @Override public void renderPassEnded() { add(Kind.RENDER_PASS_ENDED); }
        @Override public void presented(SemanticResourceId id, int w, int h) { add(Kind.PRESENTED, id, w, h); }
        @Override public void submitted(long i, long c) { add(Kind.SUBMITTED, i, c); submissions.add(new Submission(i, c, ordinal - 1)); }
        @Override public void timestampWritten(SemanticResourceId id, int i) { add(Kind.TIMESTAMP_WRITTEN, id, i); }
        @Override public void fenceAwaited(long i, long t, boolean c) { add(Kind.FENCE_AWAITED, i, t, c); }
        @Override public void commandSourceClosed(boolean d) { add(Kind.COMMAND_SOURCE_CLOSED, d); }

        private CapturedBytes captureBuffer(SemanticContentSlice slice, BorrowedByteWindow source,
                long eventOrdinal, long version) {
            PayloadKey key = new BufferPayloadKey(slice, version);
            byte[] bytes = payloadCache.get(key);
            if (bytes == null) {
                bytes = CapturedBytes.copy(source);
                payloadCache.put(key, bytes);
            } else if (!CapturedBytes.matches(source, bytes)) {
                reject("PAYLOAD_VERSION_CONTENT_MISMATCH: " + key);
                bytes = CapturedBytes.copy(source);
            }
            CapturedBytes payload = CapturedBytes.buffer(slice, bytes, eventOrdinal, key);
            (active ? capturedBytes : pendingCapturedBytes).add(payload);
            return payload;
        }

        private boolean recordExcludedIfNeeded(Kind kind, Object... values) {
            if (!(active && commandIntervalClosed && !allowedAfterCommandInterval(kind))) return false;
            recordExcluded(kind, observedOrdinal++, values);
            return true;
        }

        private void recordExcluded(Kind kind, long observed, Object... values) {
            excludedEventCount = Math.addExact(excludedEventCount, 1L);
            if (excludedEvents.size() < MAXIMUM_EXCLUDED_EVENT_SAMPLES) {
                // An unchanged promotion is intentionally represented as the corresponding
                // observation event.  The normal recorder does not retain the borrowed window
                // for that semantic form, so including it here would make the independent
                // boundary audit disagree even though both observers saw the same callback.
                Object[] normalized = factValues(kind, values);
                excludedEvents.add(new ExcludedEvent(observed, kind,
                        SemanticEventFacts.fingerprint(factKind(kind, normalized), normalized)));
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
            byte[] bytes = payloadCache.get(key);
            if (bytes == null) {
                bytes = CapturedBytes.copy(source);
                payloadCache.put(key, bytes);
            } else if (!CapturedBytes.matches(source, bytes)) {
                reject("PAYLOAD_VERSION_CONTENT_MISMATCH: " + key);
                bytes = CapturedBytes.copy(source);
            }
            CapturedBytes payload = CapturedBytes.texture(region, bytes, eventOrdinal, key);
            (active ? capturedBytes : pendingCapturedBytes).add(payload);
            return payload;
        }

        private sealed interface PayloadKey permits BufferPayloadKey, TexturePayloadKey { }
        private record BufferPayloadKey(SemanticContentSlice slice, long version) implements PayloadKey { }
        private record TexturePayloadKey(SemanticTextureRegion region, long version) implements PayloadKey { }
    }
}
