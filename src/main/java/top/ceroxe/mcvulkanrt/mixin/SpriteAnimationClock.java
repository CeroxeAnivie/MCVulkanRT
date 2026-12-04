package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.bridge.SpriteAnimation;
import top.ceroxe.mcvulkanrt.bridge.VisibleBlockAnimations;

@Mixin(SpriteContents.AnimationState.class)
abstract class SpriteAnimationClock implements SpriteAnimation.Clock, VisibleBlockAnimations.State {
    @Shadow private int frame;
    @Shadow private int subFrame;
    @Shadow private boolean isDirty;

    @Override public int mcvulkanrt$frame() { return frame; }
    @Override public int mcvulkanrt$subFrame() { return subFrame; }
    @Override public void mcvulkanrt$redraw() { isDirty = true; }
}
