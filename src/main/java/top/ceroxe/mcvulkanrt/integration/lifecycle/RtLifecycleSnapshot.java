package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.util.Objects;

/**
 * Immutable point-in-time host evidence. Provider status and health are sampled
 * together on the owner lane before being copied here.
 */
public record RtLifecycleSnapshot(
        long rendererEpoch,
        RtLifecycleState state,
        RtProviderStatus providerStatus,
        RtLifecycleFailureDetail activeFailure,
        int queueDepth,
        int queueCapacity,
        int inFlight,
        long acceptedCommands,
        long completedCommands,
        long deferredFrames,
        long rejectedCommands,
        long failedCommands,
        long maxQueueDepth,
        int outstandingGpuFrameLeases,
        boolean nativeCleanupPending,
        boolean deviceRecoveryPending,
        boolean vulkanInteropAvailable,
        boolean workerAlive,
        boolean cleanupComplete,
        long traceOverwritten,
        long traceDropped
) {
    public RtLifecycleSnapshot {
        state = Objects.requireNonNull(state, "state");
        providerStatus = Objects.requireNonNull(providerStatus, "providerStatus");
        activeFailure = Objects.requireNonNull(activeFailure, "activeFailure");
    }
}
