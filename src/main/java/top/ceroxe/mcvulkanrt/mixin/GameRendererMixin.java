package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.VanillaSubmitCaptureContext;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;

@Mixin(value = GameRenderer.class, remap = false)
public abstract class GameRendererMixin {
    private static final ThreadLocal<VanillaSubmitCaptureContext.CaptureSession> FIRST_PERSON_HAND_CAPTURE =
            new ThreadLocal<>();

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beforeRenderLevel(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        RenderObservationHooks.gameLevelRenderStart();
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.GAME_LEVEL_SETUP);
    }

    @Inject(
            method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeLevelRendererWorldPass(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.GAME_LEVEL_SETUP);
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.GAME_LEVEL_WORLD);
    }

    @Inject(
            method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterLevelRendererWorldPass(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.GAME_LEVEL_WORLD);
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.GAME_LEVEL_TAIL);
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$afterRenderLevel(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.GAME_LEVEL_TAIL);
        RenderObservationHooks.gameLevelRenderEnd();
    }

    @Inject(
            method = "renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;FLorg/joml/Matrix4fc;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$openFirstPersonHandDiagnostic(
            CameraRenderState cameraState,
            float deltaPartialTick,
            Matrix4fc modelViewMatrix,
            CallbackInfo callbackInfo
    ) {
        VanillaSubmitCaptureContext.CaptureSession previous = FIRST_PERSON_HAND_CAPTURE.get();
        if (previous != null) {
            throw new IllegalStateException("first-person hand diagnostic session re-entered");
        }
        FIRST_PERSON_HAND_CAPTURE.set(VanillaSubmitCaptureContext.openFirstPersonHandDiagnostic(cameraState));
    }

    @Inject(
            method = "renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;FLorg/joml/Matrix4fc;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$closeFirstPersonHandDiagnostic(
            CameraRenderState cameraState,
            float deltaPartialTick,
            Matrix4fc modelViewMatrix,
            CallbackInfo callbackInfo
    ) {
        VanillaSubmitCaptureContext.CaptureSession session = FIRST_PERSON_HAND_CAPTURE.get();
        FIRST_PERSON_HAND_CAPTURE.remove();
        if (session != null) {
            session.commit();
            session.close();
        }
    }
}
