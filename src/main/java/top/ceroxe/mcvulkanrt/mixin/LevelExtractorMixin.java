package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.MinecraftRtBridge;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
    @Inject(method = "setLevel", at = @At("HEAD"))
    private void mcvulkanrt$beginLevelTransition(ClientLevel nextLevel, CallbackInfo callback) {
        MinecraftRtBridge.beginLevelTransition(nextLevel);
    }

    @Inject(method = "setLevel", at = @At("RETURN"))
    private void mcvulkanrt$endLevelTransition(ClientLevel nextLevel, CallbackInfo callback) {
        MinecraftRtBridge.endLevelTransition();
    }

    @Inject(method = "allChanged", at = @At("RETURN"))
    private void mcvulkanrt$allChanged(CallbackInfo callback) {
        MinecraftRtBridge.onAllChanged();
    }
}
