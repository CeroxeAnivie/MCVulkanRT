package top.ceroxe.mcvulkanrt.minecraft.diagnostics;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileAcceptance;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionCompileTicket;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionRevision;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldVersion;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCaptureFailure;

import java.util.Objects;

/** Allocation-free-when-disabled JFR boundary for bridge causality evidence. */
public final class McBridgeJfr {
    private McBridgeJfr() {
    }

    public static void recordCompletion(
            McSectionCompileTicket ticket,
            long completedNanos,
            McCompileAcceptance outcome,
            int mailboxSize,
            int mailboxCapacity
    ) {
        Objects.requireNonNull(ticket, "ticket");
        Objects.requireNonNull(outcome, "outcome");
        CompileCompletionEvent event = new CompileCompletionEvent();
        if (!event.isEnabled()) {
            return;
        }
        populate(event, ticket);
        event.completedNanos = completedNanos;
        event.elapsedNanos = elapsed(ticket.requestedNanos(), completedNanos);
        event.outcome = outcome.ordinal();
        event.mailboxSize = mailboxSize;
        event.mailboxCapacity = mailboxCapacity;
        event.commit();
    }

    public static void recordMailboxOverflow(
            McSectionCompileTicket ticket,
            int mailboxCapacity,
            long droppedCompletions
    ) {
        Objects.requireNonNull(ticket, "ticket");
        MailboxOverflowEvent event = new MailboxOverflowEvent();
        if (!event.isEnabled()) {
            return;
        }
        McSectionRevision revision = ticket.sectionRevision();
        event.worldEpoch = ticket.worldVersion().worldEpoch();
        event.resourceEpoch = ticket.worldVersion().resourceEpoch();
        event.sectionX = revision.sectionKey().x();
        event.sectionY = revision.sectionKey().y();
        event.sectionZ = revision.sectionKey().z();
        event.incarnation = revision.incarnation();
        event.requestSequence = ticket.requestSequence();
        event.compileLane = ticket.lane().ordinal();
        event.mailboxCapacity = mailboxCapacity;
        event.droppedCompletions = droppedCompletions;
        event.commit();
    }

    public static void recordCompileFailure(
            McSectionCompileTicket ticket,
            long completedNanos,
            int failureKind,
            int snapshotStage,
            int blockX,
            int blockY,
            int blockZ,
            String exceptionClass,
            String message,
            int failureMailboxSize,
            int failureMailboxCapacity
    ) {
        Objects.requireNonNull(ticket, "ticket");
        WorkerFailureEvent event = new WorkerFailureEvent();
        if (!event.isEnabled()) {
            return;
        }
        McSectionRevision revision = ticket.sectionRevision();
        event.worldEpoch = ticket.worldVersion().worldEpoch();
        event.resourceEpoch = ticket.worldVersion().resourceEpoch();
        event.sectionX = revision.sectionKey().x();
        event.sectionY = revision.sectionKey().y();
        event.sectionZ = revision.sectionKey().z();
        event.incarnation = revision.incarnation();
        event.sourceRevision = revision.sourceRevision();
        event.materialRevision = revision.materialRevision();
        event.lightRevision = revision.lightRevision();
        event.requestSequence = ticket.requestSequence();
        event.requestedNanos = ticket.requestedNanos();
        event.completedNanos = completedNanos;
        event.elapsedNanos = elapsed(ticket.requestedNanos(), completedNanos);
        event.dirtyReasonMask = ticket.dirtyReasonMask();
        event.compileLane = ticket.lane().ordinal();
        event.failureKind = failureKind;
        event.snapshotStage = snapshotStage;
        event.blockX = blockX;
        event.blockY = blockY;
        event.blockZ = blockZ;
        event.exceptionClass = Objects.requireNonNull(exceptionClass, "exceptionClass");
        event.message = Objects.requireNonNull(message, "message");
        event.failureMailboxSize = failureMailboxSize;
        event.failureMailboxCapacity = failureMailboxCapacity;
        event.commit();
    }

