package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** CPU-owned atlas placement needed before Minecraft releases its upload staging data. */
@Mixin(TextureAtlasSprite.class)
public interface TextureAtlasSpriteAccessor {
    @Accessor("padding")
    int mcvulkanrt$padding();
}
