package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.MinecraftRtBridge;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    /** Submits only after 26.2 has extracted the current camera and world state. */
    @Inject(method = "extract", at = @At("RETURN"))
    private void mcvulkanrt$submitExtractedFrame(
            DeltaTracker deltaTracker,
            boolean advanceGameTime,
            CallbackInfo callback
    ) {
        if (advanceGameTime && minecraft.level != null && minecraft.isGameLoadFinished()) {
            CameraRenderState camera = ((GameRenderer) (Object) this)
                    .gameRenderState()
                    .levelRenderState
                    .cameraRenderState;
            MinecraftRtBridge.submitFrame(
                    camera,
                    minecraft.getWindow().getWidth(),
                    minecraft.getWindow().getHeight()
            );
        }
    }

    /** Replaces world color after post effects and before Minecraft starts GUI composition. */
    @Inject(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/fog/FogRenderer;endFrame()V",
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$presentRtWorldBeforeGui(
            DeltaTracker deltaTracker,
            boolean advanceGameTime,
            CallbackInfo callback
    ) {
        if (advanceGameTime && minecraft.level != null && minecraft.isGameLoadFinished()) {
            MinecraftRtBridge.presentLatestFrame(
                    ((GameRenderer) (Object) this).mainRenderTarget()
            );
        }
    }
}
