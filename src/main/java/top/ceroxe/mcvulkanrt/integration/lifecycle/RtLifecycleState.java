package top.ceroxe.mcvulkanrt.integration.lifecycle;

/**
 * Host-owned renderer lifecycle. Transient states are explicit so startup and
 * shutdown can never be misreported as READY.
 */
public enum RtLifecycleState {
    NEW,
    STARTING,
    READY,
    FAILED,
    CLOSING,
    CLOSED
}
