package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeAutoWorldLoader;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeCameraPoseController;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeScreenshotCapture;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderFrameTiming;

@Mixin(value = Minecraft.class, remap = false)
public abstract class MinecraftMixin {
    @Inject(
            method = "setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeSetLevel(ClientLevel level, CallbackInfo callbackInfo) {
        RenderObservationHooks.worldChanged(level);
    }

    @Inject(
            method = "runTick(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/texture/TextureManager;tick()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterTextureAnimationsTick(boolean advanceGameTime, CallbackInfo callbackInfo) {
        RenderObservationHooks.textureAnimationsTick();
    }

    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beforeRenderFrame(boolean tick, CallbackInfo callbackInfo) {
        Minecraft minecraft = (Minecraft) (Object) this;
        MinecraftRenderFrameTiming.beginFrame();
        SmokeCameraPoseController.beforeRenderFrame(minecraft);
        RenderObservationHooks.frameThrottleState(minecraft);
        RenderObservationHooks.frameStart(tick);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;configure(Lcom/mojang/blaze3d/systems/GpuSurface$Configuration;)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeSurfaceConfigure(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.CONFIGURE);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;configure(Lcom/mojang/blaze3d/systems/GpuSurface$Configuration;)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterSurfaceConfigure(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.CONFIGURE);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;acquireNextTexture()V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeSurfaceAcquire(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.ACQUIRE);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;acquireNextTexture()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterSurfaceAcquire(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.ACQUIRE);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/DeltaTracker$Timer;advanceRealTime(J)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeFrameUpdate(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_UPDATE);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterFrameUpdate(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_UPDATE);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeGameRendererExtract(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_UPDATE);
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.GAME_EXTRACT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterGameRendererExtract(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.GAME_EXTRACT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/RenderSystem;executePendingTasks()V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeExecutePendingTasks(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.EXECUTE_PENDING_TASKS);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/RenderSystem;executePendingTasks()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterExecutePendingTasks(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.EXECUTE_PENDING_TASKS);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeGameRendererRender(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.GAME_RENDER);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterGameRendererRender(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.GAME_RENDER);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;blitFromTexture(Lcom/mojang/blaze3d/systems/CommandEncoder;Lcom/mojang/blaze3d/textures/GpuTextureView;)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeSurfaceBlit(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.SURFACE_BLIT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;blitFromTexture(Lcom/mojang/blaze3d/systems/CommandEncoder;Lcom/mojang/blaze3d/textures/GpuTextureView;)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterSurfaceBlit(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.SURFACE_BLIT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/TimerQuery;endProfile()V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeGpuQueryEnd(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.GPU_QUERY);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/TimerQuery;endProfile()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterGpuQueryEnd(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.GPU_QUERY);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeSubmit(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.SUBMIT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterSubmit(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.SUBMIT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;present()V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeSurfacePresent(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.SURFACE_PRESENT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;present()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterSurfacePresent(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.SURFACE_PRESENT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;endFrame()V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforePostPresent(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.POST_PRESENT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;endFrame()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterPostPresent(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.POST_PRESENT);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V",
                    ordinal = 0,
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$beginTailCleanupAfterSubmit(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.TAIL_CLEANUP);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V"
            ),
            remap = false
    )
    private void mcvulkanrt$endTailCleanupBeforeFrameLimiter(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.TAIL_CLEANUP);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeFrameLimiter(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_LIMITER);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterFrameLimiter(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_LIMITER);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/components/DebugScreenOverlay;logFrameDuration(J)V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforeFpsUpdate(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.TAIL_CLEANUP);
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FPS_UPDATE);
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At("TAIL"),
            remap = false
    )
    private void mcvulkanrt$afterFpsUpdate(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FPS_UPDATE);
    }

    @Inject(method = "renderFrame(Z)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$afterRenderFrame(boolean tick, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_HOOK);
        try {
            RenderObservationHooks.frameEnd();
            MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_SMOKE);
            try {
                SmokeAutoWorldLoader.afterRenderFrame((Minecraft) (Object) this);
                SmokeScreenshotCapture.afterRenderFrame((Minecraft) (Object) this);
            } finally {
                MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_SMOKE);
            }
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_HOOK);
        }
        MinecraftRenderFrameTiming.endFrame();
    }
}
