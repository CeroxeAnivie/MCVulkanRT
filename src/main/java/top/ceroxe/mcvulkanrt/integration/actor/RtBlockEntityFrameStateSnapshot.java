package top.ceroxe.mcvulkanrt.integration.actor;

/** Cold immutable copy of one generation-stamped block-entity render state. */
public record RtBlockEntityFrameStateSnapshot(
        long blockPos,
        int typeId,
        int blockStateId,
        long levelEpoch,
        long generation,
        long revision,
        long lastVisibleFrame,
        int packedLight,
        int breakingProgress,
        int renderStateClassId,
        boolean globallyRendered
) {
}
