package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Emits only after the private model reload apply transaction returns successfully. */
@Mixin(ModelManager.class)
abstract class ModelManagerMixin {
    @Inject(method = "apply", at = @At("RETURN"))
    private void mcvulkanrt$afterModelReload(CallbackInfo callback) {
        emit(McAuthorityEventType.MODEL_RESOURCES_RELOADED);
    }

    private static void emit(McAuthorityEventType type) {
        McAuthorityObservers.emit(
                type, 0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
