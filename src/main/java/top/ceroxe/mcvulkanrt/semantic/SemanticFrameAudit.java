package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;
import java.util.Objects;
import java.nio.ByteOrder;

    /** Independent structural audit for a sealed semantic package. */
public final class SemanticFrameAudit {
    private SemanticFrameAudit() {
    }

    /**
     * Rechecks the package without consulting a backend projector.  This is intentionally a
     * separate consumer of the immutable event list, so a producer and a backend cannot share a
     * mutable counter and falsely prove event completeness.
     */
    public static Report verify(SemanticFramePackage frame) {
        Objects.requireNonNull(frame, "frame");
        List<SemanticFramePackage.Event> baseline = frame.baselineEvents();
        List<SemanticFramePackage.Event> events = frame.events();
        long expected = 0L;
        for (SemanticFramePackage.Event event : baseline) {
            if (event.ordinal() != expected++) throw new IllegalStateException("baseline ordinal gap");
        }
        long baselineSubmits = count(baseline, SemanticFramePackage.Kind.SUBMITTED);
        long submits = count(events, SemanticFramePackage.Kind.SUBMITTED);
        long draws = count(events, SemanticFramePackage.Kind.DRAW);
        long indirect = count(events, SemanticFramePackage.Kind.INDIRECT_DRAW);
        long flattenedDraws = 0L;
        for (SemanticFramePackage.Event event : events) {
            if (event.ordinal() != expected++) throw new IllegalStateException("frame ordinal gap");
            if (event.kind() == SemanticFramePackage.Kind.DRAW) {
                if (event.hasDeferredDrawMarker()) {
                    int drawIndex = event.deferredDrawMarkerIndex();
                    if (drawIndex < 0 || drawIndex >= frame.world().draws().size()) {
                        throw new IllegalStateException("deferred draw marker is outside world draw list");
                    }
                } else {
                    event.value(0, SemanticDrawPacket.class);
                }
                flattenedDraws = Math.addExact(flattenedDraws, 1L);
            } else if (event.kind() == SemanticFramePackage.Kind.MULTI_DRAW) {
                flattenedDraws = Math.addExact(flattenedDraws,
                        event.value(0, SemanticMultiDrawPacket.class).draws().size());
            } else if (event.kind() == SemanticFramePackage.Kind.INDIRECT_DRAW) {
                SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
                if (!packet.decodeComplete()) throw new IllegalStateException("indirect command decode is incomplete");
                flattenedDraws = Math.addExact(flattenedDraws, packet.decodedDraws().size());
            }
        }
        if (flattenedDraws != frame.world().draws().size()) {
            throw new IllegalStateException("draw event count is not exact: events=" + flattenedDraws
                    + " world=" + frame.world().draws().size());
        }
        verifyIndirectCommandBytes(frame);
        if (submits != frame.submissions().size() || submits != frame.world().submissions()) {
            throw new IllegalStateException("submission event count is not exact");
        }
        return new Report(baseline.size(), baselineSubmits, events.size(), submits, draws, indirect,
                frame.ownership().requestedSlices().size(), frame.ownership().ownedBytes(),
                frame.rejections().size());
    }

    /** Compares independently observed callback kinds with the complete package interval. */
    public static void verifyEventSequence(SemanticFramePackage frame,
            List<SemanticFramePackage.Kind> independentlyObservedKinds) {
        Objects.requireNonNull(frame, "frame");
        verifyEventSequence(frame.baselineEvents(), frame.events(), independentlyObservedKinds);
    }

