package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Emits only after the private model reload apply transaction returns successfully. */
@Mixin(ModelManager.class)
abstract class ModelManagerMixin {
    @Unique
    private long mcvulkanrt$reloadToken;
    @Unique
    private ResourceManager mcvulkanrt$reloadResources;

    @Inject(method = "reload", at = @At("HEAD"))
    private void mcvulkanrt$beforeModelReload(
            PreparableReloadListener.SharedState currentReload,
            Executor taskExecutor,
            PreparableReloadListener.PreparationBarrier preparationBarrier,
            Executor reloadExecutor,
            CallbackInfoReturnable<CompletableFuture<Void>> callback
    ) {
        mcvulkanrt$reloadToken = RtAssetResourceCatalog.beginReload();
        mcvulkanrt$reloadResources = currentReload.resourceManager();
    }

    @Inject(method = "apply", at = @At("RETURN"))
    private void mcvulkanrt$afterModelReload(CallbackInfo callback) {
        try {
            RtAssetResourceCatalog.prepare(
                    (ModelManager) (Object) this,
                    mcvulkanrt$reloadResources,
                    mcvulkanrt$reloadToken
            );
            mcvulkanrt$reloadResources = null;
        } catch (Throwable catalogFailure) {
            mcvulkanrt$reloadResources = null;
            RtAssetResourceCatalog.abortReload();
            McAuthorityObservers.markInstallationFailure();
            throw catalogFailure;
        }
    }
}
