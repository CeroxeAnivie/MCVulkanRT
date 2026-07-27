package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

/** Exact current-owner/stamp validation invoked before and after expensive compilation. */
@FunctionalInterface
public interface RtAssetBuildValidity {
    boolean isCurrent(RtSnapshotTaskStamp stamp);
}
