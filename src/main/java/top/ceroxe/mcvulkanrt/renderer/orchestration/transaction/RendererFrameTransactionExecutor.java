package top.ceroxe.mcvulkanrt.renderer.orchestration.transaction;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCommitPlan;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.rt.RtFrameTraceContext;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Renderer-owned execution boundary for a single immutable frame update.
 *
 * <p>Minecraft hooks may observe the same renderer update from the frame end,
 * terrain bootstrap, or bounded warmup pump.  Those paths must not each decide
 * independently whether an update is valid, nor may they emit incompatible
 * diagnostics.  This owner turns each attempt into one traceable transaction
 * before the native backend sees it.  It is deliberately not a general task
 * graph: resource dependencies remain explicit in {@link RendererFrameUpdate}
 * and {@link RendererFrameCommitPlan}, while this class owns the transition
 * from immutable CPU work to RT ownership.</p>
 */
public final class RendererFrameTransactionExecutor {
    private static final EventType TRANSACTION_EVENT_TYPE = EventType.getEventType(RendererFrameTransactionEvent.class);
    private final AtomicLong nextTraceId = new AtomicLong();
    private final AtomicReference<Snapshot> latestSnapshot = new AtomicReference<>(Snapshot.unavailable());
    private final RtCore rtCore;
    private final RtTakeoverTelemetry takeoverTelemetry;

    public RendererFrameTransactionExecutor(RtCore rtCore, RtTakeoverTelemetry takeoverTelemetry) {
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
        this.takeoverTelemetry = Objects.requireNonNull(takeoverTelemetry, "takeoverTelemetry");
    }

    /**
     * Submits one transaction without polling, waiting, or rebuilding scene
     * state.  The return value is the only acknowledgement a caller needs for
     * renderer-owned retention and backfill decisions.
     */
    public Execution submit(Source source, RendererFrameUpdate update) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(update, "update");

        RtCore.State stateBefore = rtCore.state();
        Transaction transaction = new Transaction(
                nextTraceId.incrementAndGet(),
                source,
                update,
                stateBefore
        );
        boolean accepted = accepts(update);
        if (accepted) {
            RendererFrameCommitPlan plan = update.commitPlan();
            takeoverTelemetry.observeStage(
                    RtTakeoverTelemetry.Stage.FIRST_NATIVE_ACCEPT,
                    "traceId=" + transaction.traceId()
                            + ", source=" + source.token
                            + ", frameSequence=" + update.frameState().sequence()
                            + ", sectionMeshes=" + plan.sectionMeshCount()
                            + ", triangles=" + plan.sectionTriangles()
            );
            long previousTraceId = RtFrameTraceContext.enter(transaction.traceId());
            try {
                rtCore.acceptFrameUpdate(update);
            } finally {
                RtFrameTraceContext.restore(previousTraceId);
            }
        }

