package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.player.LocalPlayer;
import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.RtModelCaptureSubmitCollector;
import top.ceroxe.mcvulkanrt.bridge.VanillaSubmitCaptureContext;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;

@Mixin(value = GameRenderer.class, remap = false)
public abstract class GameRendererMixin {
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

    @Redirect(
            method = "renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;FLorg/joml/Matrix4fc;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V"
            ),
            remap = false
    )
    private void mcvulkanrt$captureFirstPersonSubmissions(
            ItemInHandRenderer renderer,
            float frameInterp,
            PoseStack poseStack,
            SubmitNodeCollector submitNodeCollector,
            LocalPlayer player,
            int lightCoords,
            CameraRenderState cameraState,
            float deltaPartialTick,
            Matrix4fc modelViewMatrix
    ) {
        if (!RenderObservationHooks.renderReplacementOwnsWorldTail()) {
            renderer.submitHandsWithItems(frameInterp, poseStack, submitNodeCollector, player, lightCoords);
            return;
        }
        try (VanillaSubmitCaptureContext.CaptureSession session =
                     VanillaSubmitCaptureContext.openFirstPerson(cameraState, modelViewMatrix)) {
            renderer.submitHandsWithItems(
                    frameInterp,
                    poseStack,
                    RtModelCaptureSubmitCollector.INSTANCE,
                    player,
                    lightCoords
            );
            session.commit();
        }
    }
}
