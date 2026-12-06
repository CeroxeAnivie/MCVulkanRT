package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.GlFrameTimeline;
import top.ceroxe.mcvulkanrt.StartupWarmupGameTest;
import top.ceroxe.mcvulkanrt.StartupWarmupGameTest.StartupLoop;

/** Test-only: includes rendering, presentation and the frame limiter in the sample boundary. */
@Mixin(Minecraft.class)
abstract class BenchmarkFrameMixin {
    @org.spongepowered.asm.mixin.Unique private StartupLoop mcvulkanrt$startupLoop;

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
        GlFrameTimeline.begin();
        top.ceroxe.mcvulkanrt.GlassSweepGameTest.clearParticlesBeforeRender();
    }
    @Inject(method="renderFrame",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V"))
    private void beforeSubmit(CallbackInfo ci){GlFrameTimeline.mark(GlFrameTimeline.Point.BEFORE_SUBMIT);}
    @Inject(method="renderFrame",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V",shift=At.Shift.AFTER))
    private void afterSubmit(CallbackInfo ci){GlFrameTimeline.mark(GlFrameTimeline.Point.AFTER_SUBMIT);}
    @Inject(method="renderFrame",at=@At("RETURN"))
    private void endTimeline(CallbackInfo ci){
        GlFrameTimeline.end();
        top.ceroxe.mcvulkanrt.trailer.TrailerDirectorGameTest.onRenderFrameEnd();
    }
}
