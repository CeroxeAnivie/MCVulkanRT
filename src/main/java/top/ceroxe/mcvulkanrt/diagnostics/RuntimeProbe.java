package top.ceroxe.mcvulkanrt.diagnostics;

import org.lwjgl.vulkan.VK10;

/**
 * 采集 Fabric bootstrap 阶段可以安全读取的运行时信息。
 *
 * <p>这里故意不做深度 Vulkan probe。Mod 初始化阶段如果主动创建 Vulkan instance
 * 或 device，可能和 Minecraft 自己的 backend 初始化发生时序冲突。第一阶段只确认
 * LWJGL Vulkan binding 是否可见，不分配任何 GPU 状态。</p>
 */
public record RuntimeProbe(
        String javaVersion,
        String javaVendor,
        String osName,
        String osArch,
        boolean lwjglVulkanVisible,
        VulkanBindingProbe.Result vulkanBindings,
        MinecraftVulkanBackendProbe.Result minecraftVulkanBackend
) {
    public static RuntimeProbe capture() {
        return new RuntimeProbe(
                System.getProperty("java.version", "unknown"),
                System.getProperty("java.vendor", "unknown"),
                System.getProperty("os.name", "unknown"),
                System.getProperty("os.arch", "unknown"),
                isLwjglVulkanVisible(),
                VulkanBindingProbe.capture(),
                MinecraftVulkanBackendProbe.capture()
        );
    }

    public String summary() {
        return "java=" + javaVersion
                + ", vendor=" + javaVendor
                + ", os=" + osName + "/" + osArch
                + ", lwjglVulkanVisible=" + lwjglVulkanVisible
                + ", " + vulkanBindings.summary()
                + ", " + minecraftVulkanBackend.summary();
    }

    private static boolean isLwjglVulkanVisible() {
        try {
            /*
             * 只引用常量，强制链接 Vulkan binding；不创建 instance、
             * 不枚举 device，也不触发任何真实 GPU 资源分配。
             */
            return VK10.VK_API_VERSION_1_0 != 0;
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }
}
