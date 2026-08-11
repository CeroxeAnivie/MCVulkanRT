package top.ceroxe.mcvulkanrt.integration.lifecycle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.TechnologyExecutionEvidence;

/**
 * Low-frequency, public-API-only Provider evidence export.
 *
 * <p>The renderer object never escapes its submission lane. This reporter receives the immutable
 * diagnostics value after a completed Vulkan poll and records scene/frame causality together with
 * the API's technology execution evidence. A five-second cadence keeps the diagnostic path out of
 * the frame hot loop while retaining a first-sample proof for short smoke runs.</p>
 */
final class RtProviderDiagnosticsReporter {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G5");

    private RtProviderDiagnosticsReporter() {
    }

    static void report(long rendererEpoch, RendererDiagnostics diagnostics) {
        RendererDiagnostics.FrameGpuTiming timing = diagnostics.frameGpuTiming();
        TechnologyExecutionSummary technologies = summarize(
                diagnostics.technologyExecutionEvidence());
        LOGGER.info(
                "MCVulkanRT G5 Provider diagnostics: epoch={} status={} "
                        + "acceptedSceneRevision={} submittedFrameSequence={} completedFrameSequence={} "
                        + "residentMeshes={} residentInstances={} "
                        + "gpuTiming=enabled:{}/samples:{}/dropped:{}/failed:{}/"
                        + "avgTraceNanos:{}/avgPostNanos:{}/avgTotalNanos:{}/maxTotalNanos:{} "
                        + "technologyExecution=disabled:{}/unavailable:{}/negotiated:{}/ready:{}/"
                        + "submitted:{}/active:{}/fallbackPending:{}/degraded:{}/failed:{}/"
                        + "recorded:{}/queueAccepted:{}/gpuCompleted:{}/outputs:{}",
                rendererEpoch,
                diagnostics.status(),
                diagnostics.latestAcceptedSceneRevision(),
                diagnostics.latestSubmittedFrameSequence(),
                diagnostics.latestCompletedFrameSequence(),
                diagnostics.residentMeshes(),
                diagnostics.residentInstances(),
                timing.enabled(),
                timing.completedSamples(),
                timing.droppedSamples(),
                timing.failedSamples(),
                timing.averageTraceNanos(),
                timing.averagePostTraceNanos(),
                timing.averageTotalNanos(),
                timing.maxTotalNanos(),
                technologies.disabled(),
                technologies.unavailable(),
                technologies.negotiated(),
                technologies.ready(),
                technologies.submitted(),
                technologies.active(),
                technologies.fallbackPending(),
                technologies.degraded(),
                technologies.failed(),
                technologies.recorded(),
                technologies.queueAccepted(),
                technologies.gpuCompleted(),
                technologies.outputs()
        );
    }

    private static TechnologyExecutionSummary summarize(TechnologyExecutionEvidence evidence) {
        long[] healthCounts = new long[TechnologyExecutionEvidence.Health.values().length];
        long recorded = 0L;
        long queueAccepted = 0L;
        long gpuCompleted = 0L;
        long outputs = 0L;
        for (TechnologyExecutionEvidence.Entry entry : evidence.technologies().values()) {
            healthCounts[entry.health().ordinal()]++;
            recorded = saturatedAdd(recorded, entry.recordedCount());
            queueAccepted = saturatedAdd(queueAccepted, entry.queueAcceptedCount());
            gpuCompleted = saturatedAdd(gpuCompleted, entry.gpuCompletedCount());
            outputs = saturatedAdd(outputs, entry.outputCount());
        }
        return new TechnologyExecutionSummary(
                healthCounts[TechnologyExecutionEvidence.Health.DISABLED.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.UNAVAILABLE.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.NEGOTIATED.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.READY.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.SUBMITTED.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.ACTIVE.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.FALLBACK_PENDING.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.DEGRADED.ordinal()],
                healthCounts[TechnologyExecutionEvidence.Health.FAILED.ordinal()],
                recorded, queueAccepted, gpuCompleted, outputs
        );
    }

    private static long saturatedAdd(long left, long right) {
        if (right > Long.MAX_VALUE - left) return Long.MAX_VALUE;
        return left + right;
    }

    private record TechnologyExecutionSummary(
            long disabled,
            long unavailable,
            long negotiated,
            long ready,
            long submitted,
            long active,
            long fallbackPending,
            long degraded,
            long failed,
            long recorded,
            long queueAccepted,
            long gpuCompleted,
            long outputs
    ) {
    }
}
