package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncCause;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncOwner;

import java.util.Objects;

/** Converts bounded worker failure evidence into owner-thread Vanilla resync ownership. */
public final class McSectionCompileFailureCoordinator {
    private final McSectionCompileFailureMailbox mailbox;
    private final McTerrainResyncOwner resyncOwner;

    public McSectionCompileFailureCoordinator(
            McSectionCompileFailureMailbox mailbox,
            McTerrainResyncOwner resyncOwner
    ) {
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.resyncOwner = Objects.requireNonNull(resyncOwner, "resyncOwner");
    }

    public McSectionCompileFailureDrainReport drain(int maxFailures) {
        if (maxFailures <= 0) {
            throw new IllegalArgumentException("failure drain budget must be positive");
        }
        McSectionCompileFailureOverflow overflow = mailbox.consumeOverflow();
        if (overflow != null) {
            for (McTerrainResyncCause cause : McTerrainResyncCause.values()) {
                if ((overflow.resyncCauseMask() & cause.bit()) != 0) {
                    resyncOwner.requestFull(cause);
                }
            }
        }
        int drained = 0;
        while (drained < maxFailures) {
            McSectionCompileFailure failure = mailbox.poll();
            if (failure == null) {
                break;
            }
            resyncOwner.request(
                    failure.ticket().sectionRevision().sectionKey(),
                    failure.kind().resyncCause()
            );
            drained++;
        }
        return new McSectionCompileFailureDrainReport(drained, overflow, mailbox.size());
    }
}
