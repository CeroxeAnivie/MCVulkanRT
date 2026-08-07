package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold copy of one frame-replaced block cracking overlay. */
public record RtBlockBreakingPayloadSnapshot(
        long blockPosition,
        long modelSeed,
        int blockStateId,
        int progress,
        float offsetX,
        float offsetY,
        float offsetZ
) {
}
