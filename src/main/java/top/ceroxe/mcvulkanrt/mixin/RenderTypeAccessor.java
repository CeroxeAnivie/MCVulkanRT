package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read-only access to the immutable state which defines one vanilla render pass. */
@Mixin(RenderType.class)
public interface RenderTypeAccessor {
    @Accessor("state")
    RenderSetup mcvulkanrt$state();

    @Accessor("name")
    String mcvulkanrt$name();
}
