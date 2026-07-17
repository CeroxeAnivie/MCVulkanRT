package top.ceroxe.mcvulkanrt.bridge.material;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/** Verifies Minecraft quad UV extraction independently from the RT material catalog. */
public final class VanillaMaterialExtractorSelfTest {
    private VanillaMaterialExtractorSelfTest() {
    }

    public static void main(String[] args) {
        reordersQuadUvsToGeneratedFaceVertexOrder();
        acceptsSixteenUnitModelCoordinates();
        rejectsMalformedUvReorderInputs();
        preservesThreeStateChunkRenderLayers();
        keysModelSelectionsByOrderedPartIdentity();
        boundsVariantCacheWithEntryEviction();
        resolvesConcurrentVariantMissOnce();
        System.out.println("VanillaMaterialExtractorSelfTest passed");
    }

    private static void keysModelSelectionsByOrderedPartIdentity() {
        ModelPrimitiveSelectionCache<Object> cache = new ModelPrimitiveSelectionCache<>(8);
        Object model = new Object();
        Object first = new String("first");
        Object second = new String("second");
        ModelPrimitiveSelectionCache.SelectionKey left = cache.resolve(7, model, List.of(first, second));
        for (int seed = 0; seed < 10_000; seed++) {
            require(cache.resolve(7, model, List.of(first, second)) == left,
                    "many seeds selecting one baked variant must reuse its canonical identity");
        }
        ModelPrimitiveSelectionCache.SelectionKey reversed = cache.resolve(7, model, List.of(second, first));
        ModelPrimitiveSelectionCache.SelectionKey differentState = cache.resolve(8, model, List.of(first, second));
        ModelPrimitiveSelectionCache.SelectionKey equalButDistinctParts =
                cache.resolve(7, model, List.of(new String("first"), second));
        ModelPrimitiveSelectionCache.SelectionKey differentGeneration =
                cache.resolve(7, new Object(), List.of(first, second));

        require(cache.resolve(7, model, List.of(first, second)) == left,
                "the same selected baked-part identity sequence must share one cache entry");
        require(left != reversed, "baked-part order must remain part of quad emission identity");
        require(left != differentState, "block state must remain part of model selection identity");
        require(left != equalButDistinctParts,
                "value-like or diagnostic equality must not merge distinct baked part objects");
        require(left != differentGeneration,
                "a new baked-model generation must not reuse the previous generation's selection key");
    }

    private static void boundsVariantCacheWithEntryEviction() {
        ModelPrimitiveSelectionCache<Object> cache = new ModelPrimitiveSelectionCache<>(2);
        Object model = new Object();
        Object firstPart = new Object();
        Object secondPart = new Object();
        Object thirdPart = new Object();
        ModelPrimitiveSelectionCache.SelectionKey first = cache.resolve(1, model, List.of(firstPart));
        ModelPrimitiveSelectionCache.SelectionKey second = cache.resolve(1, model, List.of(secondPart));

        require(cache.resolve(1, model, List.of(firstPart)) == first,
                "variant cache access must refresh LRU recency");
        cache.resolve(1, model, List.of(thirdPart));

        require(cache.size() == 2, "variant cache must stay within its configured capacity");
        require(cache.evictionCount() == 1L, "capacity pressure must evict one eldest variant, not clear the table");
        require(cache.resolve(1, model, List.of(firstPart)) == first,
                "a recently used variant must survive bounded churn");
        require(cache.resolve(1, model, List.of(secondPart)) != second,
                "the eldest variant alone must be evicted");
    }

