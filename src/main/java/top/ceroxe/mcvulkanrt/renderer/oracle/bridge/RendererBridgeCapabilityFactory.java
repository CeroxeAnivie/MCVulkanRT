package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Shared construction invariants for declarative bridge catalogs. */
final class RendererBridgeCapabilityFactory {
    private RendererBridgeCapabilityFactory() {
    }

    static RendererBridgeManifest.Capability cpu(
            RendererBridgeManifest.Domain domain,
            String ownerBoundary,
            List<String> scenarios,
            RendererBridgeManifest.ArtifactKind... artifacts
    ) {
        return capability(
                domain,
                ownerBoundary,
                scenarios,
                stages(RendererBridgeManifest.Stage.VANILLA_REFERENCE,
                        RendererBridgeManifest.Stage.RT_CPU_PREUPLOAD),
                artifacts(artifacts)
        );
    }

    static RendererBridgeManifest.Capability capability(
            RendererBridgeManifest.Domain domain,
            String ownerBoundary,
            List<String> scenarios,
            Set<RendererBridgeManifest.Stage> stages,
            Set<RendererBridgeManifest.ArtifactKind> artifacts
    ) {
        EnumSet<RendererBridgeManifest.Stage> allStages = EnumSet.copyOf(stages);
        allStages.add(RendererBridgeManifest.Stage.SOURCE_CAPTURE);
        allStages.add(RendererBridgeManifest.Stage.FAILURE_ARTIFACT);
        EnumSet<RendererBridgeManifest.ArtifactKind> allArtifacts = EnumSet.copyOf(artifacts);
        allArtifacts.add(RendererBridgeManifest.ArtifactKind.FAILURE_BUNDLE);
        return new RendererBridgeManifest.Capability(
                domain, scenarios, allStages, allArtifacts, ownerBoundary);
    }

    static Set<RendererBridgeManifest.Stage> stages(RendererBridgeManifest.Stage... stages) {
        return Set.of(stages);
    }

    static Set<RendererBridgeManifest.ArtifactKind> artifacts(
            RendererBridgeManifest.ArtifactKind... artifacts
    ) {
        return Set.of(artifacts);
    }
}
