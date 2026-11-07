package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy;

@Mixin(ItemFeatureRenderer.class)
abstract class PlayerShadowItemMixin {
    @WrapMethod(method = "prepareSubmit")
    private void item(ItemFeatureRenderer.Submit node, boolean foil, Operation<Void> original) {
        boolean previous = PlayerShadowPolicy.capture(node);
        try { original.call(node, foil); }
        finally { PlayerShadowPolicy.restoreCapture(previous); }
    }
}
