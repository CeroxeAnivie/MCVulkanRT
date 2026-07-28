package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The image is copied synchronously; this accessor never exposes it to a worker or cache. */
@Mixin(SpriteContents.class)
public interface SpriteContentsAccessor {
    @Accessor("originalImage")
    NativeImage mcvulkanrt$originalImage();

    /** Read only for its length while freezing the resource-generation definition. */
    @Accessor("byMipLevel")
    NativeImage[] mcvulkanrt$byMipLevel();

}
