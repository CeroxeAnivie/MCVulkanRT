package top.ceroxe.mcvulkanrt.bridge;

import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.concurrent.atomic.AtomicInteger;

/** Verifies non-generating refresh admission and exact mutation-generation retention. */
public final class MinecraftSectionRefreshOwnerSelfTest {
    private MinecraftSectionRefreshOwnerSelfTest() {
    }

    public static void main(String[] args) {
        mutationSurvivesVisibilityLossButMissingChunkDoesNotFabricateFact();
        ordinaryDirtyRemainsVisibilityScoped();
        flushObservesWithoutAcknowledgingProducerGeneration();
        System.out.println("MinecraftSectionRefreshOwnerSelfTest passed");
    }

    private static void mutationSurvivesVisibilityLossButMissingChunkDoesNotFabricateFact() {
        MinecraftSourceAdmissionOwner<String> admission = owner();
        SectionKey mutation = new SectionKey(4, 5, 6);
        AtomicInteger geometryRefreshes = new AtomicInteger();
        MinecraftSectionRefreshOwner<String> refreshes = refreshOwner(
                admission,
                key -> key.equals(mutation) ? "loaded" : null,
                (chunk, key) -> true,
                key -> false,
                geometryRefreshes
        );
        MinecraftSectionRefreshOwner.EnqueueResult accepted = refreshes.enqueue(
                mutation, SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        require(accepted.outcome() == MinecraftSectionRefreshOwner.EnqueueOutcome.ACCEPTED
                        && accepted.mutationGeneration() > 0L
                        && admission.pendingRefreshes().mutationGenerationFor(mutation)
                        == accepted.mutationGeneration(),
                "a loaded block mutation must retain its exact producer generation off-camera");
        SectionKey missing = new SectionKey(40, 5, 60);
        require(refreshes.enqueue(missing, SceneUpdateBatch.sourceFlagsForBlockMutation()).outcome()
                        == MinecraftSectionRefreshOwner.EnqueueOutcome.CHUNK_UNAVAILABLE
                        && admission.pendingRefreshes().mutationGenerationFor(missing) == 0L,
                "a non-generating cache miss must not fabricate a mutation or empty chunk source");
        require(geometryRefreshes.get() == 1,
                "geometry truth may refresh only after a loaded chunk identity is proven");
    }

    private static void ordinaryDirtyRemainsVisibilityScoped() {
        MinecraftSourceAdmissionOwner<String> admission = owner();
        SectionKey key = new SectionKey(1, 3, 1);
        MinecraftSectionRefreshOwner<String> hidden = refreshOwner(
                admission, ignored -> "loaded", (chunk, candidate) -> true, ignored -> false, new AtomicInteger()
        );
        require(hidden.enqueue(key, SceneUpdateBatch.sourceFlagsForRenderDirty()).outcome()
                        == MinecraftSectionRefreshOwner.EnqueueOutcome.OUTSIDE_AUTHORITY
                        && admission.pendingRefreshes().pendingSections() == 0,
                "ordinary light/render dirtiness must not flood non-visible source admission");
    }

    private static void flushObservesWithoutAcknowledgingProducerGeneration() {
        MinecraftSourceAdmissionOwner<String> admission = owner();
        SectionKey key = new SectionKey(2, 4, 2);
        MinecraftSectionRefreshOwner<String> refreshes = refreshOwner(
                admission, ignored -> "loaded", (chunk, candidate) -> true, ignored -> true, new AtomicInteger()
        );
        long generation = refreshes.enqueue(key, SceneUpdateBatch.sourceFlagsForBlockMutation())
                .mutationGeneration();
        MinecraftSectionRefreshOwner.FlushResult result = refreshes.observePending(
                8, RendererFrameState.unavailable(12L)
        );
        require(result.observed() == 1 && result.pendingBefore() == 1 && result.pendingAfter() == 1
                        && admission.pendingRefreshes().mutationGenerationFor(key) == generation,
                "frame flush may observe diagnostics but only source admission can acknowledge a mutation fact");
    }

    private static MinecraftSourceAdmissionOwner<String> owner() {
        return new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
    }

    private static MinecraftSectionRefreshOwner<String> refreshOwner(
            MinecraftSourceAdmissionOwner<String> admission,
            java.util.function.Function<SectionKey, String> lookup,
            java.util.function.BiPredicate<String, SectionKey> valid,
            java.util.function.Predicate<SectionKey> visible,
            AtomicInteger geometryRefreshes
    ) {
        return new MinecraftSectionRefreshOwner<>(
                admission,
                lookup,
                valid,
                visible,
                (chunk, ignored) -> geometryRefreshes.incrementAndGet(),
                LoggerFactory.getLogger(MinecraftSectionRefreshOwnerSelfTest.class),
                new RenderObservationFailures()
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
