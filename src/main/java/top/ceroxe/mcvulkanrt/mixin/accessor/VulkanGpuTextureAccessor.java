package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes texture ownership solely for same-device presentation validation. */
@Mixin(value = VulkanGpuTexture.class, remap = false)
public interface VulkanGpuTextureAccessor {
    @Accessor("device")
    VulkanDevice mcvulkanrt$device();
}
