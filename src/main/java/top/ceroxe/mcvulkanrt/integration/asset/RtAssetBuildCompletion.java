package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

import java.util.Objects;

/** One terminal build notification; only BUILT/EMPTY outcomes carry a result lease. */
public record RtAssetBuildCompletion(
        RtAssetBuildStatus status,
        RtSnapshotTaskStamp stamp,
        RtAssetBuildResult result,
        long durationNanos,
        long reservedBytes
) {
    public RtAssetBuildCompletion {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(stamp, "stamp");
        if (durationNanos < 0L || reservedBytes < 0L) {
            throw new IllegalArgumentException("completion metrics must be non-negative");
        }
        boolean successful = status == RtAssetBuildStatus.BUILT || status == RtAssetBuildStatus.EMPTY;
        if (successful != (result != null)) {
            throw new IllegalArgumentException("only successful completions carry result ownership");
        }
    }
}
