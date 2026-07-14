package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Narrow WSI access surface for the renderer-owned present scheduler.
 *
 * <p>The scheduler never records a blit or chooses an image. Minecraft still
 * owns acquire and blit; it transfers only the already-signaled image token
 * to a same-family present queue.</p>
 */
@Mixin(value = VulkanGpuSurface.class, remap = false)
public interface VulkanGpuSurfaceAccessor {
    @Accessor("device")
    VulkanDevice mcvulkanrt$device();

    @Accessor("swapchain")
    long mcvulkanrt$swapchain();

    @Accessor("presentSemaphores")
    long[] mcvulkanrt$presentSemaphores();

    @Accessor("acquireSemaphores")
    long[] mcvulkanrt$acquireSemaphores();

    @Accessor("currentAcquireSemaphore")
    int mcvulkanrt$currentAcquireSemaphore();

    @Accessor("currentImageIndex")
    int mcvulkanrt$currentImageIndex();

    @Accessor("currentImageIndex")
    void mcvulkanrt$setCurrentImageIndex(int index);

    @Accessor("swapchainSuboptimal")
    void mcvulkanrt$setSwapchainSuboptimal(boolean value);

    @Accessor("swapchainOutOfDate")
    void mcvulkanrt$setSwapchainOutOfDate(boolean value);

}
