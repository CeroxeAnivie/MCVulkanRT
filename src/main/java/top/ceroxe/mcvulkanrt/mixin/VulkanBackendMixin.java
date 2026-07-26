package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vulkan.VulkanBackend;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.Collection;
import java.util.Set;

/**
 * Extends Minecraft's logical-device contract with the two platform handle
 * transports required for a GPU-only RT frame handoff.
 */
@Mixin(VulkanBackend.class)
abstract class VulkanBackendMixin {
    private static final Set<String> MCVULKANRT_EXTERNAL_HANDLE_EXTENSIONS = Set.of(
            "VK_KHR_external_memory_win32",
            "VK_KHR_external_semaphore_win32"
    );

    @ModifyArg(
            method = "createDevice",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/vulkan/VulkanBackend;createDevice(Ljava/util/Collection;Lcom/mojang/blaze3d/vulkan/VulkanPhysicalDevice;Ljava/util/Set;)Lorg/lwjgl/vulkan/VkDevice;"
            ),
            index = 0
    )
    private Collection<String> mcvulkanrt$enableExternalHandleExtensions(
            Collection<String> minecraftExtensions
    ) {
        // VulkanBackend passes this same mutable set to VulkanDevice after native
        // creation. Mutating it in place keeps diagnostics and feature authority
        // identical to the extensions supplied to vkCreateDevice.
        minecraftExtensions.addAll(MCVULKANRT_EXTERNAL_HANDLE_EXTENSIONS);
        return minecraftExtensions;
    }
}
