package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlBuffer;

/** Accesses the fallback allocator's private backing-block record. */
public interface MCVulkanRTGlFallbackAllocationAccessor {
    GlBuffer mcvulkanrt$glBuffer();
}
