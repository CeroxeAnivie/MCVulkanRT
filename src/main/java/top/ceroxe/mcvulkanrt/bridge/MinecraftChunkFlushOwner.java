package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Owns bounded transfer from Minecraft chunk ingress queues into one frame transaction.
 *
 * <p>Queue selection, elapsed-time budget and deferred-packet classification were previously
 * repeated inside the hook runtime. This owner is deliberately policy-neutral: callers calculate
 * capacities and admission sets, while this class guarantees that each queued fact is consumed by
 * exactly one route and reports the actual stop reason for diagnostics.</p>
 */
final class MinecraftChunkFlushOwner<T> {
    private final MinecraftChunkIngressOwner<T> ingress;

    MinecraftChunkFlushOwner(MinecraftChunkIngressOwner<T> ingress) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
    }

    DrainBatch<T> drainForeground(int maxChunks, long deadlineNanos, RendererFrameState frameState) {
        return drain(ingress.foreground(), maxChunks, deadlineNanos, frameState);
    }

    DrainBatch<T> drainResident(int maxChunks, long deadlineNanos, RendererFrameState frameState) {
        return drain(ingress.resident(), maxChunks, deadlineNanos, frameState);
    }

    Classification classifyDeferred(
            Set<ChunkKey> admittedKeys,
            Set<ChunkKey> foregroundKeys,
            RendererFrameState frameState,
            ForegroundAdmission<T> foregroundAdmission
    ) {
        Set<ChunkKey> admitted = Set.copyOf(Objects.requireNonNull(admittedKeys, "admittedKeys"));
        Set<ChunkKey> foreground = Set.copyOf(Objects.requireNonNull(foregroundKeys, "foregroundKeys"));
        ForegroundAdmission<T> checkedAdmission = Objects.requireNonNull(foregroundAdmission, "foregroundAdmission");
        int promoted = 0;
        int background = 0;
        PendingChunk<T> pending;
        while ((pending = ingress.unclassified().drainOne(frameState)) != null) {
            if (admitted.contains(pending.key()) && foreground.contains(pending.key())) {
                checkedAdmission.accept(
                        pending.key(),
                        pending.value(),
                        true,
                        pending.sourceFlags() | TerrainIngressSource.DEFERRED_PACKET
                );
                promoted++;
            } else {
                ingress.markBackgroundInvalidation(pending.key(), true);
                background++;
            }
        }
        return new Classification(promoted, background);
    }

    private DrainBatch<T> drain(
            PendingChunkReplacements<T> queue,
            int maxChunks,
            long deadlineNanos,
            RendererFrameState frameState
    ) {
        if (maxChunks < 0) throw new IllegalArgumentException("maxChunks must not be negative");
        if (deadlineNanos <= 0L) throw new IllegalArgumentException("deadlineNanos must be positive");
        int before = queue.pendingChunks();
        if (before == 0 || maxChunks == 0) {
            return new DrainBatch<>(List.of(), before, before, false, maxChunks == 0 && before > 0);
        }
        List<PendingChunk<T>> drained = new ArrayList<>(Math.min(before, maxChunks));
        boolean deadlineReached = false;
        while (drained.size() < maxChunks) {
            PendingChunk<T> pending = queue.drainOne(frameState);
            if (pending == null) break;
            drained.add(pending);
            if (System.nanoTime() >= deadlineNanos) {
                deadlineReached = true;
                break;
            }
        }
        return new DrainBatch<>(
                drained,
                before,
                queue.pendingChunks(),
                deadlineReached,
                drained.size() >= maxChunks && queue.hasPending()
        );
    }

    @FunctionalInterface
    interface ForegroundAdmission<T> {
        void accept(ChunkKey key, T value, boolean contentChanged, int sourceFlags);
    }

    record DrainBatch<T>(
            List<PendingChunk<T>> chunks,
            int pendingBefore,
            int pendingAfter,
            boolean deadlineReached,
            boolean capacityReached
    ) {
        DrainBatch {
            chunks = List.copyOf(Objects.requireNonNull(chunks, "chunks"));
            /* Producers may enqueue concurrently; only non-negative observations are invariant. */
            if (pendingBefore < 0 || pendingAfter < 0 || chunks.size() > pendingBefore) {
                throw new IllegalArgumentException("chunk drain counters are inconsistent");
            }
        }
    }

    record Classification(int foregroundPromotions, int backgroundInvalidations) {
        Classification {
            if (foregroundPromotions < 0 || backgroundInvalidations < 0) {
                throw new IllegalArgumentException("chunk classification counters must not be negative");
            }
        }
    }
}
