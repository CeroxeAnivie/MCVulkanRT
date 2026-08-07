package top.ceroxe.mcvulkanrt.integration.frame;

/** Exact reason why one captured Minecraft frame may not enter Provider dispatch. */
public enum RtFrameBlockReason {
    NONE,
    SEMANTIC,
    REPLACEMENT_WARMUP,
    DYNAMIC_HANDOFF
}
