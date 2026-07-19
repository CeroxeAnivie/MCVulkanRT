package top.ceroxe.mcvulkanrt.renderer.orchestration.transaction;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCommitPlan;
import top.ceroxe.mcvulkanrt.renderer.RendererChainIdentity;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameSubmission;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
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
    private final RendererChainIdentity.Factory chainIdentityFactory;

    public RendererFrameTransactionExecutor(
            RtCore rtCore,
            RtTakeoverTelemetry takeoverTelemetry,
            RendererChainIdentity.Factory chainIdentityFactory
    ) {
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
        this.takeoverTelemetry = Objects.requireNonNull(takeoverTelemetry, "takeoverTelemetry");
        this.chainIdentityFactory = Objects.requireNonNull(chainIdentityFactory, "chainIdentityFactory");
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
        long traceId = nextTraceId.incrementAndGet();
        RendererFrameSubmission.Source nativeSource = submissionSource(source);
        RendererChainIdentity chainIdentity = Objects.requireNonNull(
                chainIdentityFactory.capture(traceId, nativeSource, update.frameState().sequence()),
                "captured chainIdentity"
        );
        Transaction transaction = new Transaction(
                traceId,
                source,
                update,
                stateBefore,
                chainIdentity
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
            RendererFrameSubmission submission = new RendererFrameSubmission(
                    chainIdentity,
                    update
            );
            rtCore.acceptFrameSubmission(submission);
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
        RendererChainIdentity identity = transaction.chainIdentity();
        event.authorityRevision = identity.authorityRevision();
        event.nativeOwnershipGeneration = identity.nativeOwnershipGeneration();
        event.successorGeneration = identity.successorGeneration();
        event.admissionPublicationGeneration = identity.publicationGeneration();
        event.admissionDescriptorGeneration = identity.descriptorGeneration();
        event.admissionWorldTlasRevision = identity.worldTlasRevision();
        event.admissionMaterialRevision = identity.materialRevision();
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

    private static RendererFrameSubmission.Source submissionSource(Source source) {
        return switch (source) {
            case FRAME_END -> RendererFrameSubmission.Source.FRAME_END;
            case TERRAIN_PREPARATION -> RendererFrameSubmission.Source.TERRAIN_PREPARATION;
            case BOOTSTRAP_PUMP -> RendererFrameSubmission.Source.BOOTSTRAP_PUMP;
            case MESH_BACKFILL -> RendererFrameSubmission.Source.MESH_BACKFILL;
        };
    }

    /** Immutable handoff input retained by the caller only for this execution. */
    public record Transaction(
            long traceId,
            Source source,
            RendererFrameUpdate update,
            RtCore.State stateBefore,
            RendererChainIdentity chainIdentity
    ) {
        public Transaction {
            if (traceId <= 0L) {
                throw new IllegalArgumentException("traceId must be positive");
            }
            source = Objects.requireNonNull(source, "source");
            update = Objects.requireNonNull(update, "update");
            stateBefore = Objects.requireNonNull(stateBefore, "stateBefore");
            chainIdentity = Objects.requireNonNull(chainIdentity, "chainIdentity");
            if (chainIdentity.traceId() != traceId
                    || chainIdentity.source() != submissionSource(source)
                    || chainIdentity.frameSequence() != update.frameState().sequence()) {
                throw new IllegalArgumentException("chain identity must describe this exact transaction");
            }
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
            long worldTlasRevision,
            RendererChainIdentity chainIdentity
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
                -1L,
                RendererChainIdentity.untraced(0L)
        );

        /** Compatibility constructor for existing diagnostic fixtures. */
        public Snapshot(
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
            this(
                    traceId,
                    source,
                    frameSequence,
                    stateBefore,
                    stateAfter,
                    accepted,
                    publicationGeneration,
                    descriptorGeneration,
                    worldTlasRevision,
                    traceId > 0L
                            ? RendererChainIdentity.unanchored(traceId, submissionSource(source), frameSequence)
                            : RendererChainIdentity.untraced(Math.max(0L, frameSequence))
            );
        }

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
            chainIdentity = Objects.requireNonNull(chainIdentity, "chainIdentity");
            if (traceId >= 0L && (chainIdentity.traceId() != traceId
                    || chainIdentity.source() != submissionSource(source)
                    || chainIdentity.frameSequence() != frameSequence)) {
                throw new IllegalArgumentException("snapshot chain identity must match its transaction header");
            }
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
                    execution.publication().worldTlasRevision(),
                    transaction.chainIdentity()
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
        long authorityRevision;
        long nativeOwnershipGeneration;
        long successorGeneration;
        long admissionPublicationGeneration;
        long admissionDescriptorGeneration;
        long admissionWorldTlasRevision;
        long admissionMaterialRevision;
        int sectionMeshes;
        long sectionTriangles;
        int removedSections;
        boolean dynamicSceneUpdate;
        int pendingCpuBuilds;
        boolean pendingRendererWork;
    }
}
