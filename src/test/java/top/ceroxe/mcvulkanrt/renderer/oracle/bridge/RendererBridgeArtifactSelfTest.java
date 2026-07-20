package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Filesystem identity, integrity and atomic-publication checks for bridge evidence. */
public final class RendererBridgeArtifactSelfTest {
    private RendererBridgeArtifactSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        verifiesExternalArtifactLengthHashAndMetadataIdentity();
        timelineFilesPublishAtomicallyAndReplace();
        System.out.println("RendererBridgeArtifactSelfTest passed");
    }

    private static void verifiesExternalArtifactLengthHashAndMetadataIdentity() throws IOException {
        Path root = Files.createTempDirectory("mcvulkanrt-renderer-bridge-").toAbsolutePath().normalize();
        Path directory = root.resolve("evidence");
        Path artifact = directory.resolve("payload.bin");
        try {
            Files.createDirectory(directory);
            byte[] payload = "renderer-bridge-evidence".getBytes(StandardCharsets.UTF_8);
            Files.write(artifact, payload);
            RendererBridgeTimeline.EvidenceRef reference = new RendererBridgeTimeline.EvidenceRef(
                    RendererBridgeManifest.ArtifactKind.FAILURE_BUNDLE,
                    "test", 1, payload.length,
                    RendererBridgeArtifactVerifier.sha256(artifact),
                    "evidence/payload.bin");
            RendererBridgeTimeline.EvidenceRef created = RendererBridgeArtifactReferenceFactory.create(
                    root,
                    artifact,
                    RendererBridgeManifest.ArtifactKind.FAILURE_BUNDLE,
                    "test",
                    1
            );
            require(created.equals(reference),
                    "artifact reference factory must bind one exact length/hash identity");
            RendererBridgeArtifactVerifier.Verification verified =
                    RendererBridgeArtifactVerifier.verify(timelineWithEvidence(List.of(reference)), root);
            require(verified.artifactCount() == 1 && verified.verifiedBytes() == payload.length,
                    "artifact verifier must report exact verified payload size");

            RendererBridgeTimeline.EvidenceRef conflicting = new RendererBridgeTimeline.EvidenceRef(
                    RendererBridgeManifest.ArtifactKind.SECTION_TRACE,
                    "test", 1, payload.length,
                    reference.sha256(), reference.relativePath());
            require(expectFailure(() -> RendererBridgeArtifactVerifier.verify(
                            timelineWithEvidence(List.of(reference, conflicting)), root)) instanceof IOException,
                    "same artifact path must not accept conflicting metadata");
        } finally {
            Files.deleteIfExists(artifact);
            Files.deleteIfExists(directory);
            Files.deleteIfExists(root);
        }
    }

    private static void timelineFilesPublishAtomicallyAndReplace() throws IOException {
        Path root = Files.createTempDirectory("mcvulkanrt-renderer-bridge-files-")
                .toAbsolutePath().normalize();
        Path target = root.resolve("capture.mcbr");
        try {
            RendererBridgeTimeline first = timelineWithEvidence(List.of());
            RendererBridgeTimelineFiles.writeAtomically(first, target);
            require(RendererBridgeTimelineFiles.read(target).equals(first),
                    "atomic timeline publication must preserve the first capture");

            RendererBridgeTimeline replacement = new RendererBridgeTimeline(
                    first.formatVersion(), "replacement", first.baselineSha256(),
                    first.droppedEvents(), first.events());
            RendererBridgeTimelineFiles.writeAtomically(replacement, target);
            require(RendererBridgeTimelineFiles.read(target).equals(replacement),
                    "atomic timeline publication must replace an older capture completely");
            try (java.util.stream.Stream<Path> children = Files.list(root)) {
                require(children.count() == 1L,
                        "successful atomic publication must not leave temporary siblings");
            }
        } finally {
            Files.deleteIfExists(target);
            Files.deleteIfExists(root);
        }
    }

    private static RendererBridgeTimeline timelineWithEvidence(
            List<RendererBridgeTimeline.EvidenceRef> evidence
    ) {
        RendererBridgeManifest.Capability capability =
                RendererBridgeManifest.full().capabilities().getFirst();
        RendererBridgeTimeline.Event event = new RendererBridgeTimeline.Event(
                1L, 0L, 0L, 0L,
                capability.domain(), capability.scenarioIds().getFirst(),
                RendererBridgeManifest.Stage.SOURCE_CAPTURE,
                "owner", Map.of(), evidence);
        return new RendererBridgeTimeline(
                RendererBridgeTimeline.FORMAT_VERSION,
                "artifact-verification", RendererBridgeBaseline.TARGET_JAR_SHA256,
                0L, List.of(event));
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
