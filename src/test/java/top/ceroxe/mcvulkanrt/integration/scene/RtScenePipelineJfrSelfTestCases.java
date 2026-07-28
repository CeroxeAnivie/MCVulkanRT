package top.ceroxe.mcvulkanrt.integration.scene;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Mechanical schema and value test for the cold-path G8 smoke event. */
public final class RtScenePipelineJfrSelfTestCases {
    private static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.G8ScenePipeline";

    private RtScenePipelineJfrSelfTestCases() {
    }

    public static void assertRecorded(RtSceneGateSnapshot expected) {
        Path output = null;
        try (Recording recording = new Recording()) {
            recording.enable(EVENT_NAME).withThreshold(Duration.ZERO);
            recording.start();
            RtScenePipelineJfrEvent.emit("self-test", expected);
            recording.stop();
            output = Files.createTempFile("mcvulkanrt-g8-event-", ".jfr");
            recording.dump(output);

            RecordedEvent event = RecordingFile.readAllEvents(output).stream()
                    .filter(candidate -> EVENT_NAME.equals(candidate.getEventType().getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(
                            "G8 aggregate JFR event was not recorded; verify the runtime property"
                    ));
            check("self-test".equals(event.getString("phase")), "G8 event phase");
            check(event.getLong("acceptedRevision") == expected.acceptedSceneRevision(),
                    "G8 event accepted revision");
            check(event.getLong("transactionsAccepted") == expected.transactionsAccepted(),
                    "G8 event accepted transaction count");
            check(event.getLong("retryDeferredTicks") == expected.retryDeferredTicks()
                            && event.getLong("currentRetryBackoffNanos")
                            == expected.currentRetryBackoffNanos()
                            && event.getLong("maximumRetryBackoffNanos")
                            == expected.maximumRetryBackoffNanos(),
                    "G8 event retry backoff");
            check(event.getLong("openResultLeases") == expected.openResultLeases()
                            && event.getLong("pendingTextureUpdates")
                            == expected.pendingTextureUpdates()
                            && event.getLong("textureUpdateBackpressure")
                            == expected.textureUpdateBackpressure()
                            && event.getLong("staleTextureGenerations")
                            == expected.staleTextureGenerations()
                            && event.getLong("pendingResults") == expected.pendingResults()
                            && event.getLong("pendingRetirements") == expected.pendingRetirements(),
                    "G8 event ownership debt");
            check(event.getLong("upsertedMeshes") == expected.upsertedMeshes()
                            && event.getLong("upsertedInstances") == expected.upsertedInstances(),
                    "G8 event upsert counts");
            check(event.getInt("residentSectionMeshes") == expected.residentSectionMeshes()
                            && event.getInt("maximumResidentSectionMeshes")
                            == expected.maximumResidentSectionMeshes()
                            && event.getLong("retainedSectionMeshBytes")
                            == expected.retainedSectionMeshBytes()
                            && event.getLong("maximumRetainedSectionMeshBytes")
                            == expected.maximumRetainedSectionMeshBytes()
                            && event.getLong("residentMeshUpserts")
                            == expected.residentMeshUpserts()
                            && event.getLong("residentMeshReplacements")
                            == expected.residentMeshReplacements()
                            && event.getLong("residentMeshRemovals")
                            == expected.residentMeshRemovals()
                            && event.getLong("residentMeshRemovalMisses")
                            == expected.residentMeshRemovalMisses()
                            && event.getLong("residentMeshResets")
                            == expected.residentMeshResets(),
                    "G8 event Section mesh direct residency");
            check(event.getLong("applyMaximumNanos") == expected.applyMaximumNanos()
                            && event.getLong("applyWallMaximumNanos")
                            == expected.applyWallMaximumNanos(),
                    "G8 event apply latency");
            check(event.getString("lastFailureCode").equals(expected.lastFailureCode().name())
                            && event.getString("lastFailureType").equals(expected.lastFailureType())
                            && event.getString("lastFailureDetail").equals(expected.lastFailureDetail()),
                    "G8 event failure identity");
            check(event.getBoolean("gateFailed") == expected.gateFailed(),
                    "G8 event gate verdict");
        } catch (IOException failure) {
            throw new AssertionError("G8 aggregate JFR verification failed", failure);
        } finally {
            delete(output);
        }
    }

    private static void delete(Path output) {
        if (output == null) return;
        try {
            Files.deleteIfExists(output);
        } catch (IOException failure) {
            throw new AssertionError("temporary G8 JFR could not be deleted: " + output, failure);
        }
    }

    private static void check(boolean condition, String field) {
        if (!condition) throw new AssertionError(field + " diverged from the G8 snapshot");
    }
}
