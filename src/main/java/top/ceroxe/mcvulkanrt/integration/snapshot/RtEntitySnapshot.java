package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;

import java.util.Objects;

/** Immutable primitive-only entity snapshot; renderer-specific pose schemas are added in G6. */
public record RtEntitySnapshot(RtSnapshotTaskStamp stamp, RtEntitySnapshotData data) {
    public RtEntitySnapshot {
        Objects.requireNonNull(stamp, "stamp");
        Objects.requireNonNull(data, "data");
        if (stamp.kind() != RtAuthorityRecordKind.ENTITY) {
            throw new IllegalArgumentException("entity snapshot requires an ENTITY task stamp");
        }
    }
}
