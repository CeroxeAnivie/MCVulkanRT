package top.ceroxe.mcvulkanrt.integration.actor;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Mechanical schema and value check for the bounded-rate G11 actor aggregate. */
final class RtActorStateJfrSelfTest {
    private static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.G11ActorState";

    private RtActorStateJfrSelfTest() {
    }

    static void assertRecorded() {
        Path output = null;
        RtActorRenderStateOwner owner = new RtActorRenderStateOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        RtActorGateSnapshot expected = owner.gateSnapshot();
        try (Recording recording = new Recording()) {
            recording.enable(EVENT_NAME).withThreshold(Duration.ZERO);
            recording.start();
            RtActorStateJfrEvent.emit("self-test", expected);
            recording.stop();
            output = Files.createTempFile("mcvulkanrt-g11-actor-", ".jfr");
            recording.dump(output);
            RecordedEvent event = RecordingFile.readAllEvents(output).stream()
                    .filter(candidate -> EVENT_NAME.equals(candidate.getEventType().getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("G11 actor JFR event was not recorded"));
            check("self-test".equals(event.getString("phase")), "phase");
            check(event.getLong("observedTransitionToken") == 1L
                    && event.getLong("appliedTransitionToken") == 1L, "transition");
            check(event.getLong("levelEpoch") == 1L, "levelEpoch");
            check(event.getInt("activeEntityRecords") == 0, "entity records");
            check("NONE".equals(event.getString("firstFailureCode")), "failure code");
            check(!event.getBoolean("gateFailed"), "gate verdict");
        } catch (IOException failure) {
            throw new AssertionError("G11 actor JFR verification failed", failure);
        } finally {
            if (output != null) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException failure) {
                    throw new AssertionError("temporary actor JFR could not be deleted", failure);
                }
            }
        }
    }

    private static void check(boolean condition, String field) {
        if (!condition) throw new AssertionError("G11 actor JFR field diverged: " + field);
    }
}
