package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.GpuDeviceBackend;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the backend only to establish same-device Vulkan ownership. */
@Mixin(value = GpuDevice.class, remap = false)
public interface GpuDeviceAccessor {
    @Accessor("backend")
    GpuDeviceBackend mcvulkanrt$backend();
}
