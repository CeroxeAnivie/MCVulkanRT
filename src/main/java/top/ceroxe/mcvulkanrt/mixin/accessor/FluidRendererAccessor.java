package top.ceroxe.mcvulkanrt.mixin.accessor;

import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = FluidRenderer.class, remap = false)
public interface FluidRendererAccessor {
    @Accessor("fluidModels")
    FluidStateModelSet mcvulkanrt$getFluidModels();
}
