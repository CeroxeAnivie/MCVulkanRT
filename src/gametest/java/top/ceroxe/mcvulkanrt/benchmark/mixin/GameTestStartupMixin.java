package top.ceroxe.mcvulkanrt.benchmark.mixin;

import java.util.concurrent.Phaser;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = ThreadingImpl.class, remap = false)
abstract class GameTestStartupMixin {
    @Redirect(method = "runTestThread", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;start()V"))
    private static void registerBeforeStartingTestThread(Thread testThread) {
        // The render thread starts the worker, then enters PHASE_TEST. Register here so it
        // cannot advance the phaser alone and wait on CLIENT_SEMAPHORE before the worker arrives.
        ThreadingImpl.PHASER.register();
        try {
            testThread.start();
        } catch (RuntimeException | Error failure) {
            ThreadingImpl.PHASER.arriveAndDeregister();
            throw failure;
        }
    }

    @Redirect(method = "lambda$runTestThread$0", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/Phaser;register()I"))
    private static int skipWorkerRegistration(Phaser phaser) {
        return phaser.getPhase();
    }
}
