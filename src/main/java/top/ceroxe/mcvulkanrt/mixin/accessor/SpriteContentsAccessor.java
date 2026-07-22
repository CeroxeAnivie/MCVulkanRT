package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read-only bridge access to Minecraft's already-generated sprite mip chain. */
@Mixin(value = SpriteContents.class, remap = false)
public interface SpriteContentsAccessor {
    @Accessor("byMipLevel")
    NativeImage[] mcvulkanrt$byMipLevel();
}
