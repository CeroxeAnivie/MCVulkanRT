package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;
import java.util.Objects;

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
        for (SemanticFramePackage.Event event : events) {
            if (event.ordinal() != expected++) throw new IllegalStateException("frame ordinal gap");
            if (event.kind() == SemanticFramePackage.Kind.DRAW) {
                event.value(0, SemanticDrawPacket.class);
            } else if (event.kind() == SemanticFramePackage.Kind.MULTI_DRAW) {
                event.value(0, SemanticMultiDrawPacket.class);
            } else if (event.kind() == SemanticFramePackage.Kind.INDIRECT_DRAW) {
                event.value(0, SemanticIndirectDrawPacket.class);
            }
        }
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
     * Compares callback parameters, not just callback kinds. Derived indirect children are
     * validated separately against the owned command bytes, so this comparison covers the raw
     * physical indirect packet exactly as observed at the encoder boundary.
     */
    public static void verifyEventFacts(List<SemanticFramePackage.Event> baseline,
            List<SemanticFramePackage.Event> events, List<Long> independentlyObservedFacts) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(independentlyObservedFacts, "independentlyObservedFacts");
        java.util.ArrayList<Long> expected = new java.util.ArrayList<>();
        for (SemanticFramePackage.Event event : baseline) expected.add(fact(event));
        for (SemanticFramePackage.Event event : events) expected.add(fact(event));
        if (!expected.equals(List.copyOf(independentlyObservedFacts))) {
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
        if (event.kind() == SemanticFramePackage.Kind.INDIRECT_DRAW) {
            SemanticIndirectDrawPacket packet = event.value(0, SemanticIndirectDrawPacket.class);
            SemanticIndirectDrawPacket raw = new SemanticIndirectDrawPacket(packet.state(), packet.commandBuffer(),
                    packet.offset(), packet.drawCount());
            return SemanticEventFacts.fingerprint(event.kind(), raw);
        }
        return SemanticEventFacts.fingerprint(event);
    }

    private static long count(List<SemanticFramePackage.Event> events, SemanticFramePackage.Kind kind) {
        return events.stream().filter(event -> event.kind() == kind).count();
    }

    public record Report(long baselineEvents, long baselineSubmissions, long frameEvents,
            long submissions, long directDraws, long indirectDraws, long ownedSlices,
            long ownedBytes, long rejections) {
    }
}
