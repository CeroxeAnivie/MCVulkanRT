package top.ceroxe.mcvulkanrt.integration.authority;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Mechanical schema and value test for the cold-path G7 smoke event. */
final class RtAssetPipelineJfrSelfTestCases {
    private static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.G7AssetPipeline";

    private RtAssetPipelineJfrSelfTestCases() {
    }

    static void assertRecorded(RtAssetCompilationPipelineSnapshot expected) {
        Path output = null;
        try (Recording recording = new Recording()) {
            recording.enable(EVENT_NAME).withThreshold(Duration.ZERO);
            recording.start();
            RtAssetPipelineJfrEvent.emit("self-test", expected);
            recording.stop();
            output = Files.createTempFile("mcvulkanrt-g7-event-", ".jfr");
            recording.dump(output);

            RecordedEvent event = RecordingFile.readAllEvents(output).stream()
                    .filter(candidate -> EVENT_NAME.equals(candidate.getEventType().getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(
                            "G7 aggregate JFR event was not recorded; verify the runtime property"
                    ));
            check("self-test".equals(event.getString("phase")), "G7 event phase");
            check(event.getLong("preflightAttempts") == expected.preflightAttempts(),
                    "G7 event preflight attempts");
            check(event.getLong("emptyLocalNoOps") == expected.preflightEmptyLocalNoOps(),
                    "G7 event empty local no-op count");
            check(event.getLong("emptyRemovalCaptures")
                            == expected.preflightEmptyRemovalCaptures(),
                    "G7 event empty removal count");
            check(event.getLong("compilerEmpty") == expected.compiler().empty(),
                    "G7 event compiler EMPTY count");
            check(event.getLong("readyDebt") == expected.readySectionDebt()
                            && event.getLong("activeResultLeases")
                            == expected.compiler().activeResultLeases()
                            && event.getLong("reservedResultBytes")
                            == expected.compiler().reservedResultBytes(),
                    "G7 event ownership debt");
            check(event.getInt("residentMeshes") == expected.residency().residentMeshes()
                            && event.getLong("retainedMeshBytes")
                            == expected.residency().retainedMeshBytes()
                            && event.getLong("evictionCompletions")
                            == expected.residency().evictionCompletions()
                            && event.getBoolean("residencyGateFailed")
                            == expected.residency().gateFailed(),
                    "G7 event Section residency evidence");
            check(event.getBoolean("gateFailed") == expected.gateFailed(),
                    "G7 event gate verdict");
        } catch (IOException failure) {
            throw new AssertionError("G7 aggregate JFR verification failed", failure);
        } finally {
            delete(output);
        }
    }

    private static void delete(Path output) {
        if (output == null) return;
        try {
            Files.deleteIfExists(output);
        } catch (IOException failure) {
            throw new AssertionError("temporary G7 JFR could not be deleted: " + output, failure);
        }
    }

    private static void check(boolean condition, String field) {
        if (!condition) throw new AssertionError(field + " diverged from the G7 snapshot");
    }
}
