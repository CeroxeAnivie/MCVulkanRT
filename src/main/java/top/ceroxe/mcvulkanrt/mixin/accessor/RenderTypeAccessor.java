package top.ceroxe.mcvulkanrt.mixin.accessor;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = RenderType.class, remap = false)
public interface RenderTypeAccessor {
    @Accessor("state")
    RenderSetup mcvulkanrt$state();

    @Accessor("name")
    String mcvulkanrt$name();
}
