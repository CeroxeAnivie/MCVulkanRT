package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Owns the terminal compiler/async/mutation source transaction for one frame boundary.
 *
 * <p>The old runtime drained three queues, merged precedence, recovered worker failures and
 * published terrain in one giant method. That let future hook code bypass acknowledgement order.
 * This owner enforces one protocol: snapshot every producer, compose one immutable terminal value,
 * apply it to the terrain publication owner, then selectively acknowledge only recovery facts that
 * were actually restored or requeued.</p>
 */
final class MinecraftSourcePublicationOwner {
    private final MinecraftSourceAdmissionOwner<LevelChunk> sourceAdmission;
    private final MinecraftTerrainResidencyOwner terrainResidency;
    private final MinecraftChunkIngressOwner<LevelChunk> chunkIngress;
    private final TerrainBridgeDiagnostics diagnostics;
    private final RenderObservationFailures failures;
    private final int deferredPacketSourceFlags;

    MinecraftSourcePublicationOwner(
            MinecraftSourceAdmissionOwner<LevelChunk> sourceAdmission,
            MinecraftTerrainResidencyOwner terrainResidency,
            MinecraftChunkIngressOwner<LevelChunk> chunkIngress,
            TerrainBridgeDiagnostics diagnostics,
            RenderObservationFailures failures,
            int deferredPacketSourceFlags
    ) {
        this.sourceAdmission = Objects.requireNonNull(sourceAdmission, "sourceAdmission");
        this.terrainResidency = Objects.requireNonNull(terrainResidency, "terrainResidency");
        this.chunkIngress = Objects.requireNonNull(chunkIngress, "chunkIngress");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.failures = Objects.requireNonNull(failures, "failures");
        if (deferredPacketSourceFlags == 0) {
            throw new IllegalArgumentException("deferred packet source flags must not be zero");
        }
        this.deferredPacketSourceFlags = deferredPacketSourceFlags;
    }

    void flush(
            PackedSectionMembership extractionTarget,
            int compilerDrainBudget,
            ClientLevel level,
            RendererSceneObservationPort renderer
    ) {
        Objects.requireNonNull(extractionTarget, "extractionTarget");
        Objects.requireNonNull(renderer, "renderer");
        if (compilerDrainBudget < 0) {
            throw new IllegalArgumentException("compiler drain budget must not be negative");
        }
        PackedSectionMembership target = sourceAdmission.retentionTarget(extractionTarget);
        sourceAdmission.asyncPipeline().reconcileTarget(target);
        CompiledSectionSnapshotInbox.DrainResult compiler =
                sourceAdmission.drainCompilerSnapshots(target, compilerDrainBudget);
        AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch async =
                sourceAdmission.asyncPipeline().drainForTarget(target);
        AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch mutations =
                sourceAdmission.asyncPipeline().drainForSourceFlags(SceneUpdateBatch.SOURCE_BLOCK_MUTATION);
        MinecraftSourcePublicationTransaction transaction =
                MinecraftSourcePublicationTransaction.compose(compiler, async, mutations);
        AsyncRtSectionSnapshotPipeline.FailedSourceBatch failed =
                sourceAdmission.asyncPipeline().snapshotFailuresForTarget(target);

        diagnostics.recordSmokeCompiledInboxDrain(
                compiler.examinedPending(),
                transaction.streamingSnapshots().size() + transaction.mutationSnapshots().size(),
                compiler.stalePending(),
                compiler.pendingAfter()
        );
        if (transaction.streamingSnapshots().isEmpty()
                && transaction.mutationSnapshots().isEmpty()
                && failed.failures().isEmpty()) {
            return;
        }

        recordIngress(transaction, compiler);
        recoverFailures(level, failed);
        terrainResidency.publishSceneUpdate(
                chunkSnapshots(transaction.streamingSnapshots()),
                transaction.mutationSnapshots().values(),
                renderer
        );
        recordPublication(transaction.streamingSnapshots());
    }

