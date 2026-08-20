package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongPredicate;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.Renderer;

/**
 * Render-thread completion probe for provider-owned ring resources and AS updates.
 *
 * <p>Acceptance of a command transaction is not GPU completion. The tracker advances only from
 * the API's authoritative command-evidence query, so a producer cannot overwrite a frame slot or
 * TLAS merely because the CPU submitted the previous frame.</p>
 */
public final class RendererApiRtCompletionTracker implements BooleanSupplier, LongPredicate {
    private long submitted = -1L;
    private long completed = -1L;

    public synchronized void observeSubmission(CommandExecutionEvidence evidence) {
        Objects.requireNonNull(evidence, "command evidence");
        if (!evidence.outcome().accepted()) return;
        submitted = Math.max(submitted, evidence.transactionSequence());
        if (evidence.outcome().gpuCompleted() || evidence.outcome().outputProduced()) {
            completed = Math.max(completed, evidence.transactionSequence());
        }
    }

    /** Polls only one known transaction, keeping completion observation bounded per frame. */
    public synchronized void refresh(Renderer renderer) {
        Objects.requireNonNull(renderer, "renderer");
        if (submitted < 0L || completed >= submitted) return;
        renderer.commandExecutionEvidence(submitted).ifPresent(evidence -> {
            if (evidence.outcome().gpuCompleted() || evidence.outcome().outputProduced()) {
                completed = Math.max(completed, evidence.transactionSequence());
            }
        });
    }

    @Override
    public synchronized boolean getAsBoolean() {
        return submitted < 0L || completed >= submitted;
    }

    /** Returns whether one previously accepted transaction is known to have finished on the GPU. */
    @Override
    public synchronized boolean test(long sequence) {
        if (sequence < 0L) throw new IllegalArgumentException("completion sequence must not be negative");
        return completed >= sequence;
    }

    public synchronized long submittedSequence() {
        return submitted;
    }

    public synchronized long completedSequence() {
        return completed;
    }
}
