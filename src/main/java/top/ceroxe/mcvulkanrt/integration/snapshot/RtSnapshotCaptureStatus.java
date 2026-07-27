package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Allocation-free stable status codes used by G5 diagnostics and fault tests. */
public enum RtSnapshotCaptureStatus {
    CAPTURED,
    NOT_READY,
    BACKPRESSURE,
    STALE,
    INVALID_SOURCE,
    /** Live source or post-copy authority/epoch read threw before ownership transfer. */
    SOURCE_FAILURE,
    WRONG_THREAD,
    CLOSED
}
