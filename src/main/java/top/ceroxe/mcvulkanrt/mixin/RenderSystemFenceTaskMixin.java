package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.diagnostics.RenderSystemFenceTaskDiagnostics;

/** Separates fence polling from callback work inside Mojang's fenced-task FIFO. */
@Mixin(value = RenderSystem.class, remap = false)
public abstract class RenderSystemFenceTaskMixin {
    @Inject(method = "queueFencedTask(Ljava/lang/Runnable;)V", at = @At("TAIL"), remap = false)
    private static void mcvulkanrt$recordQueuedTask(Runnable callback, CallbackInfo callbackInfo) {
        RenderSystemFenceTaskDiagnostics.taskQueued(callback);
    }

    @Inject(method = "executePendingTasks()V", at = @At("HEAD"), remap = false)
    private static void mcvulkanrt$beginFenceTaskDrain(CallbackInfo callbackInfo) {
        RenderSystemFenceTaskDiagnostics.beginDrain();
    }

    @Inject(method = "executePendingTasks()V", at = @At("RETURN"), remap = false)
    private static void mcvulkanrt$endFenceTaskDrain(CallbackInfo callbackInfo) {
        RenderSystemFenceTaskDiagnostics.endDrain();
    }

    @Redirect(
            method = "executePendingTasks()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/buffers/GpuFence;awaitCompletion(J)Z"
            ),
            remap = false
    )
    private static boolean mcvulkanrt$timeFencePoll(GpuFence fence, long timeoutNanos) {
        return RenderSystemFenceTaskDiagnostics.awaitFence(() -> fence.awaitCompletion(timeoutNanos));
    }

    @Redirect(
            method = "executePendingTasks()V",
            at = @At(value = "INVOKE", target = "Ljava/lang/Runnable;run()V"),
            remap = false
    )
    private static void mcvulkanrt$timeFenceCallback(Runnable callback) {
        RenderSystemFenceTaskDiagnostics.runCallback(callback);
    }
}
