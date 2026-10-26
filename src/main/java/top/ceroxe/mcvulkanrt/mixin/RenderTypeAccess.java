package top.ceroxe.mcvulkanrt.mixin;
import net.minecraft.client.renderer.rendertype.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(RenderType.class)
public interface RenderTypeAccess {
    @Accessor("state") RenderSetup mcvulkanrt$setup();
}
