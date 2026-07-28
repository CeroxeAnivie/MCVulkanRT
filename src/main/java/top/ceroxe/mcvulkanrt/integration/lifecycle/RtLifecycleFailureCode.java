package top.ceroxe.mcvulkanrt.integration.lifecycle;

/**
 * Stable host failure taxonomy for G1. Numeric ids are persisted in the
 * allocation-free trace and must not be reordered or reused.
 */
public enum RtLifecycleFailureCode {
    NONE(0),
    NOT_READY(1),
    COMMAND_QUEUE_FULL(2),
    CLOSING(3),
    CLOSED(4),
    OPEN_FAILED(5),
    OPEN_RETURNED_NULL(6),
    OPEN_FAILURE_CLEANUP_FAILED(7),
    VULKAN_INTEROP_MISSING(8),
    PROVIDER_HEALTH_MISMATCH(9),
    PROVIDER_OBSERVATION_FAILED(10),
    PROVIDER_BACKPRESSURE(11),
    SCENE_REVISION_REJECTED(12),
    SCENE_VALIDATION_REJECTED(13),
    SUBMISSION_ORDER_REJECTED(14),
    PROVIDER_STATE_REJECTED(15),
    PROVIDER_DEVICE_FAILURE(16),
    PROVIDER_REJECTED(17),
    COMMAND_FAILED(18),
    PROVIDER_CONTRACT_VIOLATION(19),
    PROVIDER_TERMINAL_FAILURE(20),
    OUTSTANDING_GPU_FRAME_LEASES(21),
    CLOSE_FAILED(22),
    CLOSE_DEBT_REMAINS(23),
    CLOSE_OBSERVATION_FAILED(24),
    CLOSE_TIMEOUT(25),
    CLOSE_INTERRUPTED(26),
    WORKER_INTERRUPTED(27),
    /** Host-side accepted Section-mesh residency would exceed its fixed owner bound. */
    SCENE_RESIDENCY_CAPACITY_EXHAUSTED(28);

    private static final RtLifecycleFailureCode[] VALUES = values();
    private final int id;

    RtLifecycleFailureCode(int id) {
        this.id = id;
    }

    public int id() {
        return id;
    }

    static RtLifecycleFailureCode fromId(int id) {
        for (RtLifecycleFailureCode value : VALUES) {
            if (value.id == id) return value;
        }
        throw new IllegalArgumentException("unknown lifecycle failure id: " + id);
    }
}
