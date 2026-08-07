package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reload-thread access to the atlas owner used only while freezing one immutable generation. */
@Mixin(ModelManager.class)
public interface ModelManagerAccessor {
    @Accessor("atlasManager")
    AtlasManager mcvulkanrt$atlasManager();
}
