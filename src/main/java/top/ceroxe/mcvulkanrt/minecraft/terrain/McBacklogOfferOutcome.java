package top.ceroxe.mcvulkanrt.minecraft.terrain;

/** Typed fixed-memory backlog outcomes; only explicit supersession avoids resynchronization. */
public enum McBacklogOfferOutcome {
    ENQUEUED,
    REPLACED_SUPERSEDED,
    EVICTED_BACKGROUND_RESYNC_REQUIRED,
    REJECTED_RESYNC_REQUIRED;

    public boolean resyncRequired() {
        return this == EVICTED_BACKGROUND_RESYNC_REQUIRED || this == REJECTED_RESYNC_REQUIRED;
    }
}
