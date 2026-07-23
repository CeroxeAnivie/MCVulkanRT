package top.ceroxe.mcvulkanrt.renderer.orchestration.transaction;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.RtFrameEndTelemetry;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;

/**
 * Executes the fixed renderer frame-end pass order.
 *
 * <p>This is the Minecraft-specific counterpart to an RDG execution boundary:
 * it does not discover dependencies at runtime, but it owns the order in which
 * immutable scene work becomes native RT work, retention, backfill, and
 * diagnostics. The callbacks retain domain policy in {@code RendererCore};
 * keeping orchestration here prevents the three bootstrap paths from evolving
 * a competing frame-end sequence.</p>
 */
public final class RendererFrameEndCoordinator {
    private final RendererTelemetry telemetry;
    private final RtFrameEndTelemetry frameEndTelemetry;
    private final RendererFrameTransactionExecutor transactionExecutor;
    private final RtCore rtCore;
    private final Hooks hooks;

    public RendererFrameEndCoordinator(
            RendererTelemetry telemetry,
            RtFrameEndTelemetry frameEndTelemetry,
            RendererFrameTransactionExecutor transactionExecutor,
            RtCore rtCore,
            Hooks hooks
    ) {
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        this.frameEndTelemetry = Objects.requireNonNull(frameEndTelemetry, "frameEndTelemetry");
        this.transactionExecutor = Objects.requireNonNull(transactionExecutor, "transactionExecutor");
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
        this.hooks = Objects.requireNonNull(hooks, "hooks");
    }

    /** Runs one bounded frame-end transaction without waiting for worker or GPU completion. */
    public void execute() {
        long totalStart = System.nanoTime();
        long stageStart = totalStart;
        telemetry.onFrameEnd();
        long telemetryNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().telemetry().record(telemetryNanos);

        stageStart = System.nanoTime();
        hooks.consumePendingCapability();
        long capabilityNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().acceptCore().record(capabilityNanos);

        stageStart = System.nanoTime();
        RendererFrameUpdate update = hooks.drainFrameUpdate();
        hooks.observeUpdateStages(update);
        hooks.publishBootstrapGeneration(update);
        long drainNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().drain().record(drainNanos);

        stageStart = System.nanoTime();
        RendererFrameTransactionExecutor.Execution execution = transactionExecutor.submit(
                RendererFrameTransactionExecutor.Source.FRAME_END,
                update
        );
        boolean readyBeforeSubmission = execution.readyForSceneUpdatesBeforeSubmission();
        boolean accepted = execution.accepted();
        if (!accepted) {
            hooks.observeRejectedFrameUpdate();
        }
        long submitNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().acceptCore().record(submitNanos);

        stageStart = System.nanoTime();
        if (readyBeforeSubmission && accepted) {
            hooks.rememberSubmittedUpdate(update);
        }
        long rememberNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().remember().record(rememberNanos);

        stageStart = System.nanoTime();
        boolean logRtCoreUpdate = hooks.shouldLogRtCoreFrameUpdate(update);
        long logGateNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().logGate().record(logGateNanos);

        stageStart = System.nanoTime();
        RendererFrameUpdate backfillUpdate = hooks.maybeSubmitRtMeshBackfill(update);
        if (backfillUpdate != null) {
            logRtCoreUpdate |= hooks.shouldLogRtCoreFrameUpdate(backfillUpdate);
        }
        long backfillNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().backfill().record(backfillNanos);

        stageStart = System.nanoTime();
        if (logRtCoreUpdate) {
            rtCore.refreshDiagnosticSummary();
            hooks.logRtCoreUpdate();
        }
        long frameEnds = hooks.nextObservedFrameEnd();
        hooks.runFrameEndDiagnostics(frameEnds);
        long diagnosticsNanos = System.nanoTime() - stageStart;
        frameEndTelemetry.timing().diagnostics().record(diagnosticsNanos);

        long totalNanos = System.nanoTime() - totalStart;
        frameEndTelemetry.timing().total().record(totalNanos);
        RendererFrameEndStallRecorder.record(
                totalNanos,
                telemetryNanos,
                capabilityNanos,
                drainNanos,
                submitNanos,
                rememberNanos,
                logGateNanos,
                backfillNanos,
                diagnosticsNanos
        );
        frameEndTelemetry.timing().maybeLogSmokeWindow();
        hooks.finishFrameEnd(frameEnds, totalNanos);
    }

    /** Domain callbacks deliberately kept outside generic transaction-execution mechanics. */
    public interface Hooks {
        void consumePendingCapability();

        RendererFrameUpdate drainFrameUpdate();

        void observeUpdateStages(RendererFrameUpdate update);

        void publishBootstrapGeneration(RendererFrameUpdate update);

        void observeRejectedFrameUpdate();

        void rememberSubmittedUpdate(RendererFrameUpdate update);

        boolean shouldLogRtCoreFrameUpdate(RendererFrameUpdate update);

        RendererFrameUpdate maybeSubmitRtMeshBackfill(RendererFrameUpdate update);

        void logRtCoreUpdate();

        long nextObservedFrameEnd();

        void runFrameEndDiagnostics(long frameEnds);

        void finishFrameEnd(long frameEnds, long totalNanos);
    }
}
