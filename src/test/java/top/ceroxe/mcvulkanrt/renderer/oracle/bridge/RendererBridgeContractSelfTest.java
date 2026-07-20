package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Dependency-free adversarial checks for the full pre-fix bridge contract. */
public final class RendererBridgeContractSelfTest {
    private static final String BASELINE_SHA = RendererBridgeBaseline.TARGET_JAR_SHA256;

    private RendererBridgeContractSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        manifestCoversEveryDeclaredDomainAndScenario();
        completeSyntheticTimelineRoundTripsAndCoversManifest();
        missingAndDroppedEvidenceFailClosed();
        rejectsEvidenceFromAnotherMinecraftBaseline();
        rejectsUnknownScenarioAndUnsafeArtifactPath();
        System.out.println("RendererBridgeContractSelfTest passed");
    }

    private static void manifestCoversEveryDeclaredDomainAndScenario() {
        RendererBridgeManifest manifest = RendererBridgeManifest.full();
        require(manifest.capabilities().size() == RendererBridgeManifest.Domain.values().length,
                "manifest must contain exactly one capability per bridge domain");
        int scenarios = 0;
        for (RendererBridgeManifest.Capability capability : manifest.capabilities()) {
            require(!capability.scenarioIds().isEmpty(), capability.domain() + " has no scenario families");
            require(capability.requiredStages().contains(RendererBridgeManifest.Stage.SOURCE_CAPTURE),
                    capability.domain() + " has no source bridge");
            require(capability.requiredStages().contains(RendererBridgeManifest.Stage.FAILURE_ARTIFACT),
                    capability.domain() + " has no failure bridge");
            scenarios += capability.scenarioIds().size();
        }
        require(scenarios >= 120, "full bridge catalog is unexpectedly narrow: scenarios=" + scenarios);
    }

    private static void completeSyntheticTimelineRoundTripsAndCoversManifest() throws IOException {
        RendererBridgeManifest manifest = RendererBridgeManifest.full();
        RendererBridgeTimeline timeline = fullSyntheticTimeline();
        RendererBridgeCoverage.Report coverage = RendererBridgeCoverage.evaluate(manifest, timeline);
        require(coverage.complete(), "synthetic bridge must cover its manifest: " + coverage.summary());

        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        RendererBridgeTimelineCodec.write(timeline, encoded);
        RendererBridgeTimeline decoded = RendererBridgeTimelineCodec.read(
                new ByteArrayInputStream(encoded.toByteArray()));
        require(decoded.equals(timeline), "bridge timeline codec must preserve every event and reference");
        require(RendererBridgeCoverage.evaluate(manifest, decoded).complete(),
                "decoded timeline must retain complete bridge coverage");
    }

    private static RendererBridgeTimeline fullSyntheticTimeline() {
        RendererBridgeManifest manifest = RendererBridgeManifest.full();
        RendererBridgeRecorder recorder = new RendererBridgeRecorder(
                manifest, "synthetic-full-bridge", BASELINE_SHA, RendererBridgeRecorder.DEFAULT_MAX_EVENTS);
        long frame = 0L;
        for (RendererBridgeManifest.Capability capability : manifest.capabilities()) {
            for (String scenario : capability.scenarioIds()) {
                boolean firstStage = true;
                for (RendererBridgeManifest.Stage stage : capability.requiredStages()) {
                    List<RendererBridgeTimeline.EvidenceRef> evidence = firstStage
                            ? evidenceFor(capability, scenario)
                            : List.of();
                    require(recorder.record(
                                    frame,
                                    frame,
                                    frame,
                                    capability.domain(),
                                    scenario,
                                    stage,
                                    "synthetic:" + capability.ownerBoundary(),
                                    Map.of("bridgeOnly", "true", "validation", "synthetic"),
                                    evidence),
                            "complete synthetic bridge must fit recorder capacity");
                    frame++;
                    firstStage = false;
                }
            }
        }
        return recorder.snapshot();
    }

    private static void missingAndDroppedEvidenceFailClosed() {
        RendererBridgeManifest manifest = RendererBridgeManifest.full();
        RendererBridgeManifest.Capability capability = manifest.capabilities().getFirst();
        String scenario = capability.scenarioIds().getFirst();
        RendererBridgeRecorder recorder = new RendererBridgeRecorder(
                manifest, "bounded", BASELINE_SHA, 1);
        require(recorder.record(
                        0L, 0L, 0L, capability.domain(), scenario,
                        RendererBridgeManifest.Stage.SOURCE_CAPTURE,
                        "owner", Map.of(), List.of()),
                "first bounded event must be accepted");
        require(!recorder.record(
                        1L, 1L, 1L, capability.domain(), scenario,
                        RendererBridgeManifest.Stage.FAILURE_ARTIFACT,
                        "owner", Map.of(), List.of()),
                "overflowing bounded event must be rejected");
        RendererBridgeTimeline timeline = recorder.snapshot();
        require(timeline.droppedEvents() == 1L && !timeline.captureComplete(),
                "dropped evidence must make capture incomplete");
        RendererBridgeCoverage.Report coverage = RendererBridgeCoverage.evaluate(manifest, timeline);
        require(!coverage.complete() && !coverage.missingStages().isEmpty(),
                "partial capture must report missing bridge stages");
    }

    private static void rejectsEvidenceFromAnotherMinecraftBaseline() {
        RendererBridgeTimeline timeline = new RendererBridgeTimeline(
                RendererBridgeTimeline.FORMAT_VERSION,
                "wrong-baseline", "0".repeat(64), 0L, List.of());
        require(expectFailure(() -> RendererBridgeBaseline.requireTarget(timeline))
                        instanceof IllegalArgumentException,
                "validator must not compare RT evidence against a different Minecraft baseline");
    }

    private static void rejectsUnknownScenarioAndUnsafeArtifactPath() {
        RendererBridgeManifest manifest = RendererBridgeManifest.full();
        RendererBridgeManifest.Capability capability = manifest.capabilities().getFirst();
        RendererBridgeRecorder recorder = new RendererBridgeRecorder(manifest, "invalid", BASELINE_SHA, 8);
        require(expectFailure(() -> recorder.record(
                        0L, 0L, 0L, capability.domain(), "unknown.scenario",
                        RendererBridgeManifest.Stage.SOURCE_CAPTURE,
                        "owner", Map.of(), List.of())) instanceof IllegalArgumentException,
                "recorder must reject scenarios outside their domain");
        require(expectFailure(() -> new RendererBridgeTimeline.EvidenceRef(
                        RendererBridgeManifest.ArtifactKind.SECTION_TRACE,
                        "MCRT", 4, 0L, BASELINE_SHA, "../escape.mcrt")) instanceof IllegalArgumentException,
                "artifact reference must not escape its root");
    }

    private static List<RendererBridgeTimeline.EvidenceRef> evidenceFor(
            RendererBridgeManifest.Capability capability,
            String scenario
    ) {
        List<RendererBridgeTimeline.EvidenceRef> evidence = new ArrayList<>();
        for (RendererBridgeManifest.ArtifactKind artifact : capability.requiredArtifacts()) {
            String identity = capability.domain() + ":" + scenario + ":" + artifact;
            evidence.add(new RendererBridgeTimeline.EvidenceRef(
                    artifact,
                    artifact.name(),
                    1,
                    identity.getBytes(StandardCharsets.UTF_8).length,
                    sha256(identity),
                    capability.domain().name().toLowerCase(java.util.Locale.ROOT)
                            + "/" + scenario + "/" + artifact.name().toLowerCase(java.util.Locale.ROOT) + ".bin"
            ));
        }
        return List.copyOf(evidence);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().withUpperCase().formatHex(
                    digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Exception expectFailure(ThrowingRunnable action) {
        try {
            action.run();
        } catch (Exception failure) {
            return failure;
        }
        throw new AssertionError("expected operation to fail");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
