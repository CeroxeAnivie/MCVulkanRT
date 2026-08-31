package top.ceroxe.mcvulkanrt.renderer;

/** Stage 5 gate for accepted/rejected/rollback and GPU-completion retirement ordering. */
public final class G3GenerationLifecycleSelfTest {
    private G3GenerationLifecycleSelfTest() {}
    public static void main(String[] args) {
        try (G3GenerationLifecycle lifecycle = new G3GenerationLifecycle(4)) {
            lifecycle.publish(11);
            lifecycle.commandAccepted(11);
            expectFailure(() -> lifecycle.retire(11), "in-flight generation was retired");
            lifecycle.gpuCompleted(11);
            lifecycle.retire(11);
            expectFailure(() -> lifecycle.retire(11), "generation was retired twice");

            lifecycle.publish(12);
            lifecycle.rollback(12);
            expectFailure(() -> lifecycle.state(12), "rolled-back generation remained resident");
            lifecycle.publish(13);
            expectFailure(() -> lifecycle.gpuCompleted(13), "GPU completion skipped command acceptance");
            require(lifecycle.active(13), "accepted scene generation became inactive before retirement");

            // Replacement is ordered around the accepted-scene reference. The predecessor cannot
            // be retired while the old TLAS still names it, and retirement must release its table
            // slot so repeated replacements stay bounded.
            lifecycle.rollback(13);
            lifecycle.publish(14);
            lifecycle.commandAccepted(14);
            lifecycle.gpuCompleted(14);
            lifecycle.retainActive(14);
            lifecycle.publish(15);
            lifecycle.commandAccepted(15);
            lifecycle.gpuCompleted(15);
            lifecycle.retainActive(15);
            expectFailure(() -> lifecycle.retire(14), "active predecessor was retired");
            lifecycle.releaseActive(14);
            lifecycle.retire(14);
            require(lifecycle.size() == 1 && lifecycle.activeReferences(15) == 1,
                    "retired generation left live state or active reference accounting behind");
            expectFailure(() -> lifecycle.publish(14), "retired generation was republished");
            lifecycle.releaseActive(15);
            lifecycle.retire(15);
            lifecycle.publish(16);
        }
        System.out.println("G3_GENERATION_LIFECYCLE_OK completionGated=true rollback=true doubleRetireRejected=true activeAsGuard=true boundedReplacement=true");
    }
    private static void expectFailure(Runnable action, String message) {
        try { action.run(); } catch (RuntimeException expected) { return; }
        throw new AssertionError(message);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
