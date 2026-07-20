package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Standalone no-client validator for one full renderer bridge timeline and its artifacts. */
public final class RendererBridgeTimelineValidator {
    private RendererBridgeTimelineValidator() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException(
                    "usage: RendererBridgeTimelineValidator <absolute-timeline.mcbr> <absolute-artifact-root>");
        }
        Path timelinePath = absoluteFile(Path.of(args[0]), "timeline");
        Path artifactRoot = absoluteDirectory(Path.of(args[1]), "artifact root");
        RendererBridgeTimeline timeline;
        try (InputStream input = Files.newInputStream(timelinePath)) {
            timeline = RendererBridgeTimelineCodec.read(input);
        }
        RendererBridgeBaseline.requireTarget(timeline);
        RendererBridgeArtifactVerifier.Verification verified =
                RendererBridgeArtifactVerifier.verify(timeline, artifactRoot);
        RendererBridgeCoverage.Report coverage = RendererBridgeCoverage.evaluate(
                RendererBridgeManifest.full(), timeline);
        if (!coverage.complete()) {
            throw new IllegalStateException("renderer bridge evidence is incomplete: " + coverage.summary()
                    + ", firstMissingStage=" + firstOrNone(coverage.missingStages())
                    + ", firstMissingArtifact=" + firstOrNone(coverage.missingArtifacts())
                    + ", firstUnexpected=" + firstOrNone(coverage.unexpectedEvents()));
        }
        System.out.println("renderer bridge evidence accepted: " + coverage.summary()
                + ", artifacts=" + verified.artifactCount()
                + ", verifiedBytes=" + verified.verifiedBytes());
    }

    private static Path absoluteFile(Path path, String name) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        if (!path.isAbsolute() || !Files.isRegularFile(normalized)) {
            throw new IOException(name + " must be an existing absolute file: " + path);
        }
        return normalized;
    }

    private static Path absoluteDirectory(Path path, String name) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        if (!path.isAbsolute() || !Files.isDirectory(normalized)) {
            throw new IOException(name + " must be an existing absolute directory: " + path);
        }
        return normalized;
    }

    private static Object firstOrNone(java.util.List<?> values) {
        return values.isEmpty() ? "none" : values.getFirst();
    }
}
