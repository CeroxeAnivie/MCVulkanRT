package top.ceroxe.mcvulkanrt.benchmark;

import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import top.ceroxe.mcvulkanrt.benchmark.mixin.ThreadingAccessor;

/** Runs the ordinary client/server loops, then rejoins the deterministic test phase. */
public final class RealtimeWindow {
    private static volatile boolean clientShutdownAfterManualInspection;

    private RealtimeWindow() {}

    public static boolean consumeClientShutdownAfterManualInspection() {
        boolean shutdown = clientShutdownAfterManualInspection;
        clientShutdownAfterManualInspection = false;
        return shutdown;
    }

    public static void run(Duration timeout, BooleanSupplier finished) {
        run(timeout, finished, false);
    }

    /** The inspector can finish with either the release file or a normal client shutdown. */
    public static void runManual(Duration timeout, BooleanSupplier finished) {
        run(timeout, finished, true);
    }

    private static void run(Duration timeout, BooleanSupplier finished, boolean allowClientShutdown) {
        ThreadingImpl.checkOnGametestThread("RealtimeWindow.run");
        if (ThreadingImpl.getCurrentPhase() != ThreadingImpl.PHASE_TEST)
            throw new IllegalStateException("Sampling must begin in the test phase");
        Thread test = Thread.currentThread();
        long deadline = System.nanoTime() + timeout.toNanos();
        // Both game threads are parked in their test-task loops. No task may be outstanding here.
        ThreadingAccessor.setPhasesEnabled(false);
        ThreadingImpl.testThread = null;
        ThreadingImpl.CLIENT_SEMAPHORE.release();
        ThreadingImpl.SERVER_SEMAPHORE.release();
        boolean interrupted = false;
        try {
            while (true) {
                if (ThreadingImpl.isGameCrashed())
                    throw new IllegalStateException("Game crashed during real-time sampling", ThreadingImpl.testFailureException);
                if (!ThreadingImpl.isClientRunning) {
                    if (allowClientShutdown) {
                        clientShutdownAfterManualInspection = true;
                        ThreadingImpl.SERVER_SEMAPHORE.release();
                        return;
                    }
                    throw new IllegalStateException("Game stopped during real-time sampling");
                }
                if (finished.getAsBoolean()) return;
                if (System.nanoTime() >= deadline) throw new IllegalStateException("Real-time sample timed out");
                LockSupport.parkNanos(1_000_000L);
                if (Thread.interrupted()) { interrupted = true; throw new IllegalStateException("Sample interrupted"); }
            }
        } finally {
            ThreadingImpl.testThread = test;
            if (!ThreadingImpl.isGameCrashed() && ThreadingImpl.isClientRunning) {
                ThreadingAccessor.setPhasesEnabled(true);
                // No extra semaphore permit: both threads must park before test actions resume.
                ThreadingImpl.enterPhase(ThreadingImpl.PHASE_TEST);
            }
            if (interrupted) test.interrupt();
        }
    }

    public static void waitFor(Duration duration) {
        long until = System.nanoTime() + duration.toNanos();
        run(duration.plusSeconds(5), () -> System.nanoTime() >= until);
    }
}
