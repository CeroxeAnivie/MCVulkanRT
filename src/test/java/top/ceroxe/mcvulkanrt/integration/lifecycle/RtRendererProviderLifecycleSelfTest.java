package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.time.Duration;

/** Opens and closes the published Provider without Minecraft or CPU frame readback. */
public final class RtRendererProviderLifecycleSelfTest {
    private static final Duration PROVIDER_TIMEOUT = Duration.ofSeconds(30);

    private RtRendererProviderLifecycleSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        RtRendererLifecycle lifecycle = RtRendererLifecycle.production();
        long openStarted = System.nanoTime();
        RtLifecycleSnapshot opened = lifecycle.startAsync().await(PROVIDER_TIMEOUT);
        long openNanos = System.nanoTime() - openStarted;
        boolean clean = false;
        long closeNanos;
        try {
            RtLifecycleTestSupport.require(opened.state() == RtLifecycleState.READY,
                    "published Provider did not open: " + opened);
            RtLifecycleTestSupport.require(opened.providerStatus() == RtProviderStatus.READY,
                    "published Provider status was not READY");
            RtLifecycleTestSupport.require(opened.vulkanInteropAvailable(),
                    "published Provider did not expose VulkanFrameInterop");
            RtLifecycleTestSupport.require(opened.outstandingGpuFrameLeases() == 0,
                    "published Provider opened with lease debt");
        } finally {
            long closeStarted = System.nanoTime();
            clean = lifecycle.closeAndAwait(PROVIDER_TIMEOUT);
            closeNanos = System.nanoTime() - closeStarted;
        }

        RtLifecycleSnapshot closed = lifecycle.snapshot();
        RtLifecycleTestSupport.require(clean, "published Provider did not close cleanly: " + closed);
        RtLifecycleTestSupport.require(closed.providerStatus() == RtProviderStatus.CLOSED,
                "published Provider did not reach CLOSED");
        RtLifecycleTestSupport.require(closed.outstandingGpuFrameLeases() == 0
                        && !closed.nativeCleanupPending()
                        && !closed.deviceRecoveryPending(),
                "published Provider retained resource debt");
        RtLifecycleTestSupport.require(closed.traceOverwritten() == 0L,
                "published Provider lifecycle trace overwrote evidence");
        System.out.printf(
                "G1_PROVIDER_PASS openNanos=%d closeNanos=%d cleanupComplete=%s%n",
                openNanos,
                closeNanos,
                closed.cleanupComplete()
        );
    }
}
