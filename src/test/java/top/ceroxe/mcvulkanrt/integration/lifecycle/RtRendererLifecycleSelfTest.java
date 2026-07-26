package top.ceroxe.mcvulkanrt.integration.lifecycle;

/** Host-only G1 fault, concurrency, trace, debt, and throughput gate. */
public final class RtRendererLifecycleSelfTest {
    private RtRendererLifecycleSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        long started = System.nanoTime();
        RtLifecycleFailureSelfTestCases.runAll();
        RtLifecycleConcurrencySelfTestCases.PerformanceSample performance =
                RtLifecycleConcurrencySelfTestCases.runAll();
        long totalNanos = System.nanoTime() - started;
        System.out.printf(
                "G1_HOST_PASS commands=%d elapsedNanos=%d commandsPerSecond=%d maxQueueDepth=%d totalNanos=%d%n",
                performance.commands(),
                performance.elapsedNanos(),
                performance.commandsPerSecond(),
                performance.maxQueueDepth(),
                totalNanos
        );
    }
}
