package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.GameLoadCookie;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.minecraft.McBridgeHooks;

/** Reports only successful CFR lifecycle boundaries; it owns no bridge state. */
@Mixin(value = Minecraft.class, remap = false)
public abstract class MinecraftLifecycleMixin {
    @Inject(
            method = "updateLevelInEngines(Lnet/minecraft/client/multiplayer/ClientLevel;Z)V",
            at = @At("TAIL"),
            remap = false
    )
    private void mcvulkanrt$afterLevelEnginesChanged(
            ClientLevel level,
            boolean stopSound,
            CallbackInfo callbackInfo
    ) {
        McBridgeHooks.onLevelChanged(level);
    }

    @Inject(
            method = "onResourceLoadFinished(Lnet/minecraft/client/GameLoadCookie;)V",
            at = @At("TAIL"),
            remap = false
    )
    private void mcvulkanrt$afterResourceLoadFinished(
            GameLoadCookie loadCookie,
            CallbackInfo callbackInfo
    ) {
        McBridgeHooks.onResourceReloadCompleted();
    }

    @Inject(method = "close()V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$closeBridgeBeforeMinecraftOwners(CallbackInfo callbackInfo) {
        McBridgeHooks.close();
    }
}
