package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vulkan.VulkanQueue;
import org.lwjgl.vulkan.VkQueue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.renderer.rt.device.VulkanQueueHostSync;

/** Makes Mojang queue-idle operations share the RT queue host lock. */
@Mixin(value = VulkanQueue.class, remap = false)
public abstract class VulkanQueueMixin {
    @Redirect(
            method = "waitIdle()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VK12;vkQueueWaitIdle(Lorg/lwjgl/vulkan/VkQueue;)I"
            ),
            remap = false
    )
    private int mcvulkanrt$externallySynchronizeQueueIdle(VkQueue queue) {
        return VulkanQueueHostSync.waitIdle(queue);
    }
}
