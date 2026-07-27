package top.ceroxe.mcvulkanrt.integration.semantic;

/** G6 classification state; UNKNOWN is always a mechanical gate failure. */
public enum RtSemanticVerdict {
    SUPPORTED,
    BLOCKED,
    UNKNOWN
}
