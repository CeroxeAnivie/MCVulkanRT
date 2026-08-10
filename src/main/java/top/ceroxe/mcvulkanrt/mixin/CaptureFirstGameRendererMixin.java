package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtMinecraftReplayEnvironmentExporter;

/** Exports frame environment after level rendering and before hand/screen/GUI overlays. */
@Mixin(GameRenderer.class)
abstract class CaptureFirstGameRendererMixin {
    @Shadow
    public abstract GameRenderState gameRenderState();

    @Inject(
            method = "renderLevel",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;FLorg/joml/Matrix4fc;)V"
            )
    )
    private void mcvulkanrt$captureVanillaWorldLayer(
            DeltaTracker deltaTracker,
            CallbackInfo callback
    ) {
        RtMinecraftReplayEnvironmentExporter.dumpIfConfigured(gameRenderState());
    }
}
