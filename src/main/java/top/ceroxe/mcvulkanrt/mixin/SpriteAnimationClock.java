package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import top.ceroxe.mcvulkanrt.bridge.SpriteAnimation;

@Mixin(SpriteContents.AnimationState.class)
public interface SpriteAnimationClock extends SpriteAnimation.Clock {
    @Accessor("frame") int mcvulkanrt$frame();
    @Accessor("subFrame") int mcvulkanrt$subFrame();
}
