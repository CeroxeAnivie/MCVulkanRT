package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FramePresentationEvidence;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameCompletionEvidence;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameConsumptionEvidence;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameLease;

/**
 * Central fail-closed interpretation of RendererAPI 3.1.13 execution evidence.
 *
 * <p>The API intentionally gives {@code FALLBACK_COMPLETED} all four descriptive flags because a
 * fallback may have completed and produced pixels. G3 must nevertheless treat it as zero true-RT
 * milestones; otherwise a fallback frame can silently satisfy the takeover gate.</p>
 */
public final class G3ExecutionEvidence {
    private G3ExecutionEvidence() {
    }

    public static CommandMilestones commandMilestones(CommandExecutionEvidence evidence) {
        Objects.requireNonNull(evidence, "command execution evidence");
        return switch (evidence.outcome()) {
            case REJECTED, BLOCKED -> CommandMilestones.NONE;
            case ACCEPTED -> new CommandMilestones(true, false, false, false, false);
            case RECORDED -> new CommandMilestones(true, true, false, false, false);
            case GPU_COMPLETED -> new CommandMilestones(true, true, true, false, false);
            case OUTPUT_PRODUCED -> new CommandMilestones(true, true, true, true, false);
            case FALLBACK_COMPLETED -> new CommandMilestones(false, false, false, false, true);
        };
    }

    public static CommandExecutionEvidence requireAccepted(CommandExecutionEvidence evidence) {
        return requireCommandMilestone(evidence, commandMilestones(evidence).accepted(), "ACCEPTED");
    }

    public static CommandExecutionEvidence requireRecorded(CommandExecutionEvidence evidence) {
        return requireCommandMilestone(evidence, commandMilestones(evidence).recorded(), "RECORDED");
    }

    public static CommandExecutionEvidence requireGpuCompleted(CommandExecutionEvidence evidence) {
        return requireCommandMilestone(evidence, commandMilestones(evidence).gpuCompleted(), "GPU_COMPLETED");
    }

    public static CommandExecutionEvidence requireOutputProduced(CommandExecutionEvidence evidence) {
        CommandExecutionEvidence checked = requireCommandMilestone(
                evidence, commandMilestones(evidence).outputProduced(), "OUTPUT_PRODUCED");
        if (checked.frameSequence().isEmpty() || checked.outputResource().isEmpty()) {
            throw new IllegalStateException("OUTPUT_PRODUCED evidence lacks exact frame/output identity: " + checked);
        }
        return checked;
    }

    /** Rejects fallback immediately while preserving ordinary rejected/blocked evidence for callers. */
    public static CommandExecutionEvidence requireNoFallback(CommandExecutionEvidence evidence) {
        Objects.requireNonNull(evidence, "command execution evidence");
        if (commandMilestones(evidence).fallback()) {
            throw new IllegalStateException("RendererAPI selected fallback instead of true RT: " + evidence.detail());
        }
        return evidence;
    }

    public static FrameCompositionEvidence requireCompositionGpuCompleted(FrameCompositionEvidence evidence) {
        Objects.requireNonNull(evidence, "composition evidence");
        if (evidence.outcome() != FrameCompositionEvidence.Outcome.GPU_COMPLETED
                && evidence.outcome() != FrameCompositionEvidence.Outcome.CONSUMER_ACCEPTED
                && evidence.outcome() != FrameCompositionEvidence.Outcome.VISIBLE) {
            throw new IllegalStateException("composition has not reached GPU_COMPLETED: " + evidence);
        }
        return evidence;
    }

    public static ExternalFrameCompletionEvidence validateExternalCompletion(
            ExternalFrameLease lease, ExternalFrameCompletionEvidence completion) {
        Objects.requireNonNull(lease, "external frame lease");
        Objects.requireNonNull(completion, "external completion evidence");
        if (lease.state() != ExternalFrameLease.LeaseState.ACTIVE) {
            throw new IllegalStateException("external frame lease is not active: " + lease.state());
        }
        if (completion.frameSequence() != lease.descriptor().frameSequence()) {
            throw new IllegalArgumentException("external completion belongs to a different frame");
        }
        if (!lease.transport().consumerCompletions().contains(completion.contract())) {
            throw new IllegalArgumentException("external completion contract was not negotiated: "
                    + completion.contract());
        }
        return completion;
    }

    public static ExternalFrameConsumptionEvidence requireExternalCompletionPublished(ExternalFrameLease lease) {
        Objects.requireNonNull(lease, "external frame lease");
        if (lease.state() != ExternalFrameLease.LeaseState.RELEASED) {
            throw new IllegalStateException("external frame lease has not completed release: " + lease.state());
        }
        ExternalFrameConsumptionEvidence evidence = Objects.requireNonNull(
                lease.evidence(), "external frame consumption evidence");
        if (evidence.frameSequence() != lease.descriptor().frameSequence()) {
            throw new IllegalStateException("external consumption evidence belongs to a different frame");
        }
        if (!evidence.outcome().completionPublished() || evidence.completion().isEmpty()) {
            throw new IllegalStateException("external consumer completion was not published: " + evidence);
        }
        ExternalFrameCompletionEvidence completion = evidence.completion().orElseThrow();
        if (!lease.transport().consumerCompletions().contains(completion.contract())) {
            throw new IllegalStateException("published external completion used an unnegotiated contract");
        }
        return evidence;
    }

    public static FramePresentationEvidence requireHostVisible(FramePresentationEvidence evidence) {
        Objects.requireNonNull(evidence, "presentation evidence");
        if (evidence.outcome() != FramePresentationEvidence.Outcome.VISIBLE
                || evidence.consumerSequence().isEmpty()) {
            throw new IllegalStateException("host present has no consumer-backed VISIBLE evidence: " + evidence);
        }
        return evidence;
    }

    private static CommandExecutionEvidence requireCommandMilestone(
            CommandExecutionEvidence evidence, boolean reached, String milestone) {
        Objects.requireNonNull(evidence, "command execution evidence");
        if (!reached) {
            String prefix = commandMilestones(evidence).fallback() ? "fallback is not true RT; " : "";
            throw new IllegalStateException(prefix + "command has not reached " + milestone + ": " + evidence.detail());
        }
        return evidence;
    }

    /** True-RT milestones only; fallback deliberately reports no completed milestone. */
    public record CommandMilestones(
            boolean accepted,
            boolean recorded,
            boolean gpuCompleted,
            boolean outputProduced,
            boolean fallback
    ) {
        private static final CommandMilestones NONE =
                new CommandMilestones(false, false, false, false, false);

        public CommandMilestones {
            if (outputProduced && !gpuCompleted || gpuCompleted && !recorded || recorded && !accepted) {
                throw new IllegalArgumentException("command milestones must be monotonic");
            }
            if (fallback && (accepted || recorded || gpuCompleted || outputProduced)) {
                throw new IllegalArgumentException("fallback cannot claim true-RT milestones");
            }
        }
    }
}
