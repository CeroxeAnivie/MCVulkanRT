package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;

/** Emits only after the private model reload apply transaction returns successfully. */
@Mixin(ModelManager.class)
abstract class ModelManagerMixin {
    @Inject(method = "apply", at = @At("RETURN"))
    private void mcvulkanrt$afterModelReload(CallbackInfo callback) {
        long resourceGeneration;
        try {
            resourceGeneration = RtAssetResourceCatalog.publish((ModelManager) (Object) this);
        } catch (Throwable catalogFailure) {
            McAuthorityObservers.markInstallationFailure();
            resourceGeneration = 0L;
        }
        emit(McAuthorityEventType.MODEL_RESOURCES_RELOADED, resourceGeneration);
    }

    private static void emit(McAuthorityEventType type, long resourceGeneration) {
        McAuthorityObservers.emit(
                type, 0, 0L, 0L,
                resourceGeneration, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
