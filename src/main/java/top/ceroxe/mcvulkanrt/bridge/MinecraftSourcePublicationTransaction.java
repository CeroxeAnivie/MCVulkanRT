package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable source facts ready for one renderer-world publication boundary.
 *
 * <p>Compiler output, normal asynchronous recovery and mutation recovery can
 * finish in the same Minecraft frame. They are not interchangeable: an async
 * mutation is newer producer truth and must suppress a same-key compiler
 * snapshot; otherwise the compiler's exact section output wins over ordinary
 * asynchronous recovery. Keeping this precedence here prevents a caller from
 * accidentally reimplementing it in presentation, diagnostics, or the
 * renderer ingress.</p>
 */
final class MinecraftSourcePublicationTransaction {
    private final Map<SectionKey, SectionVoxelSnapshot> asyncSnapshots;
    private final Map<SectionKey, AsyncMetadata> asyncMetadata;
    private final Map<SectionKey, SectionVoxelSnapshot> streamingSnapshots;
    private final Map<SectionKey, SectionVoxelSnapshot> mutationSnapshots;

    private MinecraftSourcePublicationTransaction(
            Map<SectionKey, SectionVoxelSnapshot> asyncSnapshots,
            Map<SectionKey, AsyncMetadata> asyncMetadata,
            Map<SectionKey, SectionVoxelSnapshot> streamingSnapshots,
            Map<SectionKey, SectionVoxelSnapshot> mutationSnapshots
    ) {
        this.asyncSnapshots = immutableOrderedMap(asyncSnapshots);
        this.asyncMetadata = immutableOrderedMap(asyncMetadata);
        this.streamingSnapshots = immutableOrderedMap(streamingSnapshots);
        this.mutationSnapshots = immutableOrderedMap(mutationSnapshots);
        if (!this.asyncSnapshots.keySet().equals(this.asyncMetadata.keySet())) {
            throw new IllegalArgumentException("async source metadata must identify exactly its terminal snapshots");
        }
        for (SectionKey key : this.mutationSnapshots.keySet()) {
            if (this.streamingSnapshots.containsKey(key)) {
                throw new IllegalArgumentException("mutation and streaming publication lanes must be disjoint: " + key);
            }
            AsyncMetadata metadata = this.asyncMetadata.get(key);
            if (metadata == null || !metadata.isMutation()) {
                throw new IllegalArgumentException("mutation publication must retain mutation provenance: " + key);
            }
        }
    }

    static MinecraftSourcePublicationTransaction compose(
            CompiledSectionSnapshotInbox.DrainResult compilerDrain,
            AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch ordinaryAsync,
            AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch mutationAsync
    ) {
        Objects.requireNonNull(compilerDrain, "compilerDrain");
        Objects.requireNonNull(ordinaryAsync, "ordinaryAsync");
        Objects.requireNonNull(mutationAsync, "mutationAsync");

        LinkedHashMap<SectionKey, SectionVoxelSnapshot> asyncSnapshots =
                new LinkedHashMap<>(ordinaryAsync.snapshots());
        /* Mutation is newer producer-owned truth for a same-key async race. */
        asyncSnapshots.putAll(mutationAsync.snapshots());

        LinkedHashMap<SectionKey, AsyncMetadata> asyncMetadata = new LinkedHashMap<>();
        mergeAsyncMetadata(asyncMetadata, ordinaryAsync);
        mergeAsyncMetadata(asyncMetadata, mutationAsync);

        LinkedHashMap<SectionKey, SectionVoxelSnapshot> mutationSnapshots = new LinkedHashMap<>();
        LinkedHashMap<SectionKey, SectionVoxelSnapshot> ordinaryAsyncSnapshots = new LinkedHashMap<>();
        for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : asyncSnapshots.entrySet()) {
            if (asyncMetadata.get(entry.getKey()).isMutation()) {
                mutationSnapshots.put(entry.getKey(), entry.getValue());
            } else {
                ordinaryAsyncSnapshots.put(entry.getKey(), entry.getValue());
            }
        }

        LinkedHashMap<SectionKey, SectionVoxelSnapshot> compilerSnapshots =
                new LinkedHashMap<>(compilerDrain.accepted());
        /* Mutation data cannot be overwritten by an older compiler terminal fact. */
        mutationSnapshots.keySet().forEach(compilerSnapshots::remove);
        LinkedHashMap<SectionKey, SectionVoxelSnapshot> streamingSnapshots =
                new LinkedHashMap<>(ordinaryAsyncSnapshots);
        /* Exact compiler output wins only inside the non-mutation lane. */
        streamingSnapshots.putAll(compilerSnapshots);
        return new MinecraftSourcePublicationTransaction(
                asyncSnapshots,
                asyncMetadata,
                streamingSnapshots,
                mutationSnapshots
        );
    }

    Map<SectionKey, SectionVoxelSnapshot> asyncSnapshots() {
        return asyncSnapshots;
    }

    Map<SectionKey, AsyncMetadata> asyncMetadata() {
        return asyncMetadata;
    }

    Map<SectionKey, SectionVoxelSnapshot> streamingSnapshots() {
        return streamingSnapshots;
    }

    Map<SectionKey, SectionVoxelSnapshot> mutationSnapshots() {
        return mutationSnapshots;
    }

    private static void mergeAsyncMetadata(
            Map<SectionKey, AsyncMetadata> destination,
            AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch source
    ) {
        for (SectionKey key : source.snapshots().keySet()) {
            AsyncMetadata incoming = new AsyncMetadata(
                    source.sourceFlags().get(key),
                    source.mutationGenerations().get(key)
            );
            destination.merge(key, incoming, AsyncMetadata::merge);
        }
    }

    private static <K, V> Map<K, V> immutableOrderedMap(Map<K, V> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(source, "source")));
    }

    record AsyncMetadata(int sourceFlags, long mutationGeneration) {
        AsyncMetadata {
            boolean mutation = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
            if (mutationGeneration < 0L || mutation != (mutationGeneration > 0L)) {
                throw new IllegalArgumentException("async mutation metadata is inconsistent");
            }
        }

        boolean isMutation() {
            return (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
        }

        private static AsyncMetadata merge(AsyncMetadata left, AsyncMetadata right) {
            return new AsyncMetadata(
                    left.sourceFlags | right.sourceFlags,
                    Math.max(left.mutationGeneration, right.mutationGeneration)
            );
        }
    }
}