    public static void recordSourceCaptureFailure(
            McWorldVersion world,
            long capturedNanos,
            McTerrainSourceCaptureFailure failure
    ) {
        McWorldVersion checkedWorld = Objects.requireNonNull(world, "world");
        McTerrainSourceCaptureFailure checked = Objects.requireNonNull(failure, "failure");
        SourceCaptureFailureEvent event = new SourceCaptureFailureEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.worldEpoch = checkedWorld.worldEpoch();
        event.resourceEpoch = checkedWorld.resourceEpoch();
        event.capturedNanos = capturedNanos;
        event.sectionX = checked.sectionKey().x();
        event.sectionY = checked.sectionKey().y();
        event.sectionZ = checked.sectionKey().z();
        event.playerChanged = checked.playerChanged();
        event.snapshotStage = checked.stage().ordinal();
        event.blockX = checked.blockX();
        event.blockY = checked.blockY();
        event.blockZ = checked.blockZ();
        event.exceptionClass = checked.exceptionClass();
        event.message = checked.message();
        event.commit();
    }

    private static void populate(CompileCompletionEvent event, McSectionCompileTicket ticket) {
        McSectionRevision revision = ticket.sectionRevision();
        event.worldEpoch = ticket.worldVersion().worldEpoch();
        event.resourceEpoch = ticket.worldVersion().resourceEpoch();
        event.sectionX = revision.sectionKey().x();
        event.sectionY = revision.sectionKey().y();
        event.sectionZ = revision.sectionKey().z();
        event.incarnation = revision.incarnation();
        event.sourceRevision = revision.sourceRevision();
        event.materialRevision = revision.materialRevision();
        event.lightRevision = revision.lightRevision();
        event.requestSequence = ticket.requestSequence();
        event.requestedNanos = ticket.requestedNanos();
        event.dirtyReasonMask = ticket.dirtyReasonMask();
        event.compileLane = ticket.lane().ordinal();
    }

    private static long elapsed(long requestedNanos, long completedNanos) {
        return completedNanos >= requestedNanos ? completedNanos - requestedNanos : -1L;
    }

    @Name("top.ceroxe.mcvulkanrt.McCompileCompletion")
    @Label("Minecraft Compile Completion")
    @Category({"MCVulkanRT", "Bridge", "Causality"})
    @StackTrace(false)
    static final class CompileCompletionEvent extends Event {
        long worldEpoch;
        long resourceEpoch;
        int sectionX;
        int sectionY;
        int sectionZ;
        long incarnation;
        long sourceRevision;
        long materialRevision;
        long lightRevision;
        long requestSequence;
        long requestedNanos;
        long completedNanos;
        long elapsedNanos;
        int dirtyReasonMask;
        int compileLane;
        int outcome;
        int mailboxSize;
        int mailboxCapacity;
    }

    @Name("top.ceroxe.mcvulkanrt.McCompletionMailboxOverflow")
    @Label("Minecraft Completion Mailbox Overflow")
    @Category({"MCVulkanRT", "Bridge", "Causality"})
    @StackTrace(false)
    static final class MailboxOverflowEvent extends Event {
        long worldEpoch;
        long resourceEpoch;
        int sectionX;
        int sectionY;
        int sectionZ;
        long incarnation;
        long requestSequence;
        int compileLane;
        int mailboxCapacity;
        long droppedCompletions;
    }

    @Name("top.ceroxe.mcvulkanrt.McCompileWorkerFailure")
    @Label("Minecraft Compile Worker Failure")
    @Category({"MCVulkanRT", "Bridge", "Causality"})
    @StackTrace(false)
    static final class WorkerFailureEvent extends Event {
        long worldEpoch;
        long resourceEpoch;
        int sectionX;
        int sectionY;
        int sectionZ;
        long incarnation;
        long sourceRevision;
        long materialRevision;
        long lightRevision;
        long requestSequence;
        long requestedNanos;
        long completedNanos;
        long elapsedNanos;
        int dirtyReasonMask;
        int compileLane;
        int failureKind;
        int snapshotStage;
        int blockX;
        int blockY;
        int blockZ;
        String exceptionClass;
        String message;
        int failureMailboxSize;
        int failureMailboxCapacity;
    }

    @Name("top.ceroxe.mcvulkanrt.McSourceCaptureFailure")
    @Label("Minecraft Source Capture Failure")
    @Category({"MCVulkanRT", "Bridge", "Causality"})
    @StackTrace(false)
    static final class SourceCaptureFailureEvent extends Event {
        long worldEpoch;
        long resourceEpoch;
        long capturedNanos;
        int sectionX;
        int sectionY;
        int sectionZ;
        boolean playerChanged;
        int snapshotStage;
        int blockX;
        int blockY;
        int blockZ;
        String exceptionClass;
        String message;
    }
}
