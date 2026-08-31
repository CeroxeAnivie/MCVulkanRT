package top.ceroxe.mcvulkanrt.renderer;

import java.util.Optional;
import java.util.OptionalLong;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.RenderResourceId;

/** Evidence gate: only a real output-produced command may feed composition/presentation. */
public final class G3ExecutionEvidenceSelfTest {
    private G3ExecutionEvidenceSelfTest() {}
    public static void main(String[] args) {
        CommandExecutionEvidence output = new CommandExecutionEvidence(7L,
                CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED,
                CommandExecutionEvidence.Reason.NONE, OptionalLong.of(42L),
                Optional.of(new RenderResourceId(99L)), 0L, "stage1 output");
        require(G3ExecutionEvidence.requireOutputProduced(output) == output,
                "OUTPUT_PRODUCED evidence was not accepted");
        expectFailure(() -> G3ExecutionEvidence.requireOutputProduced(new CommandExecutionEvidence(8L,
                CommandExecutionEvidence.Outcome.GPU_COMPLETED, CommandExecutionEvidence.Reason.NONE,
                OptionalLong.of(43L), Optional.of(new RenderResourceId(99L)), 0L, "not yet produced")),
                "GPU_COMPLETED was accepted as output");
        expectFailure(() -> G3ExecutionEvidence.requireNoFallback(new CommandExecutionEvidence(9L,
                CommandExecutionEvidence.Outcome.FALLBACK_COMPLETED, CommandExecutionEvidence.Reason.NONE,
                OptionalLong.of(44L), Optional.of(new RenderResourceId(99L)), 0L, "substitute")),
                "fallback outcome crossed the RT evidence gate");
        System.out.println("G3_EXECUTION_EVIDENCE_OK outputProducedOnly=true fallbackRejected=true");
    }
    private static void expectFailure(Runnable action, String message) {
        try { action.run(); } catch (RuntimeException expected) { return; }
        throw new AssertionError(message);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
