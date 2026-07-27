package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtDependencyStamp;

import java.util.Objects;

/** Exact immutable G5 provenance. Hashes are diagnostic; publication must validate the vector. */
public record RtSnapshotTaskStamp(
        long captureTicket,
        RtAuthorityRecordKind kind,
        long key,
        long levelEpoch,
        long recordGeneration,
        long ownerGeneration,
        long lastMutationSequence,
        RtResourceSnapshot resources,
        RtDependencyStamp dependencyStamp
) {
    public RtSnapshotTaskStamp {
        if (captureTicket <= 0L || levelEpoch <= 0L
                || recordGeneration <= 0L || ownerGeneration < 0L
                || lastMutationSequence < 0L) {
            throw new IllegalArgumentException("task stamp identifiers and revisions are invalid");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(resources, "resources");
        if (kind == RtAuthorityRecordKind.ENTITY && (key < 0L || key > Integer.MAX_VALUE)) {
            throw new IllegalArgumentException("entity key must fit a non-negative Minecraft entity ID");
        }
        if (kind == RtAuthorityRecordKind.SECTION) {
            Objects.requireNonNull(dependencyStamp, "dependencyStamp");
            if (dependencyStamp.levelEpoch() != levelEpoch
                    || dependencyStamp.centerSectionKey() != key
                    || dependencyStamp.geometryResourceEpoch() != resources.geometryResourceEpoch()
                    || dependencyStamp.materialResourceEpoch() != resources.materialResourceEpoch()
                    || dependencyStamp.assetResourceGeneration()
                    != resources.assetResources().generation()
                    || dependencyStamp.renderConfigEpoch() != resources.renderConfigEpoch()) {
                throw new IllegalArgumentException("Section task stamp diverges from its dependency vector");
            }
        } else if (dependencyStamp != null) {
            throw new IllegalArgumentException("only Section snapshots may carry a 27-neighbor stamp");
        }
    }
}
