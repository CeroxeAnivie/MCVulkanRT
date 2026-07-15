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
        frameEndTelemetry.timing().telemetry().record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        hooks.consumePendingCapability();
        frameEndTelemetry.timing().acceptCore().record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        RendererFrameUpdate update = hooks.drainFrameUpdate();
        hooks.observeUpdateStages(update);
        hooks.publishBootstrapGeneration(update);
        frameEndTelemetry.timing().drain().record(System.nanoTime() - stageStart);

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
        frameEndTelemetry.timing().acceptCore().record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        if (readyBeforeSubmission && accepted) {
            hooks.rememberSubmittedUpdate(update);
        }
        frameEndTelemetry.timing().remember().record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        boolean logRtCoreUpdate = hooks.shouldLogRtCoreFrameUpdate(update);
        frameEndTelemetry.timing().logGate().record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        RendererFrameUpdate backfillUpdate = hooks.maybeSubmitRtMeshBackfill(update);
        if (backfillUpdate != null) {
            logRtCoreUpdate |= hooks.shouldLogRtCoreFrameUpdate(backfillUpdate);
        }
        frameEndTelemetry.timing().backfill().record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        if (logRtCoreUpdate) {
            rtCore.refreshDiagnosticSummary();
            hooks.logRtCoreUpdate();
        }
        long frameEnds = hooks.nextObservedFrameEnd();
        hooks.runFrameEndDiagnostics(frameEnds);
        frameEndTelemetry.timing().diagnostics().record(System.nanoTime() - stageStart);

        long totalNanos = System.nanoTime() - totalStart;
        frameEndTelemetry.timing().total().record(totalNanos);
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
