package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** G2 observes every successfully applied model reload without creating G7 resource state. */
@Mixin(ModelManager.class)
abstract class G2AuthorityModelManagerMixin {
    @Inject(method = "apply", at = @At("RETURN"))
    private void mcvulkanrt$afterModelReload(CallbackInfo callback) {
        McAuthorityObservers.emit(
                McAuthorityEventType.MODEL_RESOURCES_RELOADED,
                0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