    private void recordIngress(
            MinecraftSourcePublicationTransaction transaction,
            CompiledSectionSnapshotInbox.DrainResult compiler
    ) {
        for (SectionVoxelSnapshot snapshot : compiler.accepted().values()) {
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_INBOX_DRAINED,
                    SectionLifecycleFlightRecorder.SOURCE_FOREGROUND_COMPILED,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    snapshot, -1L, -1L, -1L, 0, compiler.pendingAfter(), 0L
            );
        }
        for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : transaction.asyncSnapshots().entrySet()) {
            MinecraftSourcePublicationTransaction.AsyncMetadata metadata =
                    transaction.asyncMetadata().get(entry.getKey());
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_INBOX_DRAINED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    entry.getValue(), -1L,
                    metadata.mutationGeneration() > 0L ? metadata.mutationGeneration() : -1L,
                    -1L, metadata.sourceFlags(), transaction.asyncSnapshots().size(), 0L
            );
        }
        for (SectionVoxelSnapshot snapshot : transaction.mutationSnapshots().values()) {
            MinecraftSourcePublicationTransaction.AsyncMetadata metadata =
                    transaction.asyncMetadata().get(snapshot.key());
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_SCENE_PUBLISHED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    snapshot, -1L,
                    metadata.mutationGeneration() > 0L ? metadata.mutationGeneration() : -1L,
                    -1L, SceneUpdateBatch.SOURCE_BLOCK_MUTATION,
                    transaction.mutationSnapshots().size(), 0L
            );
        }
    }

    private void recoverFailures(
            ClientLevel level,
            AsyncRtSectionSnapshotPipeline.FailedSourceBatch failed
    ) {
        if (level == null || failed.failures().isEmpty()) {
            return;
        }
        LinkedHashMap<SectionKey, AsyncRtSectionSnapshotPipeline.FailedSource> recovered =
                new LinkedHashMap<>();
        for (Map.Entry<SectionKey, AsyncRtSectionSnapshotPipeline.FailedSource> entry
                : failed.failures().entrySet()) {
            SectionKey key = entry.getKey();
            AsyncRtSectionSnapshotPipeline.FailedSource failure = entry.getValue();
            try {
                LevelChunk chunk = level.getChunkSource().getChunk(
                        key.x(), key.z(), ChunkStatus.FULL, false
                );
                if (chunk == null) {
                    continue;
                }
                RecoveryAction action = recoveryAction(failure);
                if (action == RecoveryAction.RESTORE_MUTATION) {
                    sourceAdmission.pendingRefreshes().restoreMutationGeneration(
                            key,
                            chunk,
                            key.y(),
                            failure.sourceFlags(),
                            failure.mutationGeneration()
                    );
                } else {
                    chunkIngress.foreground().enqueue(
                            key.chunkKey(), chunk, true, deferredPacketSourceFlags
                    );
                }
                recovered.put(key, failure);
                RtForegroundAdmissionFlightRecorder.recordSection(
                        key,
                        "asyncSnapshotWorkerFailure",
                        "action=" + action.logName + ", mutationGeneration=" + failure.mutationGeneration()
                );
            } catch (RuntimeException | LinkageError throwable) {
                long count = failures.record();
                if (failures.shouldLog(count)) {
                    MCVulkanRT.LOGGER.warn(
                            "async RT snapshot retry enqueue failed: section=({}, {}, {}), failures={}",
                            key.x(), key.y(), key.z(), count, throwable
                    );
                }
            }
        }
        if (!recovered.isEmpty()) {
            sourceAdmission.asyncPipeline().acknowledgeRecoveredFailures(
                    new AsyncRtSectionSnapshotPipeline.FailedSourceBatch(recovered)
            );
        }
    }

    static RecoveryAction recoveryAction(AsyncRtSectionSnapshotPipeline.FailedSource failure) {
        return Objects.requireNonNull(failure, "failure").mutationGeneration() > 0L
                ? RecoveryAction.RESTORE_MUTATION
                : RecoveryAction.REQUEUE_IMMUTABLE_CAPTURE;
    }

    private static List<ChunkSnapshot> chunkSnapshots(Map<SectionKey, SectionVoxelSnapshot> sections) {
        Map<ChunkKey, List<SectionVoxelSnapshot>> byChunk = new LinkedHashMap<>();
        for (SectionVoxelSnapshot snapshot : sections.values()) {
            byChunk.computeIfAbsent(snapshot.key().chunkKey(), ignored -> new ArrayList<>()).add(snapshot);
        }
        List<ChunkSnapshot> snapshots = new ArrayList<>(byChunk.size());
        for (Map.Entry<ChunkKey, List<SectionVoxelSnapshot>> entry : byChunk.entrySet()) {
            snapshots.add(new ChunkSnapshot(entry.getKey(), 0, entry.getValue()));
        }
        return snapshots;
    }

    private static void recordPublication(Map<SectionKey, SectionVoxelSnapshot> completed) {
        for (SectionVoxelSnapshot snapshot : completed.values()) {
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_SCENE_PUBLISHED,
                    SectionLifecycleFlightRecorder.SOURCE_FOREGROUND_COMPILED,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    snapshot, -1L, -1L, -1L, SceneUpdateBatch.SOURCE_CHUNK_STREAMING,
                    completed.size(), 0L
            );
        }
    }

    enum RecoveryAction {
        RESTORE_MUTATION("restoreMutationGeneration"),
        REQUEUE_IMMUTABLE_CAPTURE("requeueImmutableCapture");

        private final String logName;

        RecoveryAction(String logName) {
            this.logName = logName;
        }
    }
}
