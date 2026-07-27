package top.ceroxe.mcvulkanrt.integration.presentation;

/** Stable G10 failure classification; messages and stack traces remain supplementary evidence. */
public enum RtPresentationFailureCode {
    NONE,
    INVALID_LEASE,
    UNSUPPORTED_INTEROP,
    IMPORT_FAILED,
    GPU_SUBMIT_FAILED,
    CONSUMER_RELEASE_FAILED,
    PRESENT_FAILED,
    DEVICE_CHANGED,
    CLOSE_TIMEOUT,
    INTERNAL_ERROR
}
