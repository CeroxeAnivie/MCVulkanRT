package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.Objects;
import java.util.Set;

/** Owns one bounded queue-drain to source-admission transaction. */
final class MinecraftChunkFlushTransactionOwner<T> {
    private final MinecraftChunkIngressOwner<T> ingress;
    private final MinecraftChunkFlushOwner<T> drainOwner;
    private final MinecraftChunkSourceAdmissionOwner<T> sourceAdmission;
    private final TerrainBridgeDiagnostics diagnostics;
    private final FlushTelemetry telemetry;

    MinecraftChunkFlushTransactionOwner(
            MinecraftChunkIngressOwner<T> ingress,
            MinecraftChunkFlushOwner<T> drainOwner,
            MinecraftChunkSourceAdmissionOwner<T> sourceAdmission,
            TerrainBridgeDiagnostics diagnostics,
            FlushTelemetry telemetry
    ) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
        this.drainOwner = Objects.requireNonNull(drainOwner, "drainOwner");
        this.sourceAdmission = Objects.requireNonNull(sourceAdmission, "sourceAdmission");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
    }

    MinecraftChunkFlushOwner.DrainBatch<T> flushForeground(
            int maxChunks,
            long deadlineNanos,
            RendererFrameState frameState,
            ExtractionTarget extractionTarget,
            boolean bootstrapPending
    ) {
        ExtractionTarget target = Objects.requireNonNull(extractionTarget, "extractionTarget");
        long startedNanos = System.nanoTime();
        int before = ingress.foreground().pendingChunks();
        if (before == 0) {
            telemetry.foreground(0L, 0, 0);
            return new MinecraftChunkFlushOwner.DrainBatch<>(java.util.List.of(), 0, 0, false, false);
        }

        long selectionStartNanos = RtTakeoverTimeline.edgeLoggingEnabled() ? System.nanoTime() : 0L;
        MinecraftChunkFlushOwner.DrainBatch<T> drain = drainOwner.drainForeground(
                maxChunks, deadlineNanos, frameState
        );
        if (selectionStartNanos != 0L) diagnostics.addSelectionNanos(System.nanoTime() - selectionStartNanos);
        for (PendingChunk<T> chunk : drain.chunks()) {
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    chunk.key(),
                    "chunkFlushSelected",
                    "bootstrap=" + bootstrapPending + ", pending=" + before
                            + ", selected=" + drain.chunks().size() + ", maxChunks=" + maxChunks
            );
        }
        sourceAdmission.admit(drain.chunks(), target, bootstrapPending);
        telemetry.foreground(System.nanoTime() - startedNanos, before, ingress.foreground().pendingChunks());
        diagnostics.recordSmokeForegroundChunkFlush(
                startedNanos,
                before,
                drain.chunks().size(),
                maxChunks,
                target.keys().size(),
                drain.deadlineReached(),
                drain.capacityReached(),
                drain.pendingAfter()
        );
        return drain;
    }

    MinecraftChunkFlushOwner.DrainBatch<T> flushResident(
            int maxChunks,
            long deadlineNanos,
            RendererFrameState frameState,
            ExtractionTarget extractionTarget,
            boolean bootstrapPending
    ) {
        ExtractionTarget target = Objects.requireNonNull(extractionTarget, "extractionTarget");
        long startedNanos = System.nanoTime();
        int before = ingress.resident().pendingChunks();
        if (before == 0) {
            telemetry.resident(0L, 0, 0);
            return new MinecraftChunkFlushOwner.DrainBatch<>(java.util.List.of(), 0, 0, false, false);
        }
        MinecraftChunkFlushOwner.DrainBatch<T> drain = drainOwner.drainResident(
                maxChunks, deadlineNanos, frameState
        );
        sourceAdmission.admit(drain.chunks(), target, bootstrapPending);
        telemetry.resident(System.nanoTime() - startedNanos, before, ingress.resident().pendingChunks());
        return drain;
    }

    MinecraftChunkFlushOwner.Classification classifyDeferred(
            Set<ChunkKey> admittedKeys,
            Set<ChunkKey> foregroundKeys,
            RendererFrameState frameState,
            MinecraftChunkFlushOwner.ForegroundAdmission<T> foregroundAdmission
    ) {
        return drainOwner.classifyDeferred(admittedKeys, foregroundKeys, frameState, foregroundAdmission);
    }

    interface FlushTelemetry {
        void foreground(long elapsedNanos, int before, int after);

        void resident(long elapsedNanos, int before, int after);
    }
}
