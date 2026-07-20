package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Thread-safe bounded ingress shared by headless, runtime, native and pixel bridges.
 *
 * <p>Overflow is fail-closed evidence: attempts continue to receive unique sequence
 * numbers, dropped events are counted, and the resulting timeline can never report
 * complete coverage. No renderer behavior depends on recorder admission.</p>
 */
public final class RendererBridgeRecorder implements RendererBridgeSink {
    public static final int DEFAULT_MAX_EVENTS = 131_072;

    private final RendererBridgeManifest manifest;
    private final String sessionId;
    private final String baselineSha256;
    private final int maximumEvents;
    private final List<RendererBridgeTimeline.Event> events;
    private long nextSequence;
    private long droppedEvents;

    public RendererBridgeRecorder(String sessionId, String baselineSha256) {
        this(RendererBridgeManifest.full(), sessionId, baselineSha256, DEFAULT_MAX_EVENTS);
    }

    public RendererBridgeRecorder(
            RendererBridgeManifest manifest,
            String sessionId,
            String baselineSha256,
            int maximumEvents
    ) {
        this.manifest = Objects.requireNonNull(manifest, "manifest");
        this.sessionId = RendererBridgeTimeline.boundedText(sessionId, "sessionId", 256);
        this.baselineSha256 = RendererBridgeTimeline.sha256(baselineSha256, "baselineSha256");
        if (maximumEvents <= 0 || maximumEvents > DEFAULT_MAX_EVENTS) {
            throw new IllegalArgumentException(
                    "maximumEvents must be in [1, " + DEFAULT_MAX_EVENTS + "]");
        }
        this.maximumEvents = maximumEvents;
        this.events = new ArrayList<>(Math.min(maximumEvents, 4_096));
    }

    public synchronized boolean record(
            long frameSequence,
            long contentRevision,
            long generation,
            RendererBridgeManifest.Domain domain,
            String scenarioId,
            RendererBridgeManifest.Stage stage,
            String ownerKey,
            Map<String, String> attributes,
            List<RendererBridgeTimeline.EvidenceRef> evidence
    ) {
        RendererBridgeManifest.Capability capability = manifest.capability(domain);
        if (!capability.ownsScenario(scenarioId)) {
            throw new IllegalArgumentException(
                    "scenario " + scenarioId + " does not belong to bridge domain " + domain);
        }
        long sequence = incrementNonNegative(nextSequence, "bridge event sequence");
        if (events.size() >= maximumEvents) {
            nextSequence = sequence;
            droppedEvents = incrementNonNegative(droppedEvents, "dropped event counter");
            return false;
        }
        RendererBridgeTimeline.Event event = new RendererBridgeTimeline.Event(
                sequence,
                frameSequence,
                contentRevision,
                generation,
                domain,
                scenarioId,
                stage,
                ownerKey,
                attributes,
                evidence
        );
        // Commit the identity only after validation; malformed producer data must not create
        // an unexplained sequence hole in an otherwise complete capture.
        nextSequence = sequence;
        events.add(event);
        return true;
    }

    @Override
    public boolean publish(RendererBridgeObservation observation) {
        Objects.requireNonNull(observation, "observation");
        return record(
                observation.frameSequence(),
                observation.contentRevision(),
                observation.generation(),
                observation.domain(),
                observation.scenarioId(),
                observation.stage(),
                observation.ownerKey(),
                observation.attributes(),
                observation.evidence()
        );
    }

    public synchronized RendererBridgeTimeline snapshot() {
        return new RendererBridgeTimeline(
                RendererBridgeTimeline.FORMAT_VERSION,
                sessionId,
                baselineSha256,
                droppedEvents,
                events
        );
    }

    public synchronized long attemptedEvents() {
        return nextSequence;
    }

    public synchronized long droppedEvents() {
        return droppedEvents;
    }

    private static long incrementNonNegative(long value, String name) {
        if (value == Long.MAX_VALUE) {
            throw new IllegalStateException(name + " exhausted");
        }
        return value + 1L;
    }
}
