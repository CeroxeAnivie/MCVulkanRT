package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Appends RT composition to Minecraft's current command buffer, after its
 * target clear and before its own frame-end submit/surface present.
 */
@Mixin(value = VulkanCommandEncoder.class, remap = false)
public interface VulkanCommandEncoderAccessor {
    @Accessor("device")
    VulkanDevice mcvulkanrt$device();

    @Invoker("commandBuffer")
    VkCommandBuffer mcvulkanrt$currentCommandBuffer();
}