        Execution execution = new Execution(
                transaction,
                accepted,
                rtCore.state(),
                rtCore.scenePublicationState()
        );
        latestSnapshot.set(Snapshot.from(execution));
        record(execution);
        return execution;
    }

    /**
     * Returns one atomically-published transaction result.  Unlike a composite
     * diagnostics read, every field here describes exactly one submission
     * decision and therefore remains a valid JFR join key after later frames
     * advance native state.
     */
    public Snapshot latestSnapshot() {
        return latestSnapshot.get();
    }

    /**
     * A terrain mutation, dynamic TLAS content, or queued renderer work is
     * always meaningful, even while Minecraft has not supplied a valid camera
     * state.  Purely empty and camera-less observations must stay outside the
     * native path so they cannot manufacture a false RT frame.
     */
    public static boolean accepts(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        RendererFrameCommitPlan plan = update.commitPlan();
        return plan.hasTerrainWork()
                || plan.dynamicTlasGeometryContent()
                || update.backlogSnapshot().hasPendingRendererWork()
                || update.frameState().valid()
                || plan.dynamicSceneUpdate();
    }

    private static void record(Execution execution) {
        if (!TRANSACTION_EVENT_TYPE.isEnabled()) {
            return;
        }
        RendererFrameTransactionEvent event = new RendererFrameTransactionEvent();
        Transaction transaction = execution.transaction();
        RendererFrameUpdate update = transaction.update();
        RendererFrameCommitPlan plan = update.commitPlan();
        event.traceId = transaction.traceId();
        event.source = transaction.source().ordinal();
        event.frameSequence = update.frameState().sequence();
        event.stateBefore = transaction.stateBefore().ordinal();
        event.stateAfter = execution.stateAfter().ordinal();
        event.accepted = execution.accepted();
        event.publicationGeneration = execution.publication().publicationGeneration();
        event.descriptorGeneration = execution.publication().descriptorGeneration();
        event.worldTlasRevision = execution.publication().worldTlasRevision();
        event.sectionMeshes = plan.sectionMeshCount();
        event.sectionTriangles = plan.sectionTriangles();
        event.removedSections = plan.removedSections().size();
        event.dynamicSceneUpdate = plan.dynamicSceneUpdate();
        event.pendingCpuBuilds = update.backlogSnapshot().pendingCpuBuilds();
        event.pendingRendererWork = update.backlogSnapshot().hasPendingRendererWork();
        event.commit();
    }

    public enum Source {
        FRAME_END("frameEnd"),
        TERRAIN_PREPARATION("terrainPreparation"),
        BOOTSTRAP_PUMP("bootstrapPump"),
        MESH_BACKFILL("meshBackfill");

        private final String token;

        Source(String token) {
            this.token = token;
        }
    }

    /** Immutable handoff input retained by the caller only for this execution. */
    public record Transaction(long traceId, Source source, RendererFrameUpdate update, RtCore.State stateBefore) {
        public Transaction {
            if (traceId <= 0L) {
                throw new IllegalArgumentException("traceId must be positive");
            }
            source = Objects.requireNonNull(source, "source");
            update = Objects.requireNonNull(update, "update");
            stateBefore = Objects.requireNonNull(stateBefore, "stateBefore");
        }
    }

    /** Immutable native-ownership acknowledgement for one submitted transaction. */
    public record Execution(
            Transaction transaction,
            boolean accepted,
            RtCore.State stateAfter,
            RtCore.ScenePublicationState publication
    ) {
        public Execution {
            transaction = Objects.requireNonNull(transaction, "transaction");
            stateAfter = Objects.requireNonNull(stateAfter, "stateAfter");
            publication = Objects.requireNonNull(publication, "publication");
        }

        public boolean readyForSceneUpdatesBeforeSubmission() {
            return transaction.stateBefore() == RtCore.State.READY_FOR_SCENE_UPDATES;
        }
    }

    /** Compact immutable transaction evidence suitable for overlays and smoke. */
    public record Snapshot(
            long traceId,
            Source source,
            long frameSequence,
            RtCore.State stateBefore,
            RtCore.State stateAfter,
            boolean accepted,
            long publicationGeneration,
            long descriptorGeneration,
            long worldTlasRevision
    ) {
        private static final Snapshot UNAVAILABLE = new Snapshot(
                -1L,
                Source.FRAME_END,
                -1L,
                RtCore.State.WAITING_FOR_CAPABILITY,
                RtCore.State.WAITING_FOR_CAPABILITY,
                false,
                -1L,
                -1L,
                -1L
        );

        public Snapshot {
            if (traceId < -1L) {
                throw new IllegalArgumentException("traceId must be -1 or greater");
            }
            if (frameSequence < -1L) {
                throw new IllegalArgumentException("frameSequence must be -1 or greater");
            }
            if (publicationGeneration < -1L || descriptorGeneration < -1L || worldTlasRevision < -1L) {
                throw new IllegalArgumentException("resource epoch values must be -1 or greater");
            }
            source = Objects.requireNonNull(source, "source");
            stateBefore = Objects.requireNonNull(stateBefore, "stateBefore");
            stateAfter = Objects.requireNonNull(stateAfter, "stateAfter");
        }

        static Snapshot from(Execution execution) {
            Transaction transaction = execution.transaction();
            return new Snapshot(
                    transaction.traceId(),
                    transaction.source(),
                    transaction.update().frameState().sequence(),
                    transaction.stateBefore(),
                    execution.stateAfter(),
                    execution.accepted(),
                    execution.publication().publicationGeneration(),
                    execution.publication().descriptorGeneration(),
                    execution.publication().worldTlasRevision()
            );
        }

        public static Snapshot unavailable() {
            return UNAVAILABLE;
        }

        public boolean available() {
            return traceId >= 0L;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.RendererFrameTransaction")
    @Label("MCVulkanRT Renderer Frame Transaction")
    @Category({"MCVulkanRT", "Renderer", "FrameTransaction"})
    @StackTrace(false)
    static final class RendererFrameTransactionEvent extends Event {
        long traceId;
        int source;
        long frameSequence;
        int stateBefore;
        int stateAfter;
        boolean accepted;
        long publicationGeneration;
        long descriptorGeneration;
        long worldTlasRevision;
        int sectionMeshes;
        long sectionTriangles;
        int removedSections;
        boolean dynamicSceneUpdate;
        int pendingCpuBuilds;
        boolean pendingRendererWork;
    }
}
