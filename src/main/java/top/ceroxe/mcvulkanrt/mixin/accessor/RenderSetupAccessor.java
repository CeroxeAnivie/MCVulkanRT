package top.ceroxe.mcvulkanrt.mixin.accessor;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(value = RenderSetup.class, remap = false)
public interface RenderSetupAccessor {
    @Accessor("textures")
    Map<String, Object> mcvulkanrt$textures();

    @Accessor("textureTransform")
    TextureTransform mcvulkanrt$textureTransform();
}
