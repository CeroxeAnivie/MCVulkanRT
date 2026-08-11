package top.ceroxe.mcvulkanrt.integration.api;

/** Fail-closed reasons at the capture-first G4 public API boundary. */
public enum RtApiSceneFailureCode {
    NONE,
    MISSING_SNAPSHOT,
    SNAPSHOT_REVISION_CONFLICT,
    DYNAMIC_ENVIRONMENT_CONFLICT,
    DYNAMIC_RESOURCE_GENERATION_CONFLICT,
    MISSING_TEXTURE_PAYLOAD,
    TEXTURE_REVISION_CONFLICT,
    TEXTURE_CONTENT_CONFLICT,
    MISSING_DEPENDENCY,
    INVALID_MESH,
    API_CONTRACT_REJECTION
}
