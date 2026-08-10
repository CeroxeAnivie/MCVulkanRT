package top.ceroxe.mcvulkanrt;

import java.util.Objects;

/** Selects the exact client-owned runtime surface enabled for a process. */
public enum RtClientRuntimeProfile {
    PRODUCTION,
    G7_ASSET_COMPILATION_ONLY,
    G6_SEMANTIC_ONLY,
    G5_SNAPSHOT_ONLY,
    G4_CONTENT_DEPENDENCY_ONLY,
    G3_REGISTRY_ONLY,
    G2_AUTHORITY_ONLY,
    G1_LIFECYCLE_ONLY,
    G0_REFERENCE_ONLY;

    public static final String SMOKE_GATE_STAGE_PROPERTY = "mcvulkanrt.smoke.gateStage";

    /**
     * Resolves the process profile once at Fabric initialization. An absent property is the
     * production contract; an explicit but unknown smoke stage fails closed so evidence from a
     * mislabeled process can never be accepted as a narrower Gate.
     */
    public static RtClientRuntimeProfile current() {
        String stage = System.getProperty(SMOKE_GATE_STAGE_PROPERTY);
        if (stage == null) return PRODUCTION;
        return switch (stage) {
            case "g0" -> G0_REFERENCE_ONLY;
            case "g1" -> G1_LIFECYCLE_ONLY;
            case "g2" -> G2_AUTHORITY_ONLY;
            case "g3" -> G3_REGISTRY_ONLY;
            case "g4" -> G4_CONTENT_DEPENDENCY_ONLY;
            case "g5" -> G5_SNAPSHOT_ONLY;
            case "g6" -> G6_SEMANTIC_ONLY;
            case "g7" -> G7_ASSET_COMPILATION_ONLY;
            default -> throw new IllegalArgumentException(
                    "Unsupported MCVulkanRT smoke gate stage: " + stage);
        };
    }

    /**
     * Runs the common reference audit and exactly one stage-owned runtime installer. Keeping this
     * decision in one testable boundary prevents a narrow Gate from allocating later owners before
     * its independent baseline is measured.
     */
    public void initialize(
            Runnable referenceAudit,
            Runnable lifecycleOnlyRuntime,
            Runnable authorityOnlyRuntime,
            Runnable registryOnlyRuntime,
            Runnable contentDependencyOnlyRuntime,
            Runnable snapshotOnlyRuntime,
            Runnable semanticOnlyRuntime,
            Runnable assetCompilationOnlyRuntime,
            Runnable productionRuntime
    ) {
        Objects.requireNonNull(referenceAudit, "referenceAudit").run();
        Objects.requireNonNull(lifecycleOnlyRuntime, "lifecycleOnlyRuntime");
        Objects.requireNonNull(authorityOnlyRuntime, "authorityOnlyRuntime");
        Objects.requireNonNull(registryOnlyRuntime, "registryOnlyRuntime");
        Objects.requireNonNull(contentDependencyOnlyRuntime, "contentDependencyOnlyRuntime");
        Objects.requireNonNull(snapshotOnlyRuntime, "snapshotOnlyRuntime");
        Objects.requireNonNull(semanticOnlyRuntime, "semanticOnlyRuntime");
        Objects.requireNonNull(assetCompilationOnlyRuntime, "assetCompilationOnlyRuntime");
        Objects.requireNonNull(productionRuntime, "productionRuntime");
        switch (this) {
            case G0_REFERENCE_ONLY -> {
                // G0 owns only the public API/SPI reference audit.
            }
            case G1_LIFECYCLE_ONLY -> lifecycleOnlyRuntime.run();
            case G2_AUTHORITY_ONLY -> authorityOnlyRuntime.run();
            case G3_REGISTRY_ONLY -> registryOnlyRuntime.run();
            case G4_CONTENT_DEPENDENCY_ONLY -> contentDependencyOnlyRuntime.run();
            case G5_SNAPSHOT_ONLY -> snapshotOnlyRuntime.run();
            case G6_SEMANTIC_ONLY -> semanticOnlyRuntime.run();
            case G7_ASSET_COMPILATION_ONLY -> assetCompilationOnlyRuntime.run();
            case PRODUCTION -> productionRuntime.run();
        }
    }

    /** Compatibility overload for host tests that predate the isolated G7 installer. */
    public void initialize(
            Runnable referenceAudit,
            Runnable lifecycleOnlyRuntime,
            Runnable authorityOnlyRuntime,
            Runnable registryOnlyRuntime,
            Runnable contentDependencyOnlyRuntime,
            Runnable snapshotOnlyRuntime,
            Runnable semanticOnlyRuntime,
            Runnable productionRuntime
    ) {
        initialize(
                referenceAudit,
                lifecycleOnlyRuntime,
                authorityOnlyRuntime,
                registryOnlyRuntime,
                contentDependencyOnlyRuntime,
                snapshotOnlyRuntime,
                semanticOnlyRuntime,
                () -> { },
                productionRuntime
        );
    }

    public boolean installsAuthorityHooks() {
        return this == G2_AUTHORITY_ONLY || this == G3_REGISTRY_ONLY
                || this == G4_CONTENT_DEPENDENCY_ONLY || this == G5_SNAPSHOT_ONLY
                || this == G6_SEMANTIC_ONLY
                || this == G7_ASSET_COMPILATION_ONLY
                || this == PRODUCTION;
    }

    public boolean installsProductionHooks() {
        return this == PRODUCTION;
    }
}
