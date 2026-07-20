package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable capability contract for every observation lane required before renderer fixes begin. */
public record RendererBridgeManifest(int formatVersion, List<Capability> capabilities) {
    public static final int FORMAT_VERSION = 1;
    private static final String ID_PATTERN = "[a-z0-9][a-z0-9._-]{0,95}";

    public RendererBridgeManifest {
        if (formatVersion != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported renderer bridge manifest version: " + formatVersion);
        }
        capabilities = List.copyOf(Objects.requireNonNull(capabilities, "capabilities"));
        EnumSet<Domain> domains = EnumSet.noneOf(Domain.class);
        Set<String> scenarios = new HashSet<>();
        for (Capability capability : capabilities) {
            if (!domains.add(capability.domain())) {
                throw new IllegalArgumentException("duplicate bridge domain: " + capability.domain());
            }
            for (String scenario : capability.scenarioIds()) {
                if (!scenarios.add(scenario)) {
                    throw new IllegalArgumentException("duplicate bridge scenario id: " + scenario);
                }
            }
        }
        EnumSet<Domain> missing = EnumSet.allOf(Domain.class);
        missing.removeAll(domains);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("manifest is missing required bridge domains: " + missing);
        }
    }

    public static RendererBridgeManifest full() {
        return Holder.FULL;
    }

    public Capability capability(Domain domain) {
        Objects.requireNonNull(domain, "domain");
        for (Capability capability : capabilities) {
            if (capability.domain() == domain) {
                return capability;
            }
        }
        throw new IllegalArgumentException("bridge domain is not registered: " + domain);
    }

    public Map<Domain, Capability> byDomain() {
        EnumMap<Domain, Capability> result = new EnumMap<>(Domain.class);
        for (Capability capability : capabilities) {
            result.put(capability.domain(), capability);
        }
        return Collections.unmodifiableMap(result);
    }

    public record Capability(
            Domain domain,
            List<String> scenarioIds,
            Set<Stage> requiredStages,
            Set<ArtifactKind> requiredArtifacts,
            String ownerBoundary
    ) {
        public Capability {
            domain = Objects.requireNonNull(domain, "domain");
            scenarioIds = validatedIds(scenarioIds, "scenarioIds");
            requiredStages = immutableEnumSet(requiredStages, "requiredStages");
            requiredArtifacts = immutableEnumSet(requiredArtifacts, "requiredArtifacts");
            ownerBoundary = requireText(ownerBoundary, "ownerBoundary");
            if (!requiredStages.contains(Stage.SOURCE_CAPTURE)
                    || !requiredStages.contains(Stage.FAILURE_ARTIFACT)) {
                throw new IllegalArgumentException(
                        domain + " must bridge source capture and failure artifacts");
            }
        }

        public boolean ownsScenario(String scenarioId) {
            return scenarioIds.contains(scenarioId);
        }
    }

    public enum Domain {
        BLOCK_STATE_SPACE,
        MODEL_VARIANT_RANDOMNESS,
        MULTIBLOCK_STRUCTURES,
        SPATIAL_BOUNDARIES,
        BULK_MUTATION,
        ASYNC_INTERLEAVINGS,
        CHUNK_LIFECYCLE,
        LIGHT_PROPAGATION,
        FLUID_DYNAMICS,
        TINT_AND_BIOME,
        FABRIC_FRAPI,
        RESOURCE_RELOAD,
        ANIMATED_MATERIAL,
        ALPHA_AND_TRANSLUCENCY,
        BREAKING_OVERLAY,
        BLOCK_ENTITY,
        DYNAMIC_SCENE,
        CAMERA_AND_ENVIRONMENT,
        GPU_RESOURCE_CHAIN,
        DYNAMIC_GBUFFER_AND_COLOR,
        TEMPORAL_PRESENTATION,
        LOSSLESS_PRECISION,
        PERFORMANCE_STABILITY,
        KNOWN_FAILURE_PROGRESSION
    }

    public enum Stage {
        SOURCE_CAPTURE,
        VANILLA_REFERENCE,
        RT_CPU_PREUPLOAD,
        GPU_UPLOAD,
        BLAS,
        TLAS,
        RT_SHADER,
        SEMANTIC_GBUFFER,
        FINAL_COLOR,
        PRESENTATION,
        PERFORMANCE,
        FAILURE_ARTIFACT
    }

    public enum ArtifactKind {
        BASELINE_MANIFEST,
        SECTION_SNAPSHOT,
        SECTION_TRACE,
        ORACLE_REPLAY,
        DYNAMIC_SCENE,
        BLOCK_ENTITY_TRACE,
        RESOURCE_MANIFEST,
        GPU_RESOURCE_SNAPSHOT,
        ACCELERATION_STRUCTURE_SNAPSHOT,
        GBUFFER,
        FORWARD_COLOR,
        PRESENTATION_TRACE,
        FLIGHT_RECORDING,
        PERFORMANCE_SUMMARY,
        FAILURE_BUNDLE
    }

    private static final class Holder {
        private static final RendererBridgeManifest FULL = RendererBridgeCatalog.create();
    }

    private static List<String> validatedIds(List<String> values, String name) {
        Objects.requireNonNull(values, name);
        if (values.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String value : values) {
            String id = requireText(value, name);
            if (!id.matches(ID_PATTERN)) {
                throw new IllegalArgumentException(name + " contains an invalid id: " + id);
            }
            if (!unique.add(id)) {
                throw new IllegalArgumentException(name + " contains a duplicate id: " + id);
            }
        }
        return List.copyOf(unique);
    }

    private static <E extends Enum<E>> Set<E> immutableEnumSet(Set<E> values, String name) {
        Objects.requireNonNull(values, name);
        if (values.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
        return Collections.unmodifiableSet(EnumSet.copyOf(values));
    }

    static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
