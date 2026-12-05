package top.ceroxe.mcvulkanrt.benchmark.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Non-core test accessor so the trailer director can cleanly toggle StatusHud without editing src/main. */
@Mixin(targets = "top.ceroxe.mcvulkanrt.StatusHud", remap = false)
public interface TrailerStatusHudAccessor {
    @Accessor("visible")
    static void mcvulkanrt$setVisible(boolean visible) {
        throw new AssertionError();
    }
}
