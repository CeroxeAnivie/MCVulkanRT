package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.SpriteAnimation;

@Mixin(targets="net.minecraft.client.renderer.texture.SpriteContents$AnimatedTexture")
public abstract class SpriteAnimationMixin {
    @Shadow @Final private List<?> frames;
    @Shadow @Final private int frameRowSize;
    @Shadow @Final private boolean interpolateFrames;
    @Shadow @Final private SpriteContents this$0;
    @Inject(method="createAnimationState",at=@At("RETURN"))
    private void mcvulkanrt$borrowClock(CallbackInfoReturnable<SpriteContents.AnimationState> result) {
        int[] indices=new int[frames.size()],times=new int[frames.size()];
        for(int i=0;i<frames.size();i++) {
            var info=(SpriteAnimation.Frame)frames.get(i);
            indices[i]=info.mcvulkanrt$index(); times[i]=info.mcvulkanrt$time();
        }
        ((top.ceroxe.mcvulkanrt.bridge.SpritePixels)(Object)this$0).mcvulkanrt$animation(new SpriteAnimation(indices,times,frameRowSize,
                interpolateFrames,(SpriteAnimation.Clock)(Object)result.getReturnValue()));
    }
}
