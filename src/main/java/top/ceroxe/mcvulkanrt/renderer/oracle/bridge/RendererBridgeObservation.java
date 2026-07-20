package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable value published through the bridge port before a timeline sequence is assigned. */
public record RendererBridgeObservation(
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
    public RendererBridgeObservation {
        if (frameSequence < 0L || contentRevision < -1L || generation < -1L) {
            throw new IllegalArgumentException("observation identities and revisions are outside their domains");
        }
        domain = Objects.requireNonNull(domain, "domain");
        scenarioId = RendererBridgeTimeline.boundedText(scenarioId, "scenarioId", 128);
        stage = Objects.requireNonNull(stage, "stage");
        ownerKey = RendererBridgeTimeline.boundedText(ownerKey, "ownerKey", 512);
        attributes = Map.copyOf(Objects.requireNonNull(attributes, "attributes"));
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
        /* Reuse the timeline event's complete bounds and canonicalization validation. */
        RendererBridgeTimeline.Event validated = new RendererBridgeTimeline.Event(
                1L, frameSequence, contentRevision, generation, domain, scenarioId,
                stage, ownerKey, attributes, evidence);
        attributes = validated.attributes();
        evidence = validated.evidence();
    }
}
