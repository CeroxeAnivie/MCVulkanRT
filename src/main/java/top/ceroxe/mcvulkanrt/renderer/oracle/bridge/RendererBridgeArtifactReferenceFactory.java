package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Creates portable, hash-bound references for artifacts emitted by existing codecs. */
public final class RendererBridgeArtifactReferenceFactory {
    private RendererBridgeArtifactReferenceFactory() {
    }

    public static RendererBridgeTimeline.EvidenceRef create(
            Path artifactRoot,
            Path artifact,
            RendererBridgeManifest.ArtifactKind kind,
            String codec,
            int codecVersion
    ) throws IOException {
        Objects.requireNonNull(artifactRoot, "artifactRoot");
        Objects.requireNonNull(artifact, "artifact");
        Path root = artifactRoot.toAbsolutePath().normalize();
        Path file = artifact.toAbsolutePath().normalize();
        if (!artifactRoot.isAbsolute() || !Files.isDirectory(root)) {
            throw new IOException("artifactRoot must be an existing absolute directory: " + artifactRoot);
        }
        if (!artifact.isAbsolute() || !file.startsWith(root) || !Files.isRegularFile(file)) {
            throw new IOException("artifact must be an existing file below artifactRoot: " + artifact);
        }
        Path realRoot = root.toRealPath();
        Path realFile = file.toRealPath();
        if (!realFile.startsWith(realRoot) || !Files.isRegularFile(realFile)) {
            throw new IOException("artifact resolves outside artifactRoot: " + artifact);
        }
        String relative = root.relativize(file).toString().replace('\\', '/');
        RendererBridgeArtifactVerifier.ArtifactIdentity identity =
                RendererBridgeArtifactVerifier.inspect(realFile);
        return new RendererBridgeTimeline.EvidenceRef(
                kind,
                codec,
                codecVersion,
                identity.byteLength(),
                identity.sha256(),
                relative
        );
    }
}
