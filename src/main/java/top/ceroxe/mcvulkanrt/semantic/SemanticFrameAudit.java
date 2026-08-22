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

    private static long count(List<SemanticFramePackage.Event> events, SemanticFramePackage.Kind kind) {
        return events.stream().filter(event -> event.kind() == kind).count();
    }

    public record Report(long baselineEvents, long baselineSubmissions, long frameEvents,
            long submissions, long directDraws, long indirectDraws, long ownedSlices,
            long ownedBytes, long rejections) {
    }
}
