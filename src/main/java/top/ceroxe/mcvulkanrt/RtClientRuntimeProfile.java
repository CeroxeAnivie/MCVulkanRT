package top.ceroxe.mcvulkanrt;

import java.util.Objects;

/** Selects one of the three runtime surfaces in the capture-first architecture. */
public enum RtClientRuntimeProfile {
    G6_WORLD_COMPOSITION,
    G5_PROVIDER_ONLY,
    CAPTURE_ONLY;

    public static final String SMOKE_GATE_STAGE_PROPERTY = "mcvulkanrt.smoke.gateStage";

    /**
     * G0-G4 are evidence levels over the same capture-only process surface. They must not revive
     * the retired authority/registry/snapshot owners merely because the smoke label changes.
     */
    public static RtClientRuntimeProfile current() {
        String stage = System.getProperty(SMOKE_GATE_STAGE_PROPERTY);
        if (stage == null) return G6_WORLD_COMPOSITION;
        return switch (stage) {
            case "g0", "g1", "g2", "g3", "g4" -> CAPTURE_ONLY;
            case "g5" -> G5_PROVIDER_ONLY;
            case "g6" -> G6_WORLD_COMPOSITION;
            default -> throw new IllegalArgumentException(
                    "Unsupported MCVulkanRT smoke gate stage: " + stage);
        };
    }

    /** Runs the common API audit and exactly one capture-first owner topology. */
    public void initialize(
            Runnable referenceAudit,
            Runnable providerRuntime,
            Runnable worldCompositionRuntime
    ) {
        Objects.requireNonNull(referenceAudit, "referenceAudit").run();
        Objects.requireNonNull(providerRuntime, "providerRuntime");
        Objects.requireNonNull(worldCompositionRuntime, "worldCompositionRuntime");
        switch (this) {
            case CAPTURE_ONLY -> {
                // G0-G4 own capture/compiler workers selected by explicit capture-first switches.
            }
            case G5_PROVIDER_ONLY -> providerRuntime.run();
            case G6_WORLD_COMPOSITION -> worldCompositionRuntime.run();
        }
    }
}
