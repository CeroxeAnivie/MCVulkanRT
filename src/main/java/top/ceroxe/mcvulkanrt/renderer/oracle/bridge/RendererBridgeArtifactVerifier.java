package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Resolves and verifies every external artifact referenced by a bridge timeline. */
public final class RendererBridgeArtifactVerifier {
    private RendererBridgeArtifactVerifier() {
    }

    public static Verification verify(RendererBridgeTimeline timeline, Path artifactRoot) throws IOException {
        Objects.requireNonNull(timeline, "timeline");
        Objects.requireNonNull(artifactRoot, "artifactRoot");
        Path root = artifactRoot.toAbsolutePath().normalize();
        if (!artifactRoot.isAbsolute() || !Files.isDirectory(root)) {
            throw new IOException("bridge artifact root must be an existing absolute directory: " + artifactRoot);
        }
        Path realRoot = root.toRealPath();

        Map<String, RendererBridgeTimeline.EvidenceRef> verified = new LinkedHashMap<>();
        long verifiedBytes = 0L;
        for (RendererBridgeTimeline.Event event : timeline.events()) {
            for (RendererBridgeTimeline.EvidenceRef reference : event.evidence()) {
                RendererBridgeTimeline.EvidenceRef existing = verified.putIfAbsent(
                        reference.relativePath(), reference);
                if (existing != null) {
                    if (!existing.equals(reference)) {
                        throw new IOException("bridge artifact path has conflicting metadata: "
                                + reference.relativePath());
                    }
                    continue;
                }
                Path candidate = root.resolve(reference.relativePath()).normalize();
                if (!candidate.startsWith(root)) {
                    throw new IOException("bridge artifact escapes its root: " + candidate);
                }
                Path artifact;
                try {
                    artifact = candidate.toRealPath();
                } catch (IOException missing) {
                    throw new IOException("bridge artifact is missing: " + candidate, missing);
                }
                if (!artifact.startsWith(realRoot) || !Files.isRegularFile(artifact)) {
                    throw new IOException("bridge artifact escapes its root or is not a file: " + candidate);
                }
                ArtifactIdentity actual = inspect(artifact);
                if (actual.byteLength() != reference.byteLength()) {
                    throw new IOException("bridge artifact length mismatch: " + artifact
                            + ", expected=" + reference.byteLength()
                            + ", actual=" + actual.byteLength());
                }
                if (!actual.sha256().equals(reference.sha256())) {
                    throw new IOException("bridge artifact SHA-256 mismatch: " + artifact
                            + ", expected=" + reference.sha256() + ", actual=" + actual.sha256());
                }
                verifiedBytes = Math.addExact(verifiedBytes, actual.byteLength());
            }
        }
        return new Verification(verified.size(), verifiedBytes);
    }

    public static String sha256(Path path) throws IOException {
        return inspect(path).sha256();
    }

    static ArtifactIdentity inspect(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
        long byteLength = 0L;
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[64 * 1024];
            for (int read; (read = input.read(buffer)) >= 0; ) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                    byteLength = Math.addExact(byteLength, read);
                }
            }
        }
        return new ArtifactIdentity(
                byteLength,
                HexFormat.of().withUpperCase().formatHex(digest.digest()));
    }

    record ArtifactIdentity(long byteLength, String sha256) {
    }

    public record Verification(int artifactCount, long verifiedBytes) {
        public Verification {
            if (artifactCount < 0 || verifiedBytes < 0L) {
                throw new IllegalArgumentException("verified artifact counters must be non-negative");
            }
        }
    }
}
