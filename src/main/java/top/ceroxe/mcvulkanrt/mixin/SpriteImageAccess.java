package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.bridge.SpriteAnimation;

/** Borrow the already-decoded resource image; ownership stays entirely with Minecraft. */
@Mixin(SpriteContents.class)
public abstract class SpriteImageAccess implements top.ceroxe.mcvulkanrt.bridge.SpritePixels {
    @Shadow @Final private NativeImage originalImage;
    @Unique private SpriteAnimation mcvulkanrt$animation;
    public NativeImage mcvulkanrt$image() { return originalImage; }
    public void mcvulkanrt$animation(SpriteAnimation animation) { mcvulkanrt$animation=animation; }
    public long mcvulkanrt$revision() { return mcvulkanrt$animation==null ? 0 : mcvulkanrt$animation.revision(); }
    public byte[] mcvulkanrt$rgba(int width,int height) {
        return mcvulkanrt$animation==null ? top.ceroxe.mcvulkanrt.bridge.AtlasReader.rgba(originalImage,width,height)
                : mcvulkanrt$animation.rgba(originalImage,width,height);
    }
}
