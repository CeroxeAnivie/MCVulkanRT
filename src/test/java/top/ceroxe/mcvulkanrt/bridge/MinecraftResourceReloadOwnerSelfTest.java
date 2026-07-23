package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Map;
import java.util.Set;

/** Adversarial checks for resource reload, resident requeue and producer-fact ownership. */
public final class MinecraftResourceReloadOwnerSelfTest {
    private MinecraftResourceReloadOwnerSelfTest() {
    }

    public static void main(String[] args) {
        reloadInvalidatesDerivedSourcesButRetainsProducerFacts();
        missingResidentChunkRemainsRetryableWithoutFabricatingGeometry();
        System.out.println("MinecraftResourceReloadOwnerSelfTest passed");
    }

    private static void reloadInvalidatesDerivedSourcesButRetainsProducerFacts() {
        MinecraftSourceAdmissionOwner<String> admission = owner();
        MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        MinecraftResourceReloadOwner<String> reloads = new MinecraftResourceReloadOwner<>(
                admission, admissionOwner(ingress)
        );
        SectionKey mutation = new SectionKey(1, 5, 2);
        SectionKey compiled = new SectionKey(2, 5, 2);
        admission.pendingRefreshes().enqueue(
                mutation, "mutation", mutation.y(), SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        long mutationGeneration = admission.pendingRefreshes().mutationGenerationFor(mutation);
        admission.replaceAdmissionTicket(Set.of(compiled));
        require(admission.publishCompilerSnapshot(snapshot(compiled), admission.acquireCompilerSourceLease(compiled)),
                "precondition: old resource compiler payload must exist");

        ChunkKey resident = new ChunkKey(2, 2);
        MinecraftResourceReloadOwner.ReloadResult result = reloads.apply(
                new MinecraftWorldLifecycleOwner.ResourceReloadCommit(true, 1L, 9L),
                Set.of(resident),
                key -> key.equals(resident) ? "loaded" : null
        );

        require(result.committed() && result.queuedChunks() == 1 && result.pendingChunks() == 0,
                "successful reload must queue every available resident chunk exactly once");
        require(admission.pendingCompilerSnapshots() == 0 && admission.admissionTicket().isEmpty(),
                "old compiler payload and admission identity must not cross resource generations");
        require(admission.pendingRefreshes().mutationGenerationFor(mutation) == mutationGeneration,
                "resource invalidation must preserve the exact pending block-mutation generation");
        admission.pendingRefreshes().enqueue(
                mutation, "newer-mutation", mutation.y(), SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        long newerGeneration = admission.pendingRefreshes().mutationGenerationFor(mutation);
        admission.pendingRefreshes().restoreMutationGeneration(
                mutation,
                "stale-recovery",
                mutation.y(),
                SceneUpdateBatch.sourceFlagsForBlockMutation(),
                mutationGeneration
        );
        require(admission.pendingRefreshes().mutationGenerationFor(mutation) == newerGeneration,
                "late recovery from the invalidated generation must not overwrite a newer mutation fact");
        PendingChunk<String> queued = ingress.foreground().drainOne(null);
        require(queued != null && queued.key().equals(resident) && queued.requiresSourceRefresh()
                        && (queued.sourceFlags() & TerrainIngressSource.RESOURCE_RELOAD) != 0,
                "resident requeue must carry explicit resource provenance and require fresh source");
    }

    private static void missingResidentChunkRemainsRetryableWithoutFabricatingGeometry() {
        MinecraftSourceAdmissionOwner<String> admission = owner();
        MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        MinecraftResourceReloadOwner<String> reloads = new MinecraftResourceReloadOwner<>(
                admission, admissionOwner(ingress)
        );
        ChunkKey resident = new ChunkKey(-8, 11);

        MinecraftResourceReloadOwner.ReloadResult first = reloads.apply(
                new MinecraftWorldLifecycleOwner.ResourceReloadCommit(true, 2L, 12L),
                Set.of(resident),
                key -> null
        );
        require(first.queuedChunks() == 0 && first.unavailableChunks() == 1 && first.pendingChunks() == 1
                        && !ingress.foreground().hasPending(),
                "an absent non-generating lookup must stay pending and must not publish empty geometry");

        MinecraftResourceReloadOwner.ReloadResult retry = reloads.apply(
                new MinecraftWorldLifecycleOwner.ResourceReloadCommit(false, 0L, 12L),
                Set.of(resident),
                key -> "now-loaded"
        );
        require(!retry.committed() && retry.queuedChunks() == 1 && retry.pendingChunks() == 0,
                "later render boundaries must retry unavailable resident chunks without a second reload commit");
        require(ingress.foreground().drainOne(null).value().equals("now-loaded"),
                "retry must publish the currently loaded chunk identity, never an old cached value");
    }

    private static MinecraftSourceAdmissionOwner<String> owner() {
        return new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
    }

    private static MinecraftChunkAdmissionOwner<String> admissionOwner(
            MinecraftChunkIngressOwner<String> ingress
    ) {
        TerrainBridgeDiagnostics diagnostics = new TerrainBridgeDiagnostics(
                () -> "",
                () -> new TerrainBridgeDiagnostics.AdmissionTotals(0, 0, 0, 0, 0)
        );
        return new MinecraftChunkAdmissionOwner<>(
                ingress,
                diagnostics,
                new TerrainIngressOwnership(),
                ignored -> Set.of(new SectionKey(2, 4, 2)),
                ignored -> top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage.NONE,
                ignored -> { }
        );
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key) {
        return new SectionVoxelSnapshot(
                key,
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                false,
                false
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
