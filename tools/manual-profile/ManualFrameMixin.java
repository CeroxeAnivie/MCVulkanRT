package top.ceroxe.mcvulkanrt.manualprofile.mixin;

import top.ceroxe.mcvulkanrt.manualprofile.ManualRecording;
import top.ceroxe.mcvulkanrt.manualprofile.ManualFrameEvent;
import top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.benchmark.GlFrameTimeline;

@Mixin(Minecraft.class)
abstract class ManualFrameMixin {
    @Unique private long mcvulkanrt$manualOrdinal;
    @Unique private ManualFrameEvent mcvulkanrt$manualFrame;
    @Unique private ClientLevel mcvulkanrt$lastLevel;
    @Unique private long mcvulkanrt$worldSerial;

    @Inject(method="renderFrame", at=@At("HEAD"))
    private void onBegin(CallbackInfo ci) {
        if (!ManualRecording.active) return;
        Minecraft client = (Minecraft)(Object)this;
        ManualFrameEvent frame = ManualPumpTiming.takeFrame();
        frame.ordinal = ++mcvulkanrt$manualOrdinal;
        frame.inWorld = client.level != null;
        frame.paused = client.isPaused();
        frame.focused = client.isWindowActive();
        frame.cpuStart = System.nanoTime();
        frame.begin();
        if (client.level != mcvulkanrt$lastLevel) {
            mcvulkanrt$lastLevel = client.level;
            ++mcvulkanrt$worldSerial;
        }
        if (frame.inWorld) {
            var camera = client.gameRenderer.mainCamera();
            if (camera.isInitialized() && camera.entity() != null && camera.entity().level() == client.level) {
                var pos = camera.position();
                frame.cameraWorld = mcvulkanrt$worldSerial;
                frame.cameraX = pos.x;
                frame.cameraY = pos.y;
                frame.cameraZ = pos.z;
            }
        }
        mcvulkanrt$manualFrame = frame;
        GlFrameTimeline.begin();
    }

    @Inject(method="renderFrame", at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V"))
    private void beforeSubmit(CallbackInfo ci) { GlFrameTimeline.mark(GlFrameTimeline.Point.BEFORE_SUBMIT); }

    @Inject(method="renderFrame", at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V",shift=At.Shift.AFTER))
    private void afterSubmit(CallbackInfo ci) { GlFrameTimeline.mark(GlFrameTimeline.Point.AFTER_SUBMIT); }

    @Inject(method="renderFrame", at=@At("RETURN"))
    private void onEnd(CallbackInfo ci) {
        if (mcvulkanrt$manualFrame == null) return;
        GlFrameTimeline.end();
        mcvulkanrt$manualFrame.cpuEnd = System.nanoTime();
        mcvulkanrt$manualFrame.commit();
        ManualPumpTiming.afterRender(mcvulkanrt$manualFrame.ordinal);
        mcvulkanrt$manualFrame = null;
    }
}
