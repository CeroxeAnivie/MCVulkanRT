package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlTransientMemory$Fallback$GlAllocation", remap = false)
public abstract class MCVulkanRTGlFallbackAllocationMixin implements MCVulkanRTGlFallbackAllocationAccessor {
    @Shadow public abstract GlBuffer glBuffer();

    @Override
    public final GlBuffer mcvulkanrt$glBuffer() {
        return glBuffer();
    }
}
