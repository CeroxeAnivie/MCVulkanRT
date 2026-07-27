package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;

record RtSectionAssetPlan(
        RtAssetBuildStatus status,
        RtSectionSnapshot snapshot,
        RtAssetResourceGeneration resources,
        int quadCount,
        float translationX,
        float translationY,
        float translationZ,
        long reservationBytes
) {
    boolean buildable() {
        return status == null;
    }
}
