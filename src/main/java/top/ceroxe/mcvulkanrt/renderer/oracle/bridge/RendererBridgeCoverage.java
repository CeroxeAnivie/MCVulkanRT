package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Mechanical coverage audit for a bridge timeline against its immutable manifest. */
public final class RendererBridgeCoverage {
    private RendererBridgeCoverage() {
    }

    public static Report evaluate(RendererBridgeManifest manifest, RendererBridgeTimeline timeline) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(timeline, "timeline");

        Map<Key, EnumSet<RendererBridgeManifest.Stage>> observedStages = new HashMap<>();
        Map<Key, EnumSet<RendererBridgeManifest.ArtifactKind>> observedArtifacts = new HashMap<>();
        Set<String> unexpectedEvents = new LinkedHashSet<>();
        for (RendererBridgeTimeline.Event event : timeline.events()) {
            RendererBridgeManifest.Capability capability;
            try {
                capability = manifest.capability(event.domain());
            } catch (IllegalArgumentException missing) {
                unexpectedEvents.add(event.domain() + ":" + event.scenarioId());
                continue;
            }
            if (!capability.ownsScenario(event.scenarioId())) {
                unexpectedEvents.add(event.domain() + ":" + event.scenarioId());
                continue;
            }
            Key key = new Key(event.domain(), event.scenarioId());
            observedStages.computeIfAbsent(key, ignored -> EnumSet.noneOf(RendererBridgeManifest.Stage.class))
                    .add(event.stage());
            EnumSet<RendererBridgeManifest.ArtifactKind> kinds = observedArtifacts.computeIfAbsent(
                    key, ignored -> EnumSet.noneOf(RendererBridgeManifest.ArtifactKind.class));
            for (RendererBridgeTimeline.EvidenceRef reference : event.evidence()) {
                kinds.add(reference.kind());
            }
        }

        List<MissingStage> missingStages = new ArrayList<>();
        List<MissingArtifact> missingArtifacts = new ArrayList<>();
        Map<RendererBridgeManifest.Domain, Integer> coveredScenarios = new LinkedHashMap<>();
        int requiredScenarioCount = 0;
        int completeScenarioCount = 0;
        for (RendererBridgeManifest.Capability capability : manifest.capabilities()) {
            int coveredInDomain = 0;
            for (String scenario : capability.scenarioIds()) {
                requiredScenarioCount++;
                Key key = new Key(capability.domain(), scenario);
                Set<RendererBridgeManifest.Stage> stages = observedStages.getOrDefault(
                        key, EnumSet.noneOf(RendererBridgeManifest.Stage.class));
                Set<RendererBridgeManifest.ArtifactKind> artifacts = observedArtifacts.getOrDefault(
                        key, EnumSet.noneOf(RendererBridgeManifest.ArtifactKind.class));
                boolean scenarioComplete = true;
                for (RendererBridgeManifest.Stage required : capability.requiredStages()) {
                    if (!stages.contains(required)) {
                        missingStages.add(new MissingStage(capability.domain(), scenario, required));
                        scenarioComplete = false;
                    }
                }
                for (RendererBridgeManifest.ArtifactKind required : capability.requiredArtifacts()) {
                    if (!artifacts.contains(required)) {
                        missingArtifacts.add(new MissingArtifact(capability.domain(), scenario, required));
                        scenarioComplete = false;
                    }
                }
                if (scenarioComplete) {
                    completeScenarioCount++;
                    coveredInDomain++;
                }
            }
            coveredScenarios.put(capability.domain(), coveredInDomain);
        }
        return new Report(
                timeline.captureComplete(),
                requiredScenarioCount,
                completeScenarioCount,
                missingStages,
                missingArtifacts,
                List.copyOf(unexpectedEvents),
                coveredScenarios
        );
    }

    private record Key(RendererBridgeManifest.Domain domain, String scenarioId) {
    }

    public record MissingStage(
            RendererBridgeManifest.Domain domain,
            String scenarioId,
            RendererBridgeManifest.Stage stage
    ) {
    }

    public record MissingArtifact(
            RendererBridgeManifest.Domain domain,
            String scenarioId,
            RendererBridgeManifest.ArtifactKind artifact
    ) {
    }

    public record Report(
            boolean captureComplete,
            int requiredScenarioCount,
            int completeScenarioCount,
            List<MissingStage> missingStages,
            List<MissingArtifact> missingArtifacts,
            List<String> unexpectedEvents,
            Map<RendererBridgeManifest.Domain, Integer> coveredScenarios
    ) {
        public Report {
            if (requiredScenarioCount < 0 || completeScenarioCount < 0
                    || completeScenarioCount > requiredScenarioCount) {
                throw new IllegalArgumentException("bridge coverage counters are invalid");
            }
            missingStages = List.copyOf(Objects.requireNonNull(missingStages, "missingStages"));
            missingArtifacts = List.copyOf(Objects.requireNonNull(missingArtifacts, "missingArtifacts"));
            unexpectedEvents = List.copyOf(Objects.requireNonNull(unexpectedEvents, "unexpectedEvents"));
            coveredScenarios = Map.copyOf(Objects.requireNonNull(coveredScenarios, "coveredScenarios"));
        }

        public boolean complete() {
            return captureComplete
                    && completeScenarioCount == requiredScenarioCount
                    && missingStages.isEmpty()
                    && missingArtifacts.isEmpty()
                    && unexpectedEvents.isEmpty();
        }

        public String summary() {
            return "bridgeCoverage{captureComplete=" + captureComplete
                    + ", scenarios=" + completeScenarioCount + "/" + requiredScenarioCount
                    + ", missingStages=" + missingStages.size()
                    + ", missingArtifacts=" + missingArtifacts.size()
                    + ", unexpected=" + unexpectedEvents.size() + "}";
        }
    }
}
