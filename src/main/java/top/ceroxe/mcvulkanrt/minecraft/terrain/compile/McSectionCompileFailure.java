package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotException;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotStage;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionCompileTicket;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;

/** Bounded failure evidence; it deliberately does not retain Throwable or Minecraft objects. */
public record McSectionCompileFailure(
        McSectionCompileTicket ticket,
        McSectionCompileFailureKind kind,
        McSectionSnapshotStage snapshotStage,
        int blockX,
        int blockY,
        int blockZ,
        String exceptionClass,
        String message,
        long completedNanos
) {
    private static final int MAX_TEXT = 512;

    public McSectionCompileFailure {
        ticket = Objects.requireNonNull(ticket, "ticket");
        kind = Objects.requireNonNull(kind, "kind");
        if ((kind == McSectionCompileFailureKind.EXTRACTION_FAILED) != (snapshotStage != null)) {
            throw new IllegalArgumentException("only extraction failures carry a snapshot stage");
        }
        exceptionClass = bounded(Objects.requireNonNull(exceptionClass, "exceptionClass"));
        message = bounded(Objects.requireNonNull(message, "message"));
        if (completedNanos < 0L) {
            throw new IllegalArgumentException("failure completion timestamp must not be negative");
        }
    }

    public static McSectionCompileFailure extraction(
            McSectionCompileTicket ticket,
            Throwable failure,
            long completedNanos
    ) {
        Objects.requireNonNull(failure, "failure");
        SectionKey key = ticket.sectionRevision().sectionKey();
        McSectionSnapshotStage stage = McSectionSnapshotStage.ASSEMBLY;
        int x = key.x() << 4;
        int y = key.y() << 4;
        int z = key.z() << 4;
        if (failure instanceof McSectionSnapshotException snapshotFailure) {
            stage = snapshotFailure.stage();
            x = snapshotFailure.blockX();
            y = snapshotFailure.blockY();
            z = snapshotFailure.blockZ();
        }
        Throwable root = rootCause(failure);
        return new McSectionCompileFailure(
                ticket,
                McSectionCompileFailureKind.EXTRACTION_FAILED,
                stage,
                x,
                y,
                z,
                root.getClass().getName(),
                root.getMessage() == null ? "<no message>" : root.getMessage(),
                completedNanos
        );
    }

    public static McSectionCompileFailure reporting(
            McSectionCompileTicket ticket,
            McSectionCompileFailureKind kind,
            Throwable failure,
            long completedNanos
    ) {
        if (kind == McSectionCompileFailureKind.EXTRACTION_FAILED) {
            throw new IllegalArgumentException("reporting failure requires a reporting kind");
        }
        SectionKey key = ticket.sectionRevision().sectionKey();
        Throwable root = rootCause(Objects.requireNonNull(failure, "failure"));
        return new McSectionCompileFailure(
                ticket,
                kind,
                null,
                key.x() << 4,
                key.y() << 4,
                key.z() << 4,
                root.getClass().getName(),
                root.getMessage() == null ? "<no message>" : root.getMessage(),
                completedNanos
        );
    }

    public static McSectionCompileFailure mailboxOverflow(
            McSectionCompileTicket ticket,
            long completedNanos
    ) {
        SectionKey key = ticket.sectionRevision().sectionKey();
        return new McSectionCompileFailure(
                ticket,
                McSectionCompileFailureKind.COMPLETION_MAILBOX_OVERFLOW,
                null,
                key.x() << 4,
                key.y() << 4,
                key.z() << 4,
                "mailbox-overflow",
                "compiled payload was rejected by the bounded completion mailbox",
                completedNanos
        );
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; depth < 16 && current.getCause() != null && current.getCause() != current; depth++) {
            current = current.getCause();
        }
        return current;
    }

    private static String bounded(String value) {
        return value.length() <= MAX_TEXT ? value : value.substring(0, MAX_TEXT);
    }
}
