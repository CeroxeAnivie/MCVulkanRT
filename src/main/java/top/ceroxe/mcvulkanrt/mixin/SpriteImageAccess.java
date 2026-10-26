package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Borrow the already-decoded resource image; ownership stays entirely with Minecraft. */
@Mixin(SpriteContents.class)
public interface SpriteImageAccess {
    @Accessor("originalImage") NativeImage mcvulkanrt$image();
}
