package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;

import java.util.Objects;

/** Immutable, bounded G8 correctness, performance, ownership and HUD evidence. */
public record RtSceneGateSnapshot(
        RtSceneTakeoverState takeoverState,
        long acceptedSceneRevision,
        long nextSceneRevision,
        long acceptedResourceGeneration,
        int pendingResults,
        int maximumPendingResults,
        int openResultLeases,
        int pendingRetirements,
        int acceptedRetirements,
        boolean prepared,
        boolean inFlight,
        boolean resetPending,
        long transactionsBuilt,
        long transactionsAdmitted,
        long transactionsAccepted,
        long admissionBackpressure,
        long retryDeferredTicks,
        long currentRetryBackoffNanos,
        long maximumRetryBackoffNanos,
        long applyFailures,
        long staleResults,
        long resultsAccepted,
        long resultsReleased,
        long retirementsAccepted,
        long resetsRequested,
        long resetsAccepted,
        long upsertedTextures,
        long upsertedMaterials,
        long upsertedMeshes,
        long upsertedInstances,
        long removedMeshes,
        long removedInstances,
        long assemblyP95Nanos,
        long assemblyMaximumNanos,
        long assemblySecondMaximumNanos,
        long applyP95Nanos,
        long applyMaximumNanos,
        long applySecondMaximumNanos,
        long timedApplyCompletions,
        long untimedApplyCompletions,
        long applyQueueP95Nanos,
        long applyQueueMaximumNanos,
        long applyQueueSecondMaximumNanos,
        long applyObservationP95Nanos,
        long applyObservationMaximumNanos,
        long applyObservationSecondMaximumNanos,
        long applyWallP95Nanos,
        long applyWallMaximumNanos,
        long applyWallSecondMaximumNanos,
        RtLifecycleFailureCode lastFailureCode,
        String lastFailureType,
        boolean closed,
        boolean gateFailed
) {
    public RtSceneGateSnapshot {
        Objects.requireNonNull(takeoverState, "takeoverState");
        Objects.requireNonNull(lastFailureCode, "lastFailureCode");
        lastFailureType = Objects.requireNonNull(lastFailureType, "lastFailureType");
    }
}
