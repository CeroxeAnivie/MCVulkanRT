package top.ceroxe.mcvulkanrt.renderer;

public enum RendererState {
    NEW,
    DISCOVERY,
    READY_FOR_AUDIT,
    VULKAN_CAPABILITY_PROBE,
    DISABLED_UNSUPPORTED,
    ACTIVE,
    CLOSED
}
