package top.ceroxe.mcvulkanrt.mixin.accessor;

import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding", remap = false)
public interface TextureBindingAccessor {
    @Accessor("location")
    Identifier mcvulkanrt$location();
}
