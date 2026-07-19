package top.ceroxe.mcvulkanrt.renderer;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Verifies that a reusable per-thread JFR event still publishes independent records. */
public final class SectionLifecycleFlightRecorderSelfTest {
    private static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.SectionLifecycle";

    private SectionLifecycleFlightRecorderSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path recordingPath = Files.createTempFile("mcvulkanrt-section-lifecycle-", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable(EVENT_NAME).withoutStackTrace();
            recording.start();
            SectionLifecycleFlightRecorder.reset();
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_SOURCE_CAPTURED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    new SectionKey(1, 2, 3),
                    101,
                    11L,
                    12L,
                    13L,
                    14,
                    15,
                    16L
            );
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_TLAS_BOUND,
                    SectionLifecycleFlightRecorder.SOURCE_VANILLA_COMPILE,
                    SectionLifecycleFlightRecorder.OUTCOME_STALE,
                    new SectionKey(-4, 5, -6),
                    201,
                    21L,
                    22L,
                    23L,
                    24,
                    25,
                    26L
            );
            recording.stop();
            recording.dump(recordingPath);
        }
        try {
            List<RecordedEvent> events = RecordingFile.readAllEvents(recordingPath).stream()
                    .filter(event -> EVENT_NAME.equals(event.getEventType().getName()))
                    .toList();
            require(events.size() == 2, "expected two independently committed lifecycle events");
            requireEvent(events.get(0), 1, 2, 3, 11L, 16L);
            requireEvent(events.get(1), -4, 5, -6, 21L, 26L);
        } finally {
            Files.deleteIfExists(recordingPath);
        }
    }

    private static void requireEvent(
            RecordedEvent event,
            int sectionX,
            int sectionY,
            int sectionZ,
            long generation,
            long value
    ) {
        require(event.getInt("sectionX") == sectionX, "sectionX was overwritten across event reuse");
        require(event.getInt("sectionY") == sectionY, "sectionY was overwritten across event reuse");
        require(event.getInt("sectionZ") == sectionZ, "sectionZ was overwritten across event reuse");
        require(event.getLong("generation") == generation, "generation was overwritten across event reuse");
        require(event.getLong("value") == value, "value was overwritten across event reuse");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
