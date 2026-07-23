package top.ceroxe.mcvulkanrt.minecraft.world;

/** One owner-thread observation of work dropped since the previous overflow observation. */
public record McMailboxOverflow(long droppedCompletions, int capacity, long observedNanos) {
    public McMailboxOverflow {
        if (droppedCompletions <= 0L) {
            throw new IllegalArgumentException("overflow must report at least one dropped completion");
        }
        if (capacity <= 0) {
            throw new IllegalArgumentException("mailbox capacity must be positive");
        }
        if (observedNanos < 0L) {
            throw new IllegalArgumentException("overflow timestamp must not be negative");
        }
    }
}
