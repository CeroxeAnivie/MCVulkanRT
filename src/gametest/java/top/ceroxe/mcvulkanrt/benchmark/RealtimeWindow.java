package top.ceroxe.mcvulkanrt.benchmark;

import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import top.ceroxe.mcvulkanrt.benchmark.mixin.ThreadingAccessor;

/** Runs the ordinary client/server loops, then rejoins the deterministic test phase. */
public final class RealtimeWindow {
    private RealtimeWindow() {}

    public static void run(Duration timeout, BooleanSupplier finished) {
        ThreadingImpl.checkOnGametestThread("RealtimeWindow.run");
        if (ThreadingImpl.getCurrentPhase() != ThreadingImpl.PHASE_TEST)
            throw new IllegalStateException("Sampling must begin in the test phase");
        Thread test = Thread.currentThread();
        long deadline = System.nanoTime() + timeout.toNanos();
        var completed=new java.util.concurrent.atomic.AtomicBoolean();
        Thread watchdog=Boolean.getBoolean("mcvulkanrt.benchmarkWatchdog")?watchdog(deadline,completed):null;
        // Both game threads are parked in their test-task loops. No task may be outstanding here.
        ThreadingAccessor.setPhasesEnabled(false);
        ThreadingImpl.testThread = null;
        ThreadingImpl.CLIENT_SEMAPHORE.release();
        ThreadingImpl.SERVER_SEMAPHORE.release();
        boolean interrupted = false;
        try {
            while (!finished.getAsBoolean()) {
                if (ThreadingImpl.isGameCrashed() || !ThreadingImpl.isClientRunning)
                    throw new IllegalStateException("Game stopped during real-time sampling");
                if (System.nanoTime() >= deadline) throw new IllegalStateException("Real-time sample timed out");
                LockSupport.parkNanos(1_000_000L);
                if (Thread.interrupted()) { interrupted = true; throw new IllegalStateException("Sample interrupted"); }
            }
        } finally {
            try {
                if (!ThreadingImpl.isGameCrashed() && ThreadingImpl.isClientRunning) {
                    ThreadingAccessor.setPhasesEnabled(true);
                    // A loop can have passed enterPhase while phases were disabled. Keep
                    // testThread null until every game thread reaches the enabled barrier;
                    // otherwise that loop can park on its task semaphore before arriving.
                    while (ThreadingImpl.PHASER.getUnarrivedParties() > 1
                            && !ThreadingImpl.isGameCrashed() && ThreadingImpl.isClientRunning) {
                        LockSupport.parkNanos(100_000L);
                    }
                    ThreadingImpl.testThread = test;
                    // No extra semaphore permit: both threads must park before test actions resume.
                    ThreadingImpl.enterPhase(ThreadingImpl.PHASE_TEST);
                } else ThreadingImpl.testThread = test;
                if (interrupted) test.interrupt();
            } finally {completed.set(true);if(watchdog!=null)watchdog.interrupt();}
        }
    }
    private static Thread watchdog(long deadline,java.util.concurrent.atomic.AtomicBoolean completed) {
        var thread=new Thread(()->{
            while(!completed.get()&&System.nanoTime()<deadline+10_000_000_000L){
                LockSupport.parkNanos(50_000_000L);if(Thread.interrupted())return;
            }
            if(completed.get())return;
            try {
                var directory=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.directory();
                if(directory==null)directory=java.nio.file.Path.of("benchmark/watchdog");
                java.nio.file.Files.createDirectories(directory);
                var dump=new StringBuilder("Real-time timeout or phase rejoin stalled. Test-only watchdog terminates this client.\n");
                var bean=java.lang.management.ManagementFactory.getThreadMXBean();
                dump.append("phaser=").append(ThreadingImpl.PHASER)
                        .append(", clientPermits=").append(ThreadingImpl.CLIENT_SEMAPHORE.availablePermits())
                        .append(", serverPermits=").append(ThreadingImpl.SERVER_SEMAPHORE.availablePermits()).append('\n');
                for(var info:bean.getThreadInfo(bean.getAllThreadIds(),64))if(info!=null){
                    dump.append(info);
                    for(var frame:info.getStackTrace())dump.append("\tat ").append(frame).append('\n');
                    dump.append('\n');
                }
                java.nio.file.Files.writeString(directory.resolve("watchdog-timeout.txt"),dump);
                System.err.println("BENCHMARK_WATCHDOG_TIMEOUT: evidence="+directory);
            }catch(Exception failure){failure.printStackTrace(System.err);}
            finally {Runtime.getRuntime().halt(124);}
        },"MCVulkanRT-test-watchdog");
        thread.setDaemon(true);thread.start();return thread;
    }

    public static void waitFor(Duration duration) {
        long until = System.nanoTime() + duration.toNanos();
        run(duration.plusSeconds(5), () -> System.nanoTime() >= until);
    }
}