    /** Compares event kinds before a builder has materialized the sealed package. */
    public static void verifyEventSequence(List<SemanticFramePackage.Event> baseline,
            List<SemanticFramePackage.Event> events,
            List<SemanticFramePackage.Kind> independentlyObservedKinds) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(independentlyObservedKinds, "independentlyObservedKinds");
        java.util.ArrayList<SemanticFramePackage.Kind> packaged = new java.util.ArrayList<>();
        for (SemanticFramePackage.Event event : baseline) packaged.add(event.kind());
        for (SemanticFramePackage.Event event : events) packaged.add(event.kind());
        if (!packaged.equals(List.copyOf(independentlyObservedKinds))) {
            int mismatch = 0;
            while (mismatch < packaged.size() && mismatch < independentlyObservedKinds.size()
                    && packaged.get(mismatch) == independentlyObservedKinds.get(mismatch)) mismatch++;
            throw new IllegalStateException("event sequence mismatch at index " + mismatch
                    + " packaged=" + packaged.size() + " observed=" + independentlyObservedKinds.size());
        }
    }

    /**
     * Compares callback parameters, not just callback kinds. Indirect packets include their
     * immutable decoded children, so this comparison covers both the physical command range and
     * every non-empty child draw fact observed from that range.
     */
    public static void verifyEventFacts(List<SemanticFramePackage.Event> baseline,
            List<SemanticFramePackage.Event> events, List<Long> independentlyObservedFacts) {
        verifyEventFacts(baseline, events, null, independentlyObservedFacts);
    }

    /**
     * Compares callback facts for a package whose direct draws may be represented by compact
     * deferred markers. The immutable world draw list is the source for those
     * markers; passing it here keeps high observation a verifier of the ordinary representation,
     * rather than requiring a second per-draw object stream.
     */
    public static void verifyEventFacts(List<SemanticFramePackage.Event> baseline,
            List<SemanticFramePackage.Event> events, SemanticWorldFrame world,
            List<Long> independentlyObservedFacts) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(independentlyObservedFacts, "independentlyObservedFacts");
        java.util.ArrayList<Long> expected = new java.util.ArrayList<>();
        java.util.ArrayList<SemanticFramePackage.Kind> expectedKinds = new java.util.ArrayList<>();
        int[] drawIndex = { 0 };
        for (SemanticFramePackage.Event event : baseline) {
            expected.add(fact(event, world, drawIndex));
            expectedKinds.add(event.kind());
        }
        for (SemanticFramePackage.Event event : events) {
            expected.add(fact(event, world, drawIndex));
            expectedKinds.add(event.kind());
        }
        boolean equal = expected.size() == independentlyObservedFacts.size();
        for (int index = 0; equal && index < expected.size(); ++index) {
            long observed = independentlyObservedFacts.get(index);
            equal = expected.get(index) == observed
                    || expectedKinds.get(index) == SemanticFramePackage.Kind.DRAW
                    && observed == SemanticEventFacts.fingerprint(SemanticFramePackage.Kind.DRAW);
        }
        if (!equal) {
            int mismatch = 0;
            while (mismatch < expected.size() && mismatch < independentlyObservedFacts.size()
                    && expected.get(mismatch).equals(independentlyObservedFacts.get(mismatch))) mismatch++;
            String packagedKind = flattenedKind(baseline, events, mismatch);
            long packagedFact = mismatch < expected.size() ? expected.get(mismatch) : Long.MIN_VALUE;
            long observedFact = mismatch < independentlyObservedFacts.size()
                    ? independentlyObservedFacts.get(mismatch) : Long.MIN_VALUE;
            throw new IllegalStateException("event parameter mismatch at index " + mismatch
                    + " packaged=" + expected.size() + " observed=" + independentlyObservedFacts.size()
                    + " kind=" + packagedKind + " packagedFact=" + packagedFact
                    + " observedFact=" + observedFact);
        }
    }

    /** Confirms that interval-boundary callbacks were accounted for by both observers. */
    public static void verifyExcludedEvents(List<SemanticFramePackage.ExcludedEvent> packagedSamples,
            long packagedCount, List<SemanticFramePackage.ExcludedEvent> observedSamples,
            long observedCount) {
        Objects.requireNonNull(packagedSamples, "packagedSamples");
        Objects.requireNonNull(observedSamples, "observedSamples");
        if (packagedCount != observedCount || !packagedSamples.equals(observedSamples)) {
            int mismatch = 0;
            while (mismatch < packagedSamples.size() && mismatch < observedSamples.size()
                    && packagedSamples.get(mismatch).equals(observedSamples.get(mismatch))) {
                mismatch++;
            }
            String detail;
            if (mismatch < packagedSamples.size() && mismatch < observedSamples.size()) {
                SemanticFramePackage.ExcludedEvent packaged = packagedSamples.get(mismatch);
                SemanticFramePackage.ExcludedEvent observed = observedSamples.get(mismatch);
                detail = "at index " + mismatch + " packaged=" + packaged
                        + " observed=" + observed;
            } else {
                detail = "firstMissingIndex=" + mismatch;
            }
            throw new IllegalStateException("excluded event evidence differs packagedCount=" + packagedCount
                    + " observedCount=" + observedCount + " packagedSamples=" + packagedSamples.size()
                    + " observedSamples=" + observedSamples.size() + " " + detail);
        }
    }

    private static String flattenedKind(List<SemanticFramePackage.Event> baseline,
            List<SemanticFramePackage.Event> events, int index) {
        if (index < baseline.size()) return baseline.get(index).kind().name();
        int frameIndex = index - baseline.size();
        return frameIndex >= 0 && frameIndex < events.size() ? events.get(frameIndex).kind().name() : "<missing>";
    }

    private static long fact(SemanticFramePackage.Event event) {
        return fact(event, null, new int[] { 0 });
    }

    private static long fact(SemanticFramePackage.Event event, SemanticWorldFrame world, int[] drawIndex) {
        if (event.hasDeferredDrawMarker()) {
            if (world == null) throw new IllegalStateException("deferred draw fact requires world draw list");
            int index = event.deferredDrawMarkerIndex();
            if (index < 0 || index >= world.draws().size()) {
                throw new IllegalStateException("deferred draw marker is outside world draw list: " + index);
            }
            ++drawIndex[0];
            return SemanticEventFacts.fingerprint(event.kind(),
                    SemanticDrawPacket.fromWorldDraw(world.draws().get(index)));
        }
        if (event.kind() == SemanticFramePackage.Kind.RESOURCE_CONTENT_PROMOTED
                && !event.value(1, ContentPromotion.class).changed()) {
            return SemanticEventFacts.fingerprint(SemanticFramePackage.Kind.RESOURCE_CONTENT_OBSERVED,
                    event.value(0, SemanticContentSlice.class), event.value(1, ContentPromotion.class));
        }
        if (event.kind() == SemanticFramePackage.Kind.TEXTURE_CONTENT_PROMOTED
                && !event.value(1, ContentPromotion.class).changed()) {
            return SemanticEventFacts.fingerprint(SemanticFramePackage.Kind.TEXTURE_CONTENT_OBSERVED,
                    event.value(0, SemanticTextureRegion.class), event.value(1, ContentPromotion.class));
        }
        return SemanticEventFacts.fingerprint(event);
    }

    private static long count(List<SemanticFramePackage.Event> events, SemanticFramePackage.Kind kind) {
        return events.stream().filter(event -> event.kind() == kind).count();
    }

    /** Independently decodes every sealed indirect range from package-owned bytes. */
    private static void verifyIndirectCommandBytes(SemanticFramePackage frame) {
        SemanticAssetView assets = frame.assets();
        for (SemanticFramePackage.Event event : frame.events()) {
            if (event.kind() != SemanticFramePackage.Kind.INDIRECT_DRAW) continue;
            SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
            if (!packet.decodeComplete()) throw new IllegalStateException("indirect command decode is incomplete");
            long stride = packet.state().indexed() ? 20L : 16L;
            long byteCount = Math.multiplyExact((long) packet.drawCount(), stride);
            SemanticContentSlice source = new SemanticContentSlice(packet.commandBuffer(), 0,
                    packet.offset(), byteCount);
            if (!assets.hasKnownContent(source)) throw new IllegalStateException("indirect command bytes are not owned");
            java.util.ArrayList<SemanticDrawPacket> expected = new java.util.ArrayList<>();
            for (int index = 0; index < packet.drawCount(); ++index) {
                long commandOffset = Math.multiplyExact((long) index, stride);
                long count = Integer.toUnsignedLong(assets.readIntKnown(source, commandOffset, ByteOrder.nativeOrder()));
                long instances = Integer.toUnsignedLong(assets.readIntKnown(source, commandOffset + 4L, ByteOrder.nativeOrder()));
                long first = Integer.toUnsignedLong(assets.readIntKnown(source, commandOffset + 8L, ByteOrder.nativeOrder()));
                long baseVertex = packet.state().indexed()
                        ? assets.readIntKnown(source, commandOffset + 12L, ByteOrder.nativeOrder()) : 0L;
                long firstInstance = packet.state().indexed()
                        ? Integer.toUnsignedLong(assets.readIntKnown(source, commandOffset + 16L, ByteOrder.nativeOrder()))
                        : Integer.toUnsignedLong(assets.readIntKnown(source, commandOffset + 12L, ByteOrder.nativeOrder()));
                if (count == 0L || instances == 0L) continue;
                if (count > Integer.MAX_VALUE || instances > Integer.MAX_VALUE || first > Integer.MAX_VALUE
                        || firstInstance > Integer.MAX_VALUE || baseVertex < Integer.MIN_VALUE
                        || baseVertex > Integer.MAX_VALUE) {
                    throw new IllegalStateException("indirect command field exceeds semantic range");
                }
                expected.add(SemanticDrawPacket.capture(packet.state().stateView(), Math.toIntExact(baseVertex),
                        Math.toIntExact(first), Math.toIntExact(count), Math.toIntExact(instances),
                        Math.toIntExact(firstInstance), packet.state().indexed(), packet.state().indexEncoding()));
            }
            if (!expected.equals(packet.decodedDraws())) {
                throw new IllegalStateException("sealed indirect decoded children differ from owned command bytes");
            }
        }
    }

    public record Report(long baselineEvents, long baselineSubmissions, long frameEvents,
            long submissions, long directDraws, long indirectDraws, long ownedSlices,
            long ownedBytes, long rejections) {
    }
}
