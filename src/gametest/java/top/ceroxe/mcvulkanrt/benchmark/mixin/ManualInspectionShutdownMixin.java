package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.fabricmc.fabric.impl.client.gametest.FabricClientGameTestRunner;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;

import java.util.concurrent.locks.LockSupport;

@Mixin(value = FabricClientGameTestRunner.class, remap = false)
abstract class ManualInspectionShutdownMixin {
    private static final long SERVER_SHUTDOWN_TIMEOUT_NANOS = 30_000_000_000L;

    @Inject(method = "setupAndCheckFinalGameTestState", at = @At("HEAD"), cancellable = true)
    private static void acceptManualInspectionShutdown(CallbackInfo callback) {
        if (!RealtimeWindow.consumeClientShutdownAfterManualInspection()) return;

        long deadline = System.nanoTime() + SERVER_SHUTDOWN_TIMEOUT_NANOS;
        while (ThreadingImpl.isServerRunning && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000L);
        }
        if (ThreadingImpl.isServerRunning) {
            throw new AssertionError("Integrated server did not stop after manual inspection closed the client");
        }

        MCVulkanRTClient.LOG.info("MC_MANUAL_INSPECTION_SHUTDOWN_OK: client closed by user, integrated server stopped");
        callback.cancel();
    }
}
