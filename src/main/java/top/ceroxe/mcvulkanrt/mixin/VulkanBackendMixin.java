package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vulkan.VulkanBackend;
import com.mojang.blaze3d.vulkan.VulkanPhysicalDevice;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.PointerBuffer;
import org.lwjgl.util.vma.Vma;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.renderer.rt.device.MinecraftVulkanDeviceRegistry;

import java.util.Collection;
import java.util.Set;

/**
 * Extends Minecraft's single logical-device request before Vulkan receives it.
 * The RT backend later borrows this device and never creates or destroys a peer.
 */
@Mixin(value = VulkanBackend.class, remap = false)
public abstract class VulkanBackendMixin {
    @Redirect(
            method = "createDevice(Ljava/util/Collection;Lcom/mojang/blaze3d/vulkan/VulkanPhysicalDevice;Ljava/util/Set;)Lorg/lwjgl/vulkan/VkDevice;",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VK12;vkCreateDevice(Lorg/lwjgl/vulkan/VkPhysicalDevice;Lorg/lwjgl/vulkan/VkDeviceCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Lorg/lwjgl/PointerBuffer;)I"
            ),
            remap = false
    )
    private static int mcvulkanrt$createMinecraftVulkanDeviceWithRtFeatures(
            VkPhysicalDevice physicalDevice,
            VkDeviceCreateInfo createInfo,
            VkAllocationCallbacks allocationCallbacks,
            PointerBuffer deviceHandle,
            Collection<String> extensions,
            VulkanPhysicalDevice minecraftPhysicalDevice,
            Set<?> features
    ) {
        return VK12.vkCreateDevice(
                physicalDevice,
                MinecraftVulkanDeviceRegistry.extendDeviceCreateInfo(
                        physicalDevice,
                        minecraftPhysicalDevice,
                        createInfo
                ),
                allocationCallbacks,
                deviceHandle
        );
    }

    @Inject(
            method = "createDevice(Ljava/util/Collection;Lcom/mojang/blaze3d/vulkan/VulkanPhysicalDevice;Ljava/util/Set;)Lorg/lwjgl/vulkan/VkDevice;",
            at = @At("RETURN"),
            remap = false
    )
    private static void mcvulkanrt$recordMinecraftVulkanDevice(
            Collection<String> extensions,
            VulkanPhysicalDevice physicalDevice,
            Set<?> features,
            CallbackInfoReturnable<VkDevice> callbackInfo
    ) {
        MinecraftVulkanDeviceRegistry.recordMinecraftDevice(callbackInfo.getReturnValue());
    }

    @Redirect(
            method = "createVma(Lorg/lwjgl/vulkan/VkDevice;)J",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/util/vma/Vma;vmaCreateAllocator(Lorg/lwjgl/util/vma/VmaAllocatorCreateInfo;Lorg/lwjgl/PointerBuffer;)I"
            ),
            remap = false
    )
    private static int mcvulkanrt$createMinecraftVmaWithDeviceAddress(
            VmaAllocatorCreateInfo createInfo,
            PointerBuffer allocatorHandle
    ) {
        return Vma.vmaCreateAllocator(
                MinecraftVulkanDeviceRegistry.extendVmaAllocatorCreateInfo(createInfo),
                allocatorHandle
        );
    }
}
