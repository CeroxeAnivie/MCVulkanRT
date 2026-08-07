package top.ceroxe.mcvulkanrt.integration.frame;

/** Submission outcome callback; history advances only for a frame the Provider actually scheduled. */
public interface RtFramePrimitiveCommitSink {
    /** Called exactly once after the Provider returns matching scheduled evidence. */
    void submitted(long publicationId);

    /** Called exactly once when an unscheduled prepared publication loses frame ownership. */
    void discarded(long publicationId);

    static RtFramePrimitiveCommitSink unavailable() {
        return new RtFramePrimitiveCommitSink() {
            @Override public void submitted(long publicationId) { }
            @Override public void discarded(long publicationId) { }
        };
    }
}
