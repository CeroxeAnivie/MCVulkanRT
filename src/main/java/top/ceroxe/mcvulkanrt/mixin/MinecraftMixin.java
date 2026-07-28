package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.GameLoadCookie;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Bridges whole-resource-reload success/failure, not individual listener completion. */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Inject(method = "onResourceLoadFinished", at = @At("HEAD"))
    private void mcvulkanrt$beforeResourceReloadSuccess(
            GameLoadCookie loadCookie,
            CallbackInfo callback
    ) {
        RtAssetResourceCatalog.ReloadCommit commit = RtAssetResourceCatalog.sealReload();
        if (commit == null) return;
        McAuthorityObservers.emit(
                McAuthorityEventType.MODEL_RESOURCES_RELOADED,
                0, 0L, commit.reloadToken(), commit.resourceGeneration(),
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }

    @Inject(method = "rollbackResourcePacks", at = @At("HEAD"))
    private void mcvulkanrt$beforeResourceReloadRollback(
            Throwable failure,
            GameLoadCookie loadCookie,
            CallbackInfo callback
    ) {
        RtAssetResourceCatalog.abortReload();
    }

    @Inject(method = "abortResourcePackRecovery", at = @At("HEAD"))
    private void mcvulkanrt$beforeResourceRecoveryAbort(CallbackInfo callback) {
        RtAssetResourceCatalog.abortReload();
    }
}
