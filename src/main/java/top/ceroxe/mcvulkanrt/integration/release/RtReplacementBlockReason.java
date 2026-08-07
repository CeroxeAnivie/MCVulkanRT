package top.ceroxe.mcvulkanrt.integration.release;

/** Stable G12 reason that prevents the first visual replacement cutover. */
public enum RtReplacementBlockReason {
    NONE,
    EVIDENCE_UNAVAILABLE,
    LEVEL_INACTIVE,
    LEVEL_TRANSITION,
    NO_ACCEPTED_SCENE,
    RESOURCE_GENERATION_PENDING,
    CAMERA_NOT_READY,
    CAMERA_REGION_NOT_READY,
    STATIC_PIPELINE_DEBT,
    RESIDENCY_DEBT,
    QUIESCENCE_CONFIRMATION,
    PROVIDER_NOT_READY,
    PROVIDER_FAILED,
    SEMANTIC_BLOCKED,
    UPSTREAM_FAILED,
    INVALID_EVIDENCE
}
