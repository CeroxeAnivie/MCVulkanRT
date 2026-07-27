package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reload-thread-only access used to detach the baked model graph from Minecraft ownership. */
@Mixin(SingleVariant.class)
public interface SingleVariantAccessor {
    @Accessor("model")
    BlockStateModelPart mcvulkanrt$model();
}
