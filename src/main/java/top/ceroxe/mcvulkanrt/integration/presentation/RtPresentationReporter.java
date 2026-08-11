package top.ceroxe.mcvulkanrt.integration.presentation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Rate-limited G6 world-layer composition diagnostics with a stable smoke marker. */
final class RtPresentationReporter {
    static final String RUNTIME_MARKER = "MCVULKANRT_G6_WORLD_COMPOSITION";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G6");
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;

    private static long nextReportNanos;

    private RtPresentationReporter() {
    }

    static void installed() {
        LOGGER.info("{} installed", RUNTIME_MARKER);
    }

    static void periodic(RtPresentationGateSnapshot snapshot) {
        long now = System.nanoTime();
        if (now < nextReportNanos) return;
        nextReportNanos = now + REPORT_INTERVAL_NANOS;
        report("sample", snapshot);
    }

    static void failure(RtPresentationFailureCode code, Throwable failure) {
        LOGGER.error("{} failed: code={}", RUNTIME_MARKER, code, failure);
    }

    static void finalReport(RtPresentationGateSnapshot snapshot) {
        report("final", snapshot);
    }

    private static void report(String phase, RtPresentationGateSnapshot value) {
        LOGGER.info(
                "{} {} accepted={} readinessRejected={} superseded={} queuedRetired={} imports={}/{} submitted={} releaseExternal={} "
                        + "releaseCpu={} closed={} presented={} retired={} queued={} awaitingSurface={} inFlight={} pendingCpu={} "
                        + "fps={} gpuShared={} readback={} compositions={} repeated={} postWorldReplays={} historyReady={} "
                        + "blitMisses={} readinessSkips={} targetTransitions={} targetMismatch={} historyTextures={} "
                        + "waitCount={} waitMaxNs={} failure={}",
                RUNTIME_MARKER, phase, value.leasesAccepted(), value.leasesRejectedForReadiness(),
                value.queuedLeasesSuperseded(),
                value.queuedLeasesRetiredWithoutSubmission(),
                value.importsCreated(), value.importsReused(), value.gpuSubmissions(),
                value.externalSemaphoreReleases(), value.cpuCompletionReleases(),
                value.leasesClosed(), value.framesPresented(),
                value.framesRetiredForPresentFailure(), value.queuedLease(),
                value.presentationAwaitingSurface(), value.inFlightSubmissionCount(),
                value.pendingCpuCompletionLeases(), value.rtFramesPerSecond(),
                value.gpuSharedPathObserved(), value.cpuReadbackObserved(),
                value.worldCompositions(), value.repeatedWorldCompositions(),
                value.postWorldPresentationReplays(), value.historyReady(),
                value.surfaceBlitMisses(), value.readinessBlitSkips(),
                value.surfaceTargetTransitionFrames(), value.targetMismatchFrames(),
                value.historyTextureCreations(),
                value.contextWaits(), value.contextWaitMaximumNanos(), value.lastFailureCode()
        );
    }
}
