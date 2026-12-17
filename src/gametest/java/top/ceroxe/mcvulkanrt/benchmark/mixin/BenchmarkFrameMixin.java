package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.GlFrameTimeline;
import top.ceroxe.mcvulkanrt.benchmark.CpuFrameTimeline;
import top.ceroxe.mcvulkanrt.benchmark.CpuFrameTimeline.Point;
import top.ceroxe.mcvulkanrt.StartupWarmupGameTest;
import top.ceroxe.mcvulkanrt.StartupWarmupGameTest.StartupLoop;

/** Test-only: includes rendering, presentation and the frame limiter in the sample boundary. */
@Mixin(Minecraft.class)
abstract class BenchmarkFrameMixin {
    @org.spongepowered.asm.mixin.Unique private StartupLoop mcvulkanrt$startupLoop;
    private static final String EXTRACT = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V";
    private static final String RENDER = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V";
    private static final String PRESENT = "Lcom/mojang/blaze3d/systems/GpuSurface;present()V";
    private static final String CONFIGURE = "Lcom/mojang/blaze3d/systems/GpuSurface;configure(Lcom/mojang/blaze3d/systems/GpuSurface$Configuration;)V";
    private static final String ACQUIRE = "Lcom/mojang/blaze3d/systems/GpuSurface;acquireNextTexture()V";
    private static final String BLIT = "Lcom/mojang/blaze3d/systems/GpuSurface;blitFromTexture(Lcom/mojang/blaze3d/systems/CommandEncoder;Lcom/mojang/blaze3d/textures/GpuTextureView;)V";
    private static final String LIMIT = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V";

    @Inject(method = "runTick", at = @At("HEAD"))
    private void cameraShake(boolean advanceGameTime, CallbackInfo ci) {
        if (StartupWarmupGameTest.ENABLED) {
            mcvulkanrt$startupLoop = new StartupLoop();
            mcvulkanrt$startupLoop.begin();
        }
        top.ceroxe.mcvulkanrt.GlassSweepGameTest.beforeFrame();
        top.ceroxe.mcvulkanrt.LampFaceGameTest.beforeFrame();
        top.ceroxe.mcvulkanrt.benchmark.ShadowPathComparison.startFrame();
        top.ceroxe.mcvulkanrt.TerrainGameTest.updateCameraShake(net.minecraft.client.Minecraft.getInstance());
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void completedFrame(boolean advanceGameTime, CallbackInfo ci) {
        FrameProbe.frame();
        if (mcvulkanrt$startupLoop == null) return;
        var client = Minecraft.getInstance();
        var screen = client.gui.screen();
        mcvulkanrt$startupLoop.world = client.level != null;
        mcvulkanrt$startupLoop.screen = screen == null ? "none" : screen.getClass().getSimpleName();
        mcvulkanrt$startupLoop.rtStage = top.ceroxe.mcvulkanrt.RenderStatus.current().detail();
        mcvulkanrt$startupLoop.commit();
        mcvulkanrt$startupLoop = null;
    }

    @Inject(method = "renderFrame", at = @At("HEAD"))
    private void isolateGlassFromAmbientParticles(CallbackInfo ci) {
        CpuFrameTimeline.begin();
        GlFrameTimeline.begin();
        top.ceroxe.mcvulkanrt.GlassSweepGameTest.clearParticlesBeforeRender();
    }
    // CPU-only markers: do not insert more GL commands or GPU timestamp queries.
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=CONFIGURE))
    private void beforeConfigure(CallbackInfo ci){CpuFrameTimeline.mark(Point.CONFIGURE_START);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=CONFIGURE,shift=At.Shift.AFTER))
    private void afterConfigure(CallbackInfo ci){CpuFrameTimeline.mark(Point.CONFIGURE_END);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=ACQUIRE))
    private void beforeAcquire(CallbackInfo ci){CpuFrameTimeline.mark(Point.ACQUIRE_START);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=ACQUIRE,shift=At.Shift.AFTER))
    private void afterAcquire(CallbackInfo ci){CpuFrameTimeline.mark(Point.ACQUIRE_END);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=EXTRACT))
    private void beforeExtract(CallbackInfo ci){CpuFrameTimeline.mark(Point.EXTRACT_START);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=EXTRACT,shift=At.Shift.AFTER))
    private void afterExtract(CallbackInfo ci){CpuFrameTimeline.mark(Point.EXTRACT_END);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=RENDER))
    private void beforeRender(CallbackInfo ci){CpuFrameTimeline.mark(Point.RENDER_START);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=RENDER,shift=At.Shift.AFTER))
    private void afterRender(CallbackInfo ci){CpuFrameTimeline.mark(Point.RENDER_END);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=BLIT))
    private void beforeBlit(CallbackInfo ci){CpuFrameTimeline.mark(Point.BLIT_START);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=BLIT,shift=At.Shift.AFTER))
    private void afterBlit(CallbackInfo ci){CpuFrameTimeline.mark(Point.BLIT_END);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=PRESENT))
    private void beforePresent(CallbackInfo ci){CpuFrameTimeline.mark(Point.PRESENT_START);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=PRESENT,shift=At.Shift.AFTER))
    private void afterPresent(CallbackInfo ci){CpuFrameTimeline.mark(Point.PRESENT_END);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=LIMIT))
    private void beforeLimit(CallbackInfo ci){CpuFrameTimeline.mark(Point.LIMIT_START);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target=LIMIT,shift=At.Shift.AFTER))
    private void afterLimit(CallbackInfo ci){CpuFrameTimeline.mark(Point.LIMIT_END);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V"))
    private void beforeSubmit(CallbackInfo ci){CpuFrameTimeline.mark(Point.SUBMIT_START);GlFrameTimeline.mark(GlFrameTimeline.Point.BEFORE_SUBMIT);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V",shift=At.Shift.AFTER))
    private void afterSubmit(CallbackInfo ci){CpuFrameTimeline.mark(Point.SUBMIT_END);GlFrameTimeline.mark(GlFrameTimeline.Point.AFTER_SUBMIT);}
    @Inject(method="renderFrame",at=@At("RETURN"))
    private void endTimeline(CallbackInfo ci){
        CpuFrameTimeline.end();
        GlFrameTimeline.end();
    }
}
