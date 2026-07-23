package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeJfr;

import java.util.Objects;

/** Worker-side terminal failure sink: durable recovery first, causal telemetry second. */
final class McSectionCompileFailureReporter {
    private final McSectionCompileFailureMailbox mailbox;

    McSectionCompileFailureReporter(McSectionCompileFailureMailbox mailbox) {
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
    }

    void report(McSectionCompileFailure failure) {
        McSectionCompileFailure checked = Objects.requireNonNull(failure, "failure");
        // Recovery becomes durable before optional diagnostics execute. If JFR itself fails, the
        // worker's uncaught path exposes that infrastructure defect without losing this mailbox
        // record or misclassifying it as another Minecraft extraction failure.
        mailbox.offer(checked);
        McBridgeJfr.recordCompileFailure(
                checked.ticket(),
                checked.completedNanos(),
                checked.kind().ordinal(),
                checked.snapshotStage() == null ? -1 : checked.snapshotStage().ordinal(),
                checked.blockX(),
                checked.blockY(),
                checked.blockZ(),
                checked.exceptionClass(),
                checked.message(),
                mailbox.size(),
                mailbox.capacity()
        );
    }
}
