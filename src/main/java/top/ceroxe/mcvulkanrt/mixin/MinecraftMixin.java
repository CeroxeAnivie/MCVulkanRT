package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import com.mojang.blaze3d.systems.GpuSurface;
import com.mojang.blaze3d.systems.SurfaceException;
import com.mojang.blaze3d.vulkan.VulkanGpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.RendererClientLifecycle;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeAutoWorldLoader;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeCameraPoseController;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeScreenshotCapture;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanPresentScheduler;
import top.ceroxe.mcvulkanrt.mixin.accessor.GpuSurfaceAccessor;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.concurrent.CompletableFuture;

@Mixin(value = Minecraft.class, remap = false)
public abstract class MinecraftMixin {
    @Shadow private GpuSurface windowSurface;
    @Shadow private boolean windowSurfaceNeedsReconfiguring;
    @Shadow private boolean surfaceIsInvalid;

    @Inject(
            method = "reloadResourcePacks(ZLnet/minecraft/client/Minecraft$GameLoadCookie;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$observeResourceReload(
            CallbackInfoReturnable<CompletableFuture<Void>> callbackInfo
    ) {
        RendererClientLifecycle.observeResourceReload(callbackInfo.getReturnValue());
    }

    @Inject(
            method = "setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeSetLevel(ClientLevel level, CallbackInfo callbackInfo) {
        RenderObservationHooks.worldChanged(level);
    }

    @Inject(
            method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeDisconnect(
            Screen screen,
            boolean keepResourcePacks,
            boolean stopSound,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.clientLevelCleared();
    }

    @Inject(
            method = "clearClientLevel(Lnet/minecraft/client/gui/screens/Screen;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeClearClientLevel(Screen screen, CallbackInfo callbackInfo) {
        RenderObservationHooks.clientLevelCleared();
    }

    @Inject(method = "close()V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beforeClose(CallbackInfo callbackInfo) {
        MCVulkanRT.shutdownClient();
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
        if (((GpuSurfaceAccessor) (Object) windowSurface).mcvulkanrt$backend() instanceof VulkanGpuSurface vulkanSurface) {
            VulkanPresentScheduler.applyPendingFailureOnRenderThread(vulkanSurface);
        }
        MinecraftRenderFrameTiming.beginFrame();
        VulkanSurfaceFrameTransaction.beginFrame();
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

    @org.spongepowered.asm.mixin.injection.Redirect(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;acquireNextTexture()V"
            ),
            remap = false
    )
    private void mcvulkanrt$delayVulkanSurfaceAcquire(GpuSurface surface) throws SurfaceException {
        boolean vulkanSurface = ((GpuSurfaceAccessor) (Object) surface).mcvulkanrt$backend() instanceof VulkanGpuSurface;
        boolean deferredAcquireOwner = vulkanSurface
                && VulkanPresentScheduler.canOwnDeferredAcquire((VulkanGpuSurface) ((GpuSurfaceAccessor) (Object) surface).mcvulkanrt$backend());
        if (VulkanSurfaceFrameTransaction.deferInitialAcquire(
                deferredAcquireOwner,
                MCVulkanRT.rendererQueries().hasCommittedRenderReplacementFrame()
        )) {
            return;
        }
        surface.acquireNextTexture();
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
        Minecraft minecraft = (Minecraft) (Object) this;
        mcvulkanrt$acquireDeferredVulkanSurfaceAtPresentBoundary(minecraft);
    }

    private void mcvulkanrt$acquireDeferredVulkanSurfaceAtPresentBoundary(Minecraft minecraft) {
        if (!VulkanSurfaceFrameTransaction.requiresLateAcquire()) {
            return;
        }
        if (surfaceIsInvalid || minecraft.getWindow().isMinimized()) {
            VulkanSurfaceFrameTransaction.recordLateAcquireFailure();
            return;
        }
        GpuSurface surface = minecraft.windowSurface();
        if (surface.isAcquired()) {
            VulkanSurfaceFrameTransaction.recordAlreadyAcquiredAtLateBoundary();
            return;
        }
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.ACQUIRE);
        VulkanSurfaceFrameTransaction.recordLateAcquireAttempt();
        try {
            surface.acquireNextTexture();
            VulkanSurfaceFrameTransaction.recordLateAcquireSuccess();
        } catch (SurfaceException exception) {
            if (VulkanSurfaceFrameTransaction.completeLateAcquireUnavailable(surface.isAcquired())) {
                /*
                 * VK_NOT_READY is backpressure, not a damaged swapchain.  The
                 * vanilla renderFrame guards below naturally skip its blit and
                 * present because GpuSurface has not acquired an image.
                 */
                return;
            }
            /* Exact MC recovery state, now applied at the deferred boundary. */
            MCVulkanRT.LOGGER.warn(
                    "Couldn't acquire deferred Vulkan surface texture with config {}: {}",
                    surface.currentConfiguration(),
                    exception
            );
            surfaceIsInvalid = true;
            windowSurfaceNeedsReconfiguring = true;
            VulkanSurfaceFrameTransaction.recordLateAcquireFailure();
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.ACQUIRE);
        }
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
        if (VulkanSurfaceFrameTransaction.consumeLateAcquirePresentationBoundary()) {
            Minecraft minecraft = (Minecraft) (Object) this;
            if (!MCVulkanRT.presentation().presentDeferredMinecraftVulkanFrame(
                    minecraft.gameRenderer.mainRenderTarget()
            )) {
                MCVulkanRT.LOGGER.warn("rt deferred Vulkan presentation mailbox was unavailable at surface blit");
            }
        }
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

    @org.spongepowered.asm.mixin.injection.Redirect(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;present()V"
            ),
            remap = false
    )
    private void mcvulkanrt$presentOnDedicatedVulkanQueueWhenAvailable(GpuSurface surface) {
        /*
         * This redirect is the only unambiguous outer-frame ownership point
         * for WSI present. Instrumenting the original invoke around a redirect
         * can accidentally include later tail work depending on transformer
         * ordering, so time the actual scheduler transfer or vkQueuePresentKHR
         * call here. It is smoke-only timing state and allocates nothing.
         */
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.SURFACE_PRESENT);
        try {
            if (((GpuSurfaceAccessor) (Object) surface).mcvulkanrt$backend() instanceof VulkanGpuSurface vulkanSurface
                    && VulkanPresentScheduler.enqueue(vulkanSurface)) {
                ((GpuSurfaceAccessor) (Object) surface).mcvulkanrt$setImageAcquired(false);
                return;
            }
            surface.present();
            VulkanSurfaceFrameTransaction.confirmSynchronousWsiPresentation();
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.SURFACE_PRESENT);
        }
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
        VulkanSurfaceFrameTransaction.endFrame();
    }
}
