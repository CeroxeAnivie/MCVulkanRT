package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;

import java.util.Objects;

/** Immutable primitive-only block-entity snapshot; renderer-specific state schemas belong to G6. */
public record RtBlockEntitySnapshot(RtSnapshotTaskStamp stamp, RtBlockEntitySnapshotData data) {
    public RtBlockEntitySnapshot {
        Objects.requireNonNull(stamp, "stamp");
        Objects.requireNonNull(data, "data");
        if (stamp.kind() != RtAuthorityRecordKind.BLOCK_ENTITY) {
            throw new IllegalArgumentException("block-entity snapshot requires a BLOCK_ENTITY task stamp");
        }
    }
}
