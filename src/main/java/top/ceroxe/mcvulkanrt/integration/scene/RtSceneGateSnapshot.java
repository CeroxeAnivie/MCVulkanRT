package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleState;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtProviderStatus;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompilerSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneCompilerSnapshot;

import java.util.Objects;

/** Immutable, bounded G8 correctness, performance, ownership and HUD evidence. */
public record RtSceneGateSnapshot(
        RtSceneTakeoverState takeoverState,
        long acceptedSceneRevision,
        long nextSceneRevision,
        long acceptedResourceGeneration,
        long acceptedSectionResourceClosureGeneration,
        long acceptedDynamicEnvironmentRevision,
        long acceptedDynamicEnvironmentLevelEpoch,
        long actorSatisfiedEnvironmentRevision,
        long transientSatisfiedEnvironmentRevision,
        long transientBlockerKindMask,
        String actorBlockerStatus,
        String transientBlockerStatus,
        int pendingTextureUpdates,
        int maximumPendingTextureUpdates,
        long coalescedTextureUpdates,
        long textureUpdateBackpressure,
        long staleTextureGenerations,
        long textureUpdatesDiscardedOnClose,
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
        int residentSectionMeshes,
        int maximumResidentSectionMeshes,
        long retainedSectionMeshBytes,
        long maximumRetainedSectionMeshBytes,
        long residentMeshUpserts,
        long residentMeshReplacements,
        long residentMeshRemovals,
        long residentMeshRemovalMisses,
        long residentMeshResets,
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
        RtLifecycleState observedLifecycleState,
        RtProviderStatus observedProviderStatus,
        RtLifecycleFailureCode observedLifecycleFailureCode,
        String observedLifecycleFailureType,
        String observedLifecycleFailureDetail,
        RtLifecycleFailureCode lastFailureCode,
        String lastFailureType,
        String lastFailureDetail,
        RtActorSceneCompilerSnapshot actorCompiler,
        RtTransientSceneCompilerSnapshot transientCompiler,
        boolean closed,
        boolean gateFailed
) {
    public RtSceneGateSnapshot {
        Objects.requireNonNull(takeoverState, "takeoverState");
        Objects.requireNonNull(observedLifecycleState, "observedLifecycleState");
        Objects.requireNonNull(observedProviderStatus, "observedProviderStatus");
        Objects.requireNonNull(observedLifecycleFailureCode, "observedLifecycleFailureCode");
        observedLifecycleFailureType = Objects.requireNonNull(
                observedLifecycleFailureType, "observedLifecycleFailureType");
        observedLifecycleFailureDetail = Objects.requireNonNull(
                observedLifecycleFailureDetail, "observedLifecycleFailureDetail");
        Objects.requireNonNull(lastFailureCode, "lastFailureCode");
        lastFailureType = Objects.requireNonNull(lastFailureType, "lastFailureType");
        lastFailureDetail = Objects.requireNonNull(lastFailureDetail, "lastFailureDetail");
        actorBlockerStatus = Objects.requireNonNull(actorBlockerStatus, "actorBlockerStatus");
        transientBlockerStatus = Objects.requireNonNull(
                transientBlockerStatus, "transientBlockerStatus"
        );
    }
}
