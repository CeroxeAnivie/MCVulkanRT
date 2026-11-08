package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import top.ceroxe.mcvulkanrt.bridge.SpriteAnimation;

@Mixin(targets="net.minecraft.client.renderer.texture.SpriteContents$FrameInfo")
public interface SpriteAnimationFrame extends SpriteAnimation.Frame {
    @Accessor("index") int mcvulkanrt$index();
    @Accessor("time") int mcvulkanrt$time();
}
