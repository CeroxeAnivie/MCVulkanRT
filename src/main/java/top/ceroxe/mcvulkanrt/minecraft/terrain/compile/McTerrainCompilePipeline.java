package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeClock;
import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeJfr;
import top.ceroxe.mcvulkanrt.minecraft.publication.McRendererWorldPublicationSink;
import top.ceroxe.mcvulkanrt.minecraft.publication.McRendererWorldPublisher;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McCompileRequestBacklog;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncBatch;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncCause;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncOwner;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceAdmission;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceAdmissionResult;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotAssembler;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotSource;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCaptureFailure;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCaptureResult;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionCoordinator;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionMailbox;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompletionDrainReport;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

import java.util.Objects;

/**
 * Owner-thread composition of one world/resource generation's bounded terrain compile chain.
 *
 * <p>The component owns transports and workers, but not Minecraft lifecycle or renderer state.
 * Replacing this object therefore severs every asynchronous route from an old ClientLevel or
 * resource generation without teaching the ledger, Mixins, or Renderer Core about one another.</p>
 */
public final class McTerrainCompilePipeline implements AutoCloseable {
    private final Thread ownerThread;
    private final McWorldLedger ledger;
    private final McTerrainPipelineLimits limits;
    private final McTerrainResyncOwner resyncOwner;
    private final McCompileCompletionCoordinator<McSectionSnapshotCompilation> completions;
    private final McSectionCompileFailureCoordinator failureCoordinator;
    private final McSectionCompileFailureMailbox failureMailbox;
    private final McSectionCompileExecutor executor;
    private final McSectionCompileDispatcher dispatcher;
    private final McRendererWorldPublisher publisher;
    private boolean closed;

    public McTerrainCompilePipeline(
            Thread ownerThread,
            McWorldLedger ledger,
            McRendererWorldPublicationSink renderer,
            McTerrainPipelineLimits limits
    ) {
        this(
                ownerThread,
                ledger,
                renderer,
                limits,
                new McSectionSnapshotAssembler()::compile
        );
    }

    public McTerrainCompilePipeline(
            Thread ownerThread,
            McWorldLedger ledger,
            McRendererWorldPublicationSink renderer,
            McTerrainPipelineLimits limits,
            McSectionSnapshotCompiler compiler
    ) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.limits = Objects.requireNonNull(limits, "limits");
        McCompileCompletionMailbox<McSectionSnapshotCompilation> completionMailbox =
                new McCompileCompletionMailbox<>(ownerThread, limits.completionMailboxCapacity());
        completions = new McCompileCompletionCoordinator<>(
                this.ledger, completionMailbox, limits.admittedCompletionCapacity()
        );
        failureMailbox = new McSectionCompileFailureMailbox(
                ownerThread, limits.failureMailboxCapacity()
        );
        resyncOwner = new McTerrainResyncOwner(ownerThread, limits.exactResyncCapacity());
        failureCoordinator = new McSectionCompileFailureCoordinator(failureMailbox, resyncOwner);
        executor = new McSectionCompileExecutor(
                ownerThread,
                limits.compileParallelism(),
                Objects.requireNonNull(compiler, "compiler"),
                completions::offer,
                failureMailbox
        );
        dispatcher = new McSectionCompileDispatcher(
                new McCompileRequestBacklog<>(
                        ownerThread,
                        limits.sourceBacklogCapacity(),
                        limits.maxInteractiveBurst()
                ),
                executor,
                resyncOwner
        );
        publisher = new McRendererWorldPublisher(completions, renderer);
    }

    /**
     * Services terminal worker results before Vanilla reads dirty state for this extraction.
     * Recovery returned here must be applied through LevelExtractor before it clears dirtiness.
     */
    public McTerrainResyncBatch beginExtraction() {
        requireOpenOwner();
        drainCompletions();
        failureCoordinator.drain(limits.failureDrainBudget());
        publisher.publishPending();
        dispatcher.pump(limits.dispatchBudget());
        return resyncOwner.drain();
    }

    /** Admits exact CFR TAIL sources and performs one bounded, observable service cycle. */
    public McTerrainPipelineCycleReport acceptCapture(McTerrainSourceCaptureResult capture) {
        requireOpenOwner();
        McTerrainSourceCaptureResult checked = Objects.requireNonNull(capture, "capture");
        for (McTerrainSourceCaptureFailure failure : checked.failures()) {
            resyncOwner.request(failure.sectionKey(), McTerrainResyncCause.SOURCE_CAPTURE_FAILURE);
            // Recovery ownership is durable before optional telemetry, so a diagnostics defect
            // cannot turn a known capture failure into an unrepairable cleared-dirty section.
            McBridgeJfr.recordSourceCaptureFailure(
                    ledger.version(), checked.sources().capturedNanos(), failure
            );
        }
        McTerrainSourceAdmissionResult<McSectionSnapshotSource> admission =
                McTerrainSourceAdmission.admit(checked.sources(), ledger);
        for (var request : admission.requests()) {
            dispatcher.offer(request);
        }
        McSectionCompileDispatchReport dispatch = dispatcher.pump(limits.dispatchBudget());
        McCompletionDrainReport completionReport = drainCompletions();
        McSectionCompileFailureDrainReport failureReport =
                failureCoordinator.drain(limits.failureDrainBudget());
        RendererWorldPublication publication = publisher.publishPending();
        return new McTerrainPipelineCycleReport(
                checked.sources().sections().size(),
                checked.failures().size(),
                admission.skippedNonResidentSections().size(),
                dispatch,
                completionReport,
                failureReport,
                publication
        );
    }

    public int backlogSize() {
        requireOpenOwner();
        return dispatcher.backlogSize();
    }

    public int inFlightCount() {
        requireOpenOwner();
        return executor.inFlightCount();
    }

    /** Retries the exact unacknowledged lease without servicing Minecraft source work. */
    public RendererWorldPublication publishPending() {
        requireOpenOwner();
        return publisher.publishPending();
    }

    @Override
    public void close() {
        requireOwnerThread();
        if (!closed) {
            closed = true;
            executor.close();
        }
    }

    private McCompletionDrainReport drainCompletions() {
        return completions.drain(limits.completionDrainBudget(), McBridgeClock.nowNanos());
    }

    private void requireOpenOwner() {
        requireOwnerThread();
        if (closed) {
            throw new IllegalStateException("terrain compile pipeline is closed");
        }
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("terrain compile pipeline accessed from non-owner thread");
        }
    }
}
