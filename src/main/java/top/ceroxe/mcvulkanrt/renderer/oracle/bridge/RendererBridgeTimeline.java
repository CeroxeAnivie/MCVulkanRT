package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Compact cross-process index for renderer evidence produced across frames.
 *
 * <p>Large MCVS/MCRT/MCGB/MCFC/JFR payloads remain in their native codecs.
 * Timeline events reference those artifacts by portable relative path, size,
 * codec and SHA-256 so the bridge does not duplicate gigabytes of data or
 * silently bind evidence from a different workload generation.</p>
 */
public record RendererBridgeTimeline(
        int formatVersion,
        String sessionId,
        String baselineSha256,
        long droppedEvents,
        List<Event> events
) {
    public static final int FORMAT_VERSION = 1;
    private static final String SHA_256_PATTERN = "[0-9A-F]{64}";
    private static final int MAX_ATTRIBUTES = 64;
    private static final int MAX_EVIDENCE_PER_EVENT = 32;

    public RendererBridgeTimeline {
        if (formatVersion != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported renderer bridge timeline version: " + formatVersion);
        }
        sessionId = boundedText(sessionId, "sessionId", 256);
        baselineSha256 = sha256(baselineSha256, "baselineSha256");
        if (droppedEvents < 0L) {
            throw new IllegalArgumentException("droppedEvents must be non-negative");
        }
        events = List.copyOf(Objects.requireNonNull(events, "events"));
        long previousSequence = 0L;
        for (Event event : events) {
            if (event.sequence() <= previousSequence) {
                throw new IllegalArgumentException("event sequences must be strictly increasing");
            }
            if (droppedEvents == 0L && event.sequence() != previousSequence + 1L) {
                throw new IllegalArgumentException(
                        "complete capture event sequences must be contiguous from one");
            }
            previousSequence = event.sequence();
        }
    }

    public boolean captureComplete() {
        return droppedEvents == 0L;
    }

    public record Event(
            long sequence,
            long frameSequence,
            long contentRevision,
            long generation,
            RendererBridgeManifest.Domain domain,
            String scenarioId,
            RendererBridgeManifest.Stage stage,
            String ownerKey,
            Map<String, String> attributes,
            List<EvidenceRef> evidence
    ) {
        public Event {
            if (sequence <= 0L || frameSequence < 0L || contentRevision < -1L || generation < -1L) {
                throw new IllegalArgumentException("event identities and revisions are outside their domains");
            }
            domain = Objects.requireNonNull(domain, "domain");
            scenarioId = boundedText(scenarioId, "scenarioId", 128);
            stage = Objects.requireNonNull(stage, "stage");
            ownerKey = boundedText(ownerKey, "ownerKey", 512);
            attributes = immutableAttributes(attributes);
            evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
            if (evidence.size() > MAX_EVIDENCE_PER_EVENT) {
                throw new IllegalArgumentException("too many evidence references for one event");
            }
        }
    }

    public record EvidenceRef(
            RendererBridgeManifest.ArtifactKind kind,
            String codec,
            int codecVersion,
            long byteLength,
            String sha256,
            String relativePath
    ) {
        public EvidenceRef {
            kind = Objects.requireNonNull(kind, "kind");
            codec = boundedText(codec, "codec", 128);
            if (codecVersion <= 0 || byteLength < 0L) {
                throw new IllegalArgumentException("artifact codec version and byte length are outside their domains");
            }
            sha256 = RendererBridgeTimeline.sha256(sha256, "sha256");
            relativePath = portableRelativePath(relativePath);
        }
    }

    private static Map<String, String> immutableAttributes(Map<String, String> attributes) {
        Objects.requireNonNull(attributes, "attributes");
        if (attributes.size() > MAX_ATTRIBUTES) {
            throw new IllegalArgumentException("too many bridge event attributes");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : attributes.entrySet()) {
            String key = boundedText(entry.getKey(), "attribute key", 128);
            String value = boundedText(entry.getValue(), "attribute value", 4_096);
            if (sorted.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("duplicate bridge event attribute: " + key);
            }
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    private static String portableRelativePath(String value) {
        String text = boundedText(value, "relativePath", 1_024).replace('\\', '/');
        Path path;
        try {
            path = Path.of(text).normalize();
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("relativePath is invalid: " + text, invalid);
        }
        if (path.isAbsolute() || path.getNameCount() == 0 || path.startsWith("..")) {
            throw new IllegalArgumentException("relativePath must remain below the artifact root: " + text);
        }
        String normalized = path.toString().replace('\\', '/');
        if (normalized.equals(".") || normalized.startsWith("../") || normalized.contains("/../")) {
            throw new IllegalArgumentException("relativePath escapes the artifact root: " + text);
        }
        return normalized;
    }

    static String boundedText(String value, String name, int maximumCharacters) {
        Objects.requireNonNull(value, name);
        String normalized = value.strip();
        if (normalized.isEmpty() || normalized.length() > maximumCharacters) {
            throw new IllegalArgumentException(name + " must contain 1.." + maximumCharacters + " characters");
        }
        return normalized;
    }

    static String sha256(String value, String name) {
        String normalized = boundedText(value, name, 64).toUpperCase(Locale.ROOT);
        if (!normalized.matches(SHA_256_PATTERN)) {
            throw new IllegalArgumentException(name + " must be uppercase or lowercase SHA-256 hex");
        }
        return normalized;
    }
}
