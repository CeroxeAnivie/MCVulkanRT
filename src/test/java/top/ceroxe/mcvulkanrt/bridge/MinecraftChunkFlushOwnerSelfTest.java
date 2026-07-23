package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Verifies bounded chunk queue transfer and mutually exclusive deferred-packet routing. */
public final class MinecraftChunkFlushOwnerSelfTest {
    private MinecraftChunkFlushOwnerSelfTest() {
    }

    public static void main(String[] args) {
        drainsOneBoundedQueueWithoutTouchingOtherLanes();
        classifiesEveryDeferredPacketExactlyOnce();
        System.out.println("MinecraftChunkFlushOwnerSelfTest passed");
    }

    private static void drainsOneBoundedQueueWithoutTouchingOtherLanes() {
        MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        MinecraftChunkFlushOwner<String> flush = new MinecraftChunkFlushOwner<>(ingress);
        ChunkKey first = new ChunkKey(0, 0);
        ChunkKey second = new ChunkKey(1, 0);
        ChunkKey resident = new ChunkKey(2, 0);
        ingress.foreground().enqueue(first, "first", false, TerrainIngressSource.FRUSTUM_DISCOVERY);
        ingress.foreground().enqueue(second, "second", false, TerrainIngressSource.FRUSTUM_DISCOVERY);
        ingress.resident().enqueue(resident, "resident", false, TerrainIngressSource.FRUSTUM_DISCOVERY);

        MinecraftChunkFlushOwner.DrainBatch<String> drained = flush.drainForeground(
                1, System.nanoTime() + 1_000_000_000L, RendererFrameState.unavailable()
        );
        require(drained.chunks().size() == 1 && drained.pendingBefore() == 2
                        && drained.pendingAfter() == 1 && drained.capacityReached(),
                "foreground transfer must obey its exact capacity and expose the stop reason");
        require(ingress.resident().contains(resident),
                "foreground transfer must not consume resident-lane ownership");
    }

    private static void classifiesEveryDeferredPacketExactlyOnce() {
        MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        MinecraftChunkFlushOwner<String> flush = new MinecraftChunkFlushOwner<>(ingress);
        ChunkKey foreground = new ChunkKey(4, 4);
        ChunkKey background = new ChunkKey(40, 40);
        ingress.unclassified().enqueue(foreground, "front", true, TerrainIngressSource.PACKET);
        ingress.unclassified().enqueue(background, "back", true, TerrainIngressSource.PACKET);
        List<ChunkKey> promoted = new ArrayList<>();

        MinecraftChunkFlushOwner.Classification classification = flush.classifyDeferred(
                Set.of(foreground, background),
                Set.of(foreground),
                RendererFrameState.unavailable(),
                (key, value, changed, flags) -> {
                    require(changed && (flags & TerrainIngressSource.DEFERRED_PACKET) != 0,
                            "promoted deferred packets must retain content and provenance");
                    promoted.add(key);
                }
        );
        require(promoted.equals(List.of(foreground))
                        && classification.foregroundPromotions() == 1
                        && classification.backgroundInvalidations() == 1,
                "deferred packets must have one and only one destination");
        require(!ingress.unclassified().hasPending()
                        && ingress.consumeBackgroundInvalidation(background)
                        && !ingress.consumeBackgroundInvalidation(foreground),
                "classification must retire its source queue and preserve only background invalidation");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
