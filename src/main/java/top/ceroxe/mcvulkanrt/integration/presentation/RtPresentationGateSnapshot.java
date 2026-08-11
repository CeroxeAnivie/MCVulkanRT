package top.ceroxe.mcvulkanrt.integration.presentation;

import java.util.Objects;

/** Immutable G10 ownership, GPU-shared presentation, latency and failure evidence. */
public record RtPresentationGateSnapshot(
        long leasesAccepted,
        long leasesRejectedForReadiness,
        long queuedLeasesSuperseded,
        long queuedLeasesRetiredWithoutSubmission,
        long importsCreated,
        long importsReused,
        long gpuSubmissions,
        long externalSemaphoreReleases,
        long cpuCompletionReleases,
        long leasesClosed,
        long framesPresented,
        long framesRetiredForPresentFailure,
        long surfaceBlitMisses,
        long readinessBlitSkips,
        long surfaceTargetTransitionFrames,
        long targetMismatchFrames,
        long historyTextureCreations,
        long contextWaits,
        long contextWaitMaximumNanos,
        long lastFrameSequence,
        long lastRenderedSceneRevision,
        long lastPresentedNanos,
        int rtFramesPerSecond,
        int importedImageCount,
        int inFlightSubmissionCount,
        int pendingCpuCompletionLeases,
        boolean queuedLease,
        boolean presentationAwaitingSurface,
        boolean gpuSharedPathObserved,
        boolean cpuReadbackObserved,
        RtPresentationFailureCode lastFailureCode,
        String lastFailureType,
        String lastFailureMessage,
        boolean closed,
        boolean gateFailed,
        long worldCompositions,
        long repeatedWorldCompositions,
        long postWorldPresentationReplays,
        boolean historyReady
) {
    public RtPresentationGateSnapshot {
        Objects.requireNonNull(lastFailureCode, "lastFailureCode");
        Objects.requireNonNull(lastFailureType, "lastFailureType");
        Objects.requireNonNull(lastFailureMessage, "lastFailureMessage");
    }
}
