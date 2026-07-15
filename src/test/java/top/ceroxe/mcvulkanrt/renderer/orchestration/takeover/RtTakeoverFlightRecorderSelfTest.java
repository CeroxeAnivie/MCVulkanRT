package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Set;

/** Locks the fixed-capacity indexing contract used by smoke-only causality capture. */
public final class RtTakeoverFlightRecorderSelfTest {
    private RtTakeoverFlightRecorderSelfTest() {
    }

    public static void main(String[] args) {
        mapsOneBasedEventsIntoBoundedRingSlots();
        rejectsInvalidRingCoordinates();
        dumpsExactlyOnceAtFirstFreshPresentationPerWorld();
        recordsOnlyAuthoritativeForegroundSectionsAcrossChunkAndSectionEdges();
        boundsAsyncDiagnosticBackpressureWithoutBlocking();
        System.out.println("RtTakeoverFlightRecorderSelfTest passed");
    }

    private static void mapsOneBasedEventsIntoBoundedRingSlots() {
        require(RtTakeoverFlightRecorder.ringSlot(1L, 64) == 0,
                "first event must use the first preallocated slot");
        require(RtTakeoverFlightRecorder.ringSlot(64L, 64) == 63,
                "capacity event must use the final preallocated slot");
        require(RtTakeoverFlightRecorder.ringSlot(65L, 64) == 0,
                "event after capacity must overwrite only the oldest ring slot");
    }

    private static void rejectsInvalidRingCoordinates() {
        expectIllegalArgument(() -> RtTakeoverFlightRecorder.ringSlot(0L, 64));
        expectIllegalArgument(() -> RtTakeoverFlightRecorder.ringSlot(1L, 0));
    }

    private static void dumpsExactlyOnceAtFirstFreshPresentationPerWorld() {
        RtTakeoverFlightRecorder recorder = new RtTakeoverFlightRecorder(true, 4);
        require(!recorder.shouldDumpFirstFreshPresentation("rejectVisualGate", true),
                "a successful stale-frame hold must not masquerade as a fresh presentation");
        require(!recorder.shouldDumpFirstFreshPresentation("presentFreshFrame", false),
                "a failed fresh presentation must not consume the one-shot diagnostic");
        require(recorder.shouldDumpFirstFreshPresentation("refreshFreshSharedFrame", true),
                "the first successful fresh shared-frame presentation must dump the takeover ring");
        require(!recorder.shouldDumpFirstFreshPresentation("presentFreshFrame", true),
                "later fresh presentations in the same world must not add render-thread I/O");

        recorder.reset();
        require(recorder.shouldDumpFirstFreshPresentation("presentFreshFrame", true),
                "a new world must get an independent first-presentation causality dump");
    }

    private static void recordsOnlyAuthoritativeForegroundSectionsAcrossChunkAndSectionEdges() {
        RtForegroundAdmissionFlightRecorder.Recorder recorder =
                new RtForegroundAdmissionFlightRecorder.Recorder(true, 16);
        SectionKey foreground = new SectionKey(4, 5, 6);
        SectionKey background = new SectionKey(9, 5, 9);
        recorder.observeVisibleAuthority(Set.of(foreground));
        recorder.recordChunk(new ChunkKey(4, 6), "chunkAdmission", "action=enqueue");
        recorder.recordSection(foreground, "cpuTicket", "generation=1");
        recorder.recordSection(background, "cpuTicket", "generation=2");

        var events = recorder.snapshotEvents();
        require(events.size() == 3, "recorder must keep only visible authority causality");
        require(events.get(0).stage().equals("visibleAuthority"), "visible publication must start the chain");
        require(events.get(1).stage().equals("chunkAdmission"), "chunk admission must map to its visible section");
        require(events.get(2).stage().equals("cpuTicket"), "CPU ticket must close the admission chain");
        require(events.stream().allMatch(event -> event.key().equals(foreground)),
                "background work must not consume first-front recorder capacity");
    }

    private static void boundsAsyncDiagnosticBackpressureWithoutBlocking() {
        RtTakeoverTimeline.AsyncDiagnosticSink sink = new RtTakeoverTimeline.AsyncDiagnosticSink(2);
        RtTakeoverTimeline.DiagnosticEntry first =
                new RtTakeoverTimeline.DiagnosticEntry(false, "first");
        RtTakeoverTimeline.DiagnosticEntry second =
                new RtTakeoverTimeline.DiagnosticEntry(true, "second");
        require(sink.offerWithoutConsumerForTest(first), "first diagnostic must enter the bounded queue");
        require(sink.offerWithoutConsumerForTest(second), "second diagnostic must fill the bounded queue");
        require(!sink.offerWithoutConsumerForTest(
                        new RtTakeoverTimeline.DiagnosticEntry(false, "overflow")),
                "a full diagnostic queue must drop instead of blocking its producer");
        require(sink.pending() == 2 && sink.dropped() == 1L,
                "queue pressure must expose exact pending and dropped counts");
        require(sink.pollForTest().equals(first) && sink.pollForTest().equals(second),
                "the single-consumer queue must preserve diagnostic order");
        expectIllegalArgument(() -> new RtTakeoverTimeline.AsyncDiagnosticSink(0));
        expectIllegalArgument(() -> sink.offerWithoutConsumerForTest(null));
        expectIllegalArgument(() -> new RtTakeoverTimeline.DiagnosticEntry(false, " "));
    }

    private static void expectIllegalArgument(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected validation boundary.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
