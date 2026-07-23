package top.ceroxe.mcvulkanrt.minecraft.terrain;

/** Stable root causes for asking Vanilla to recreate immutable section source. */
public enum McTerrainResyncCause {
    BACKLOG_EVICTION(1),
    BACKLOG_REJECTION(1 << 1),
    COMPLETION_MAILBOX_OVERFLOW(1 << 2),
    TRACKING_INVARIANT(1 << 3),
    ORACLE_CORRECTION(1 << 4),
    WORKER_FAILURE(1 << 5),
    SOURCE_CAPTURE_FAILURE(1 << 6);

    private final int bit;

    McTerrainResyncCause(int bit) {
        this.bit = bit;
    }

    public int bit() {
        return bit;
    }
}
