package top.ceroxe.mcvulkanrt.mixin.accessor;

import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.item.ItemDisplayContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = ItemStackRenderState.class, remap = false)
public interface ItemStackRenderStateAccessor {
    @Accessor("activeLayerCount")
    int mcvulkanrt$activeLayerCount();

    @Accessor("layers")
    ItemStackRenderState.LayerRenderState[] mcvulkanrt$layers();

    @Accessor("displayContext")
    ItemDisplayContext mcvulkanrt$displayContext();
}
