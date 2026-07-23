package top.ceroxe.mcvulkanrt.minecraft.world;

/** Worker-side mailbox admission result. Overflow always requires authoritative resynchronization. */
public enum McCompletionOffer {
    ENQUEUED,
    RESYNC_REQUIRED
}
