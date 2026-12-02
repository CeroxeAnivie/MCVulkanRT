package top.ceroxe.mcvulkanrt.manualprofile.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming;

@Mixin(Minecraft.class)
abstract class ManualGapMixin {
    @Inject(method="runTick", at=@At("RETURN"))
    private void tickReturned(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.tickReturn = System.nanoTime();
    }

    @Inject(method="runTick", at=@At("HEAD"))
    private void tickEntered(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.tickEntry = System.nanoTime();
    }

    @Inject(method="runTick", at=@At(value="INVOKE", target="Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V"))
    private void beforePackets(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.packetsStart = System.nanoTime();
    }

    @Inject(method="runTick", at=@At(value="INVOKE", target="Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V", shift=At.Shift.AFTER))
    private void afterPackets(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.packetsEnd = System.nanoTime();
    }

    @Inject(method="runTick", at=@At(value="INVOKE", target="Lnet/minecraft/client/Minecraft;runAllTasks()V", shift=At.Shift.AFTER))
    private void afterTasks(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.tasksEnd = System.nanoTime();
    }

    @Inject(method="runTick", at=@At(value="INVOKE", target="Lnet/minecraft/client/Minecraft;tick()V"))
    private void countTick(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) ++gap.clientTicks;
    }

    @Inject(method="runTick", at=@At(value="INVOKE", target="Lnet/minecraft/client/sounds/SoundManager;updateSource(Lnet/minecraft/client/Camera;)V"))
    private void beforeSound(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.soundStart = System.nanoTime();
    }

    @Inject(method="runTick", at=@At(value="INVOKE", target="Lnet/minecraft/client/MouseHandler;handleAccumulatedMovement()V"))
    private void beforeMouse(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.mouseStart = System.nanoTime();
    }

    @Inject(method="runTick", at=@At(value="INVOKE", target="Lnet/minecraft/client/MouseHandler;handleAccumulatedMovement()V", shift=At.Shift.AFTER))
    private void afterMouse(CallbackInfo ci) {
        var gap = ManualPumpTiming.gap();
        if (gap != null) gap.mouseEnd = System.nanoTime();
    }
}
