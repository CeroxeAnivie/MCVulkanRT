package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Primitive view of one already-validated SpriteContents animation frame. */
@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$FrameInfo")
public interface SpriteAnimationFrameAccessor {
    @Accessor("index")
    int mcvulkanrt$index();

    @Accessor("time")
    int mcvulkanrt$time();
}
