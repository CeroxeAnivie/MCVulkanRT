package top.ceroxe.mcvulkanrt.diagnostics;

/**
 * 只读检查 Minecraft 26.2 自带 Vulkan backend 的可见 API 面。
 *
 * <p>本项目后续是否复用 Mojang Vulkan device，取决于 device extension、queue 和
 * synchronization 的控制权。当前阶段只确认相关 class/method 是否存在，不实例化
 * Mojang backend，也不推断它已经支持 hardware ray tracing。</p>
 */
public final class MinecraftVulkanBackendProbe {
    private MinecraftVulkanBackendProbe() {
    }

    public static Result capture() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = MinecraftVulkanBackendProbe.class.getClassLoader();
        }

        return new Result(
                isClassVisible(loader, "com.mojang.blaze3d.vulkan.VulkanInstance"),
                isClassVisible(loader, "com.mojang.blaze3d.vulkan.VulkanPhysicalDevice"),
                isClassVisible(loader, "com.mojang.blaze3d.vulkan.VulkanDevice"),
                hasMethod(loader,
                        "com.mojang.blaze3d.vulkan.VulkanPhysicalDevice",
                        "hasDeviceExtension",
                        String.class),
                hasMethod(loader,
                        "com.mojang.blaze3d.vulkan.VulkanDevice",
                        "vkDevice"),
                hasMethod(loader,
                        "com.mojang.blaze3d.vulkan.VulkanDevice",
                        "graphicsQueue"),
                hasMethod(loader,
                        "com.mojang.blaze3d.vulkan.VulkanDevice",
                        "computeQueue")
        );
    }

    private static boolean isClassVisible(ClassLoader loader, String className) {
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private static boolean hasMethod(ClassLoader loader, String owner, String method, Class<?>... parameterTypes) {
        try {
            Class.forName(owner, false, loader).getDeclaredMethod(method, parameterTypes);
            return true;
        } catch (ReflectiveOperationException | LinkageError ex) {
            return false;
        }
    }

    public record Result(
            boolean instanceClassVisible,
            boolean physicalDeviceClassVisible,
            boolean deviceClassVisible,
            boolean physicalDeviceExtensionQueryVisible,
            boolean rawDeviceHandleVisible,
            boolean graphicsQueueVisible,
            boolean computeQueueVisible
    ) {
        public String summary() {
            return "minecraftVulkan(instance=" + instanceClassVisible
                    + ", physicalDevice=" + physicalDeviceClassVisible
                    + ", device=" + deviceClassVisible
                    + ", extensionQuery=" + physicalDeviceExtensionQueryVisible
                    + ", rawDeviceHandle=" + rawDeviceHandleVisible
                    + ", graphicsQueue=" + graphicsQueueVisible
                    + ", computeQueue=" + computeQueueVisible + ")";
        }
    }
}
