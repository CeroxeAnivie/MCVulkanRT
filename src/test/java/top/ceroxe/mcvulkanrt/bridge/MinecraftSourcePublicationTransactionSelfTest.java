package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Map;

/** Verifies source-lane precedence without Minecraft, workers, or renderer state. */
public final class MinecraftSourcePublicationTransactionSelfTest {
    private MinecraftSourcePublicationTransactionSelfTest() {
    }

    public static void main(String[] args) {
        mutationSuppressesCompilerAndOrdinaryAsyncForSameKey();
        compilerWinsOverOrdinaryAsyncForSameKey();
        metadataPreservesMutationProvenanceAcrossAsyncMerge();
        System.out.println("MinecraftSourcePublicationTransactionSelfTest passed");
    }

    private static void mutationSuppressesCompilerAndOrdinaryAsyncForSameKey() {
        SectionKey key = new SectionKey(1, 5, -2);
        SectionVoxelSnapshot compiler = snapshot(key, 1);
        SectionVoxelSnapshot ordinary = snapshot(key, 2);
        SectionVoxelSnapshot mutation = snapshot(key, 3);
        MinecraftSourcePublicationTransaction transaction = MinecraftSourcePublicationTransaction.compose(
                drain(Map.of(key, compiler)),
                completed(Map.of(key, ordinary), Map.of(key, SceneUpdateBatch.sourceFlagsForChunkStreaming()), Map.of(key, 0L)),
                completed(Map.of(key, mutation), Map.of(key, SceneUpdateBatch.sourceFlagsForBlockMutation()), Map.of(key, 7L))
        );

        require(transaction.mutationSnapshots().get(key) == mutation,
                "latest mutation fact must suppress same-key compiler and ordinary async snapshots");
        require(!transaction.streamingSnapshots().containsKey(key),
                "a mutation key must not leak into the streaming publication lane");
    }

    private static void compilerWinsOverOrdinaryAsyncForSameKey() {
        SectionKey key = new SectionKey(2, 6, -3);
        SectionVoxelSnapshot compiler = snapshot(key, 10);
        SectionVoxelSnapshot ordinary = snapshot(key, 11);
        MinecraftSourcePublicationTransaction transaction = MinecraftSourcePublicationTransaction.compose(
                drain(Map.of(key, compiler)),
                completed(Map.of(key, ordinary), Map.of(key, SceneUpdateBatch.sourceFlagsForChunkStreaming()), Map.of(key, 0L)),
                AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch.empty()
        );

        require(transaction.streamingSnapshots().get(key) == compiler,
                "exact compiler output must win over same-key ordinary async recovery");
        require(transaction.mutationSnapshots().isEmpty(), "ordinary recovery must not invent mutation ownership");
    }

    private static void metadataPreservesMutationProvenanceAcrossAsyncMerge() {
        SectionKey key = new SectionKey(-4, 2, 9);
        MinecraftSourcePublicationTransaction transaction = MinecraftSourcePublicationTransaction.compose(
                drain(Map.of()),
                completed(Map.of(key, snapshot(key, 20)),
                        Map.of(key, SceneUpdateBatch.sourceFlagsForChunkStreaming()), Map.of(key, 0L)),
                completed(Map.of(key, snapshot(key, 21)),
                        Map.of(key, SceneUpdateBatch.sourceFlagsForBlockMutation()), Map.of(key, 9L))
        );

        MinecraftSourcePublicationTransaction.AsyncMetadata metadata = transaction.asyncMetadata().get(key);
        require(metadata.isMutation() && metadata.mutationGeneration() == 9L,
                "merged async metadata must retain the newest mutation generation");
        require((metadata.sourceFlags() & SceneUpdateBatch.sourceFlagsForChunkStreaming()) != 0
                        && (metadata.sourceFlags() & SceneUpdateBatch.sourceFlagsForBlockMutation()) != 0,
                "merged async metadata must retain every source provenance bit");
        try {
            transaction.streamingSnapshots().put(key, snapshot(key, 22));
            throw new AssertionError("transaction output must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Immutable publication facts cannot be mutated between bridge and core.
        }
    }

    private static CompiledSectionSnapshotInbox.DrainResult drain(Map<SectionKey, SectionVoxelSnapshot> accepted) {
        return new CompiledSectionSnapshotInbox.DrainResult(accepted, accepted.size(), 0, 0);
    }

    private static AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch completed(
            Map<SectionKey, SectionVoxelSnapshot> snapshots,
            Map<SectionKey, Integer> sourceFlags,
            Map<SectionKey, Long> generations
    ) {
        return new AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch(snapshots, sourceFlags, generations);
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, int marker) {
        int size = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] stateIds = new int[size];
        stateIds[0] = marker;
        return new SectionVoxelSnapshot(
                key,
                stateIds,
                new int[size],
                new byte[size],
                new int[size],
                new int[size],
                new byte[size],
                new byte[size],
                new byte[size],
                true,
                false
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