    private static void resolvesConcurrentVariantMissOnce() {
        ModelPrimitiveSelectionCache<Object> cache = new ModelPrimitiveSelectionCache<>(8);
        ModelPrimitiveSelectionCache.SelectionKey variant =
                cache.resolve(4, new Object(), List.of(new Object()));
        VanillaMaterialExtractor.KeyedSingleFlight<ModelPrimitiveSelectionCache.SelectionKey> flight =
                new VanillaMaterialExtractor.KeyedSingleFlight<>();
        Map<ModelPrimitiveSelectionCache.SelectionKey, Integer> resolved = new ConcurrentHashMap<>();
        AtomicInteger decodeCount = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futures = IntStream.range(0, 8)
                    .mapToObj(index -> workers.submit(() -> {
                        start.await();
                        return flight.run(variant, () -> {
                            Integer existing = resolved.get(variant);
                            if (existing != null) {
                                return existing;
                            }
                            int value = decodeCount.incrementAndGet();
                            resolved.put(variant, value);
                            return value;
                        });
                    }))
                    .toList();
            start.countDown();
            for (Future<Integer> future : futures) {
                require(future.get(5, TimeUnit.SECONDS) == 1,
                        "all concurrent callers must observe the first decoded variant");
            }
            require(decodeCount.get() == 1, "one resolved variant must be decoded exactly once");
            require(flight.inFlightKeys() == 0, "single-flight state must be released after resolution");
        } catch (Exception ex) {
            throw new AssertionError("concurrent variant resolution failed", ex);
        } finally {
            workers.shutdownNow();
        }
    }

    private static void reordersQuadUvsToGeneratedFaceVertexOrder() {
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);

        int[] ordered = VanillaMaterialExtractor.reorderFaceUvsForGeneratedVertices(
                FaceDirection.POSITIVE_Z,
                new float[]{
                        1.0F, 1.0F, 1.0F,
                        0.0F, 1.0F, 1.0F,
                        0.0F, 0.0F, 1.0F,
                        1.0F, 0.0F, 1.0F
                },
                new int[]{uv2, uv3, uv0, uv1}
        );

        require(ordered[0] == uv0, "positive Z uv0 should match generated vertex 0");
        require(ordered[1] == uv1, "positive Z uv1 should match generated vertex 1");
        require(ordered[2] == uv2, "positive Z uv2 should match generated vertex 2");
        require(ordered[3] == uv3, "positive Z uv3 should match generated vertex 3");
    }

    private static void acceptsSixteenUnitModelCoordinates() {
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);

        int[] ordered = VanillaMaterialExtractor.reorderFaceUvsForGeneratedVertices(
                FaceDirection.NEGATIVE_X,
                new float[]{
                        0.0F, 16.0F, 0.0F,
                        0.0F, 0.0F, 16.0F,
                        0.0F, 16.0F, 16.0F,
                        0.0F, 0.0F, 0.0F
                },
                new int[]{uv3, uv1, uv2, uv0}
        );

        require(ordered[0] == uv0, "negative X sixteen-unit uv0 should match generated vertex 0");
        require(ordered[1] == uv1, "negative X sixteen-unit uv1 should match generated vertex 1");
        require(ordered[2] == uv2, "negative X sixteen-unit uv2 should match generated vertex 2");
        require(ordered[3] == uv3, "negative X sixteen-unit uv3 should match generated vertex 3");
    }

    private static void rejectsMalformedUvReorderInputs() {
        require(
                expectFailure(() -> VanillaMaterialExtractor.reorderFaceUvsForGeneratedVertices(
                        FaceDirection.POSITIVE_Y,
                        new float[9],
                        new int[4]
                )) instanceof IllegalArgumentException,
                "malformed quad positions should be rejected"
        );
        require(
                expectFailure(() -> VanillaMaterialExtractor.reorderFaceUvsForGeneratedVertices(
                        FaceDirection.POSITIVE_Y,
                        new float[12],
                        new int[3]
                )) instanceof IllegalArgumentException,
                "malformed quad UVs should be rejected"
        );
    }

    private static void preservesThreeStateChunkRenderLayers() {
        require(VanillaMaterialExtractor.renderLayer(ChunkSectionLayer.SOLID)
                        == RtTextureCatalog.RENDER_LAYER_SOLID,
                "solid chunk layer must remain solid in RT material facts");
        require(VanillaMaterialExtractor.renderLayer(ChunkSectionLayer.CUTOUT)
                        == RtTextureCatalog.RENDER_LAYER_CUTOUT,
                "cutout chunk layer must remain cutout in RT material facts");
        require(VanillaMaterialExtractor.renderLayer(ChunkSectionLayer.TRANSLUCENT)
                        == RtTextureCatalog.RENDER_LAYER_TRANSLUCENT,
                "translucent chunk layer must not collapse into opaque RT material facts");
        require(!VanillaMaterialExtractor.materialAlphaCutout(ChunkSectionLayer.TRANSLUCENT, true),
                "translucency must remain independent from alpha-cutout any-hit classification");
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
