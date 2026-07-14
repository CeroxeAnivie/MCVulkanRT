package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.systems.GpuSurface;
import com.mojang.blaze3d.systems.GpuSurfaceBackend;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the concrete surface backend solely to select the Vulkan transaction path. */
@Mixin(value = GpuSurface.class, remap = false)
public interface GpuSurfaceAccessor {
    @Accessor("backend")
    GpuSurfaceBackend mcvulkanrt$backend();

    /** Completes GpuSurface.present's Java-side ownership transfer after an async WSI token is accepted. */
    @Accessor("hasImageAcquired")
    void mcvulkanrt$setImageAcquired(boolean acquired);
}
