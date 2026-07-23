package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.minecraft.McBridgeHooks;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainTrackingCapture;

/** Captures Vanilla's double-buffered membership facts immediately before CFR flips them. */
@Mixin(value = LevelExtractor.class, remap = false)
public abstract class LevelExtractorMembershipMixin {
    @Shadow
    private ClientLevel level;

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientChunkCache;flipUpdateTrackingSets()V",
                    shift = At.Shift.BEFORE,
                    remap = false
            ),
            remap = false
    )
    private void mcvulkanrt$captureTerrainMembershipBeforeFlip(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        McBridgeHooks.onTerrainMembership(McTerrainTrackingCapture.capture(level.getChunkSource()));
    }
}
