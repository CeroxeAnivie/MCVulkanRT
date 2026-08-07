package top.ceroxe.mcvulkanrt;

import java.util.Objects;

/** Selects the exact client-owned runtime surface enabled for a process. */
public enum RtClientRuntimeProfile {
    PRODUCTION,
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
            default -> throw new IllegalArgumentException(
                    "Unsupported MCVulkanRT smoke gate stage: " + stage);
        };
    }

    /**
     * Runs the common reference audit and conditionally opens the downstream renderer owners.
     * Keeping this decision in one testable boundary prevents G0 from allocating lifecycle,
     * authority, frame, or presentation state before its independent baseline is measured.
     */
    public void initialize(Runnable referenceAudit, Runnable productionRuntime) {
        Objects.requireNonNull(referenceAudit, "referenceAudit").run();
        Objects.requireNonNull(productionRuntime, "productionRuntime");
        if (installsDownstreamOwners()) productionRuntime.run();
    }

    /** Applies every Minecraft hook only when the corresponding downstream owners exist. */
    public boolean installsDownstreamOwners() {
        return this == PRODUCTION;
    }
}
