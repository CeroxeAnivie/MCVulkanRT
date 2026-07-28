package top.ceroxe.mcvulkanrt.integration.environment;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Mechanical schema and value check for the bounded-rate G11 aggregate event. */
final class RtFrameEnvironmentJfrSelfTest {
    private static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.G11FrameEnvironment";

    private RtFrameEnvironmentJfrSelfTest() {
    }

    static void assertRecorded() {
        Path output = null;
        RtFrameEnvironmentOwner owner = new RtFrameEnvironmentOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        RtFrameEnvironmentGateSnapshot expected = owner.gateSnapshot();
        try (Recording recording = new Recording()) {
            recording.enable(EVENT_NAME).withThreshold(Duration.ZERO);
            recording.start();
            RtFrameEnvironmentJfrEvent.emit("self-test", expected);
            recording.stop();
            output = Files.createTempFile("mcvulkanrt-g11-environment-", ".jfr");
            recording.dump(output);
            RecordedEvent event = RecordingFile.readAllEvents(output).stream()
                    .filter(candidate -> EVENT_NAME.equals(candidate.getEventType().getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("G11 aggregate JFR event was not recorded"));
            check("self-test".equals(event.getString("phase")), "phase");
            check(event.getLong("captureAttempts") == expected.captureAttempts(), "captureAttempts");
            check(event.getLong("observedTransitionToken") == 1L
                    && event.getLong("appliedTransitionToken") == 1L, "transition token");
            check(event.getLong("levelEpoch") == 1L, "level epoch");
            check(event.getString("firstFailureCode").equals("NONE"), "failure code");
            check(!event.getBoolean("gateFailed"), "gate verdict");
        } catch (IOException failure) {
            throw new AssertionError("G11 aggregate JFR verification failed", failure);
        } finally {
            if (output != null) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException failure) {
                    throw new AssertionError("temporary G11 JFR could not be deleted: " + output, failure);
                }
            }
        }
    }

    private static void check(boolean condition, String field) {
        if (!condition) throw new AssertionError("G11 JFR field diverged: " + field);
    }
}
