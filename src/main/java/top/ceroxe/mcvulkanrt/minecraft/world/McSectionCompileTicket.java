package top.ceroxe.mcvulkanrt.minecraft.world;

import java.util.Objects;

/** Complete immutable identity carried from compile request to worker completion. */
public record McSectionCompileTicket(
        long requestSequence,
        McWorldVersion worldVersion,
        McSectionRevision sectionRevision,
        McCompileLane lane,
        int dirtyReasonMask,
        long requestedNanos
) {
    public McSectionCompileTicket {
        if (requestSequence <= 0L) {
            throw new IllegalArgumentException("compile request sequence must be positive");
        }
        worldVersion = Objects.requireNonNull(worldVersion, "worldVersion");
        sectionRevision = Objects.requireNonNull(sectionRevision, "sectionRevision");
        lane = Objects.requireNonNull(lane, "lane");
        if (sectionRevision.worldEpoch() != worldVersion.worldEpoch()) {
            throw new IllegalArgumentException("ticket world and section epochs differ");
        }
        dirtyReasonMask = McDirtyReason.requireValidMask(dirtyReasonMask);
        if (requestedNanos < 0L) {
            throw new IllegalArgumentException("requested timestamp must not be negative");
        }
    }
}
