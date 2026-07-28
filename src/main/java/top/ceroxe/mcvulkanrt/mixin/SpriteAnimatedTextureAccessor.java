package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** Reload-thread access to validated vanilla animation metadata; values are copied immediately. */
@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$AnimatedTexture")
public interface SpriteAnimatedTextureAccessor {
    @Accessor("frames")
    List<?> mcvulkanrt$frames();

    @Accessor("frameRowSize")
    int mcvulkanrt$frameRowSize();

    @Accessor("interpolateFrames")
    boolean mcvulkanrt$interpolateFrames();
}
