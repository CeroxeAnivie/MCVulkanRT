package top.ceroxe.mcvulkanrt.mixin;

import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.renderer.rt.device.VulkanQueueHostSync;

/** Makes Mojang timeline submissions share the RT queue host lock. */
@Mixin(targets = "com.mojang.blaze3d.vulkan.VulkanQueue$Submission", remap = false)
public abstract class VulkanQueueSubmissionMixin {
    @Redirect(
            method = "close()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/KHRSynchronization2;vkQueueSubmit2KHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo2$Buffer;J)I"
            ),
            remap = false
    )
    private int mcvulkanrt$externallySynchronizeQueueSubmit(
            VkQueue queue,
            VkSubmitInfo2.Buffer submits,
            long fence
    ) {
        return VulkanQueueHostSync.submit2(queue, submits, fence);
    }
}
