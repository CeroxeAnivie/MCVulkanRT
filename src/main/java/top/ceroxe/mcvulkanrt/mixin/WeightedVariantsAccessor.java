package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.util.random.WeightedList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reload-thread-only access preserving the exact vanilla weighted-selection table. */
@Mixin(WeightedVariants.class)
public interface WeightedVariantsAccessor {
    @Accessor("list")
    WeightedList<BlockStateModel> mcvulkanrt$list();
}
