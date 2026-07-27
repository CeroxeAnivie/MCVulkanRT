package top.ceroxe.mcvulkanrt.integration.asset;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;

/** Deterministic worker-start control for cross-stage backpressure tests. */
public final class RtAssetCompilerTestFactory {
    private RtAssetCompilerTestFactory() {
    }

    public static BlockedCompiler blockedWorker(RtAssetBuildValidity validity) {
        CountDownLatch release = new CountDownLatch(1);
        ThreadFactory factory = task -> Thread.ofPlatform().unstarted(() -> {
            awaitUninterruptibly(release);
            task.run();
        });
        return new BlockedCompiler(
                new RtAssetCompiler(validity, 1, 1, 8,
                        RtAssetCompiler.DEFAULT_RESULT_BYTE_CAPACITY,
                        RtAssetCompiler.DEFAULT_PER_RESULT_BYTE_CAPACITY, factory),
                release
        );
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    public record BlockedCompiler(RtAssetCompiler compiler, CountDownLatch release) {
    }
}
