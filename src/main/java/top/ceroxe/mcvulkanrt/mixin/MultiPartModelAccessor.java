package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.multipart.MultiPartModel;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** Reload-thread-only access after vanilla has selected the immutable state-specific subset. */
@Mixin(MultiPartModel.class)
public interface MultiPartModelAccessor {
    @Accessor("models")
    @Nullable List<BlockStateModel> mcvulkanrt$models();
}
