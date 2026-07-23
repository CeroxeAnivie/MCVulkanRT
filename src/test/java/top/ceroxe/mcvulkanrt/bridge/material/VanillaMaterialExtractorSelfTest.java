package top.ceroxe.mcvulkanrt.bridge.material;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;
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
import java.util.function.Supplier;
import java.util.stream.IntStream;

/** Verifies Minecraft quad UV extraction independently from the RT material catalog. */
public final class VanillaMaterialExtractorSelfTest {
    private VanillaMaterialExtractorSelfTest() {
    }

    public static void main(String[] args) {
        reordersQuadUvsToGeneratedFaceVertexOrder();
        preservesGeneratedFaceUvOrderInModelPublication();
        normalizesEverySimpleCubeFacePublication();
        acceptsSixteenUnitModelCoordinates();
        rejectsMalformedUvReorderInputs();
        preservesThreeStateChunkRenderLayers();
        cropsEveryAnimatedMipFromTheSameFrame();
        rejectsInvalidTexturePixelWindows();
        mapsVanillaTextureMetadataToSamplerContract();
        keysModelSelectionsByOrderedPartIdentity();
        boundsVariantCacheWithEntryEviction();
        resolvesConcurrentVariantMissOnce();
        reusesStablePositionSelection();
        preservesDifferentPositionSeeds();
        invalidatesPositionSelectionOnReload();
        preventsStaleWorkerPublicationAfterReload();
        preventsRetiredModelGenerationFromRetakingOwnership();
        boundsPositionSelectionPublication();
        resolvesConcurrentPositionMissOnce();
        sustainsMillionPositionSectionPublicationWithoutThrash();
        System.out.println("VanillaMaterialExtractorSelfTest passed");
    }

    private static void cropsEveryAnimatedMipFromTheSameFrame() {
        int[][] source = {
                {
                        0xff00_0001, 0xff00_0002, 0xff00_0003, 0xff00_0004,
                        0xff00_0005, 0xff00_0006, 0xff00_0007, 0xff00_0008,
                        0xff00_0009, 0xff00_000a, 0xff00_000b, 0xff00_000c,
                        0xff00_000d, 0xff00_000e, 0xff00_000f, 0xff00_0010
                },
                {0xff00_0011, 0xff00_0012, 0xff00_0013, 0xff00_0014},
                {0xff00_0015}
        };
        int[][] frame = VanillaTexturePixels.copyFrameMipRgba8(
                new int[]{4, 2, 1}, new int[]{4, 2, 1}, source,
                2, 2, 3, 2
        );
        require(java.util.Arrays.equals(frame[0], new int[]{
                        0xff0b_0000, 0xff0c_0000, 0xff0f_0000, 0xff10_0000
                })
                        && java.util.Arrays.equals(frame[1], new int[]{0xff14_0000})
                        && java.util.Arrays.equals(frame[2], new int[]{0xff15_0000}),
                "animated sprite mip crop must apply Minecraft's shifted frame origin at every level");
    }

    private static void rejectsInvalidTexturePixelWindows() {
        expectFailure(() -> VanillaTexturePixels.copyFrameRgba8(
                new int[4], 2, 2, 1, 1, -1, 2
        ));
        expectFailure(() -> VanillaTexturePixels.copyFrameMipRgba8(
                new int[]{2}, new int[]{2}, new int[][]{new int[3]},
                1, 1, 0, 2
        ));
        expectFailure(() -> VanillaTexturePixels.copyFrameMipRgba8(
                new int[]{2}, new int[]{2}, new int[][]{new int[4]},
                1, 1, 4, 2
        ));
    }

    private static void mapsVanillaTextureMetadataToSamplerContract() {
        requireSampling(false, false, TextureAsset.AddressMode.REPEAT, TextureAsset.Filter.NEAREST);
        requireSampling(true, false, TextureAsset.AddressMode.CLAMP_TO_EDGE, TextureAsset.Filter.NEAREST);
        requireSampling(false, true, TextureAsset.AddressMode.REPEAT, TextureAsset.Filter.LINEAR);
        requireSampling(true, true, TextureAsset.AddressMode.CLAMP_TO_EDGE, TextureAsset.Filter.LINEAR);
    }

    private static void requireSampling(
            boolean clamp,
            boolean blur,
            TextureAsset.AddressMode expectedAddress,
            TextureAsset.Filter expectedFilter
    ) {
        VanillaMaterialExtractor.TextureSampling sampling =
                VanillaMaterialExtractor.textureSampling(clamp, blur);
        require(sampling.addressU() == expectedAddress && sampling.addressV() == expectedAddress,
                "vanilla clamp metadata must control both sampler address axes");
        require(sampling.filter() == expectedFilter,
                "vanilla blur metadata must control both sampler min/mag filtering");
    }

    private static void reusesStablePositionSelection() {
        PositionedModelSelectionCache<Integer> cache = new PositionedModelSelectionCache<>(8);
        AtomicInteger selections = new AtomicInteger();
        int first = resolvePosition(cache, 17, 35, -9, 71, selections::incrementAndGet);
        int second = cache.find(17, 35, -9, 71);

        require(first == 1 && second == 1,
                "an unchanged block position must retain its published vanilla selection");
        require(selections.get() == 1,
                "stable section rebuilds must not replay BlockStateModel.collectParts");
        require(cache.stats().ownerMisses() == 1L && cache.stats().hits() == 1L,
                "stable rebuild diagnostics must aggregate one miss and one hit");
    }

    private static void preservesDifferentPositionSeeds() {
        PositionedModelSelectionCache<Long> cache = new PositionedModelSelectionCache<>(8);
        long firstSeed = 0x1020_3040_5060_7080L;
        long secondSeed = 0x1020_3040_5060_7081L;
        long firstVariant = resolvePosition(cache, 21, 1, 2, 3, () -> firstSeed & 1L);
        long secondVariant = resolvePosition(cache, 21, 2, 2, 3, () -> secondSeed & 1L);

        require(firstVariant != secondVariant,
                "different vanilla position seeds must retain distinct random model variants");
        require(cache.size() == 2,
                "different position seeds must not be merged before vanilla selection");
    }

    private static void invalidatesPositionSelectionOnReload() {
        PositionedModelSelectionCache<Integer> cache = new PositionedModelSelectionCache<>(8);
        AtomicInteger generationValue = new AtomicInteger(10);
        require(resolvePosition(cache, 2, 7, 8, 9, generationValue::get) == 10,
                "the initial generation must publish its selected model");

        generationValue.set(20);
        cache.clear(PositionedModelSelectionCache.MissReason.RESOURCE_RELOAD);
        int reloaded = resolvePosition(cache, 2, 7, 8, 9, generationValue::get);
        require(reloaded == 20,
                "resource reload must not reuse a selection from the old baked-model generation");
        require(cache.stats().generationMissReason() == PositionedModelSelectionCache.MissReason.RESOURCE_RELOAD,
                "the first post-reload miss must retain an explicit diagnostic reason");
    }

    private static void preventsStaleWorkerPublicationAfterReload() {
        PositionedModelSelectionCache<Integer> cache = new PositionedModelSelectionCache<>(8);
        long staleGeneration = cache.generation();
        cache.clear(PositionedModelSelectionCache.MissReason.RESOURCE_RELOAD);

        require(resolvePosition(cache, staleGeneration, 4, 12, 13, 14, () -> 10) == 10,
                "an already-started old-generation worker may finish its private result");
        require(resolvePosition(cache, 4, 12, 13, 14, () -> 20) == 20,
                "an old worker must not publish its model into the new generation page");
        require(cache.stats().staleGenerationBypasses() == 1L,
                "stale worker completion must be visible only as an aggregate bypass counter");
    }

    private static void preventsRetiredModelGenerationFromRetakingOwnership() {
        VanillaMaterialGenerationOwner owner = new VanillaMaterialGenerationOwner();
        Object oldModels = new Object();
        Object currentModels = new Object();

        long oldObservation = owner.snapshotEpoch();
        VanillaMaterialGenerationOwner.Acquisition old = owner.acquire(oldObservation, oldModels);
        require(old.transitioned() && owner.isCurrent(old.lease()),
                "the first baked-model set must acquire the active resource generation");

        owner.invalidate();
        VanillaMaterialGenerationOwner.Acquisition current =
                owner.acquire(owner.snapshotEpoch(), currentModels);
        require(current.transitioned() && owner.isCurrent(current.lease()),
                "the post-reload baked-model set must acquire a fresh generation");

        VanillaMaterialGenerationOwner.Acquisition lateOld = owner.acquire(oldObservation, oldModels);
        require(!lateOld.transitioned() && !lateOld.lease().current(),
                "a worker observed before reload must not transition ownership after the new set is active");
        require(owner.isCurrent(current.lease()) && !owner.isCurrent(old.lease()),
                "late old work must not displace or invalidate the current baked-model generation");
    }

    private static void boundsPositionSelectionPublication() {
        PositionedModelSelectionCache<Integer> cache = new PositionedModelSelectionCache<>(2);
        resolvePosition(cache, 1, 0, 0, 0, () -> 10);
        resolvePosition(cache, 1, 16, 0, 0, () -> 20);
        int third = resolvePosition(cache, 1, 32, 0, 0, () -> 30);

        require(cache.size() == 2, "position publication must remain within its configured capacity");
        require(cache.sectionCount() == 2, "capacity must apply to section pages");
        require(cache.evictionCount() == 1L, "capacity pressure must evict one section page");
        require(third == 30, "the new section page must publish its selected variant");
    }

    private static void resolvesConcurrentPositionMissOnce() {
        PositionedModelSelectionCache<Integer> cache = new PositionedModelSelectionCache<>(8);
        AtomicInteger selectionCount = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futures = IntStream.range(0, 8)
                    .mapToObj(index -> workers.submit(() -> {
                        start.await();
                        return resolvePosition(cache, 9, -33, 48, 129, () -> {
                            Thread.yield();
                            return selectionCount.incrementAndGet();
                        });
                    }))
                    .toList();
            start.countDown();
            for (Future<Integer> future : futures) {
                require(future.get(5, TimeUnit.SECONDS) == 1,
                        "all workers must observe the one published position selection");
            }
            require(selectionCount.get() == 1,
                    "concurrent section workers must execute vanilla selection exactly once per position");
        } catch (Exception ex) {
            throw new AssertionError("concurrent position publication failed", ex);
        } finally {
            workers.shutdownNow();
        }
    }

    private static void sustainsMillionPositionSectionPublicationWithoutThrash() {
        final int positionCount = 1_000_000;
        PositionedModelSelectionCache<Object> cache = new PositionedModelSelectionCache<>(256);
        Object[] finiteVariants = IntStream.range(0, 8).mapToObj(ignored -> new Object()).toArray();
        AtomicInteger selections = new AtomicInteger();

        for (int index = 0; index < positionCount; index++) {
            int sectionX = index >>> 12;
            int localIndex = index & 4_095;
            int worldX = (sectionX << 4) | (localIndex & 15);
            int worldZ = (localIndex >>> 4) & 15;
            int worldY = (localIndex >>> 8) & 15;
            int variant = index & 7;
            Object selected = resolvePosition(cache, 31, worldX, worldY, worldZ, () -> {
                selections.incrementAndGet();
                return finiteVariants[variant];
            });
            require(selected == finiteVariants[variant],
                    "a position must retain the exact finite selected-part publication");
        }
        for (int index = 0; index < positionCount; index++) {
            int sectionX = index >>> 12;
            int localIndex = index & 4_095;
            int worldX = (sectionX << 4) | (localIndex & 15);
            int worldZ = (localIndex >>> 4) & 15;
            int worldY = (localIndex >>> 8) & 15;
            Object selected = cache.find(31, worldX, worldY, worldZ);
            require(selected == finiteVariants[index & 7],
                    "stable positions must keep their finite variant identity");
        }

        PositionedModelSelectionCache.Stats stats = cache.stats();
        require(selections.get() == positionCount,
                "each new position must run selection exactly once");
        require(stats.sectionCount() == 245 && stats.evictedSections() == 0L,
                "one million dense positions must fit 245 section pages without eviction thrash");
        require(stats.positionCount() == positionCount && stats.hits() >= positionCount,
                "the stress cache must stay bounded by page slots and hit on the full rebuild");
        require(stats.ownerMisses() == positionCount && stats.sharedMisses() == 0L,
                "one million stable hits must not allocate new miss tokens or enter single-flight");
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

        int[] ordered = VanillaQuadGeometry.reorderFaceUvsForGeneratedVertices(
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

    private static void preservesGeneratedFaceUvOrderInModelPublication() {
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);
        RtTextureCatalog.FaceTexture bakedVertexOrder = new RtTextureCatalog.FaceTexture(
                7,
                uv2,
                uv3,
                uv0,
                uv1,
                false,
                -1,
                false,
                true,
                RtTextureCatalog.RENDER_LAYER_SOLID
        );
        RtTextureCatalog.ModelQuad quad = new RtTextureCatalog.ModelQuad(
                new float[]{
                        1.0F, 1.0F, 1.0F,
                        0.0F, 1.0F, 1.0F,
                        0.0F, 0.0F, 1.0F,
                        1.0F, 0.0F, 1.0F
                },
                FaceDirection.POSITIVE_Z,
                bakedVertexOrder,
                true
        );
        RtTextureCatalog.FaceTexture generated = VanillaMaterialExtractor.generatedFaceTexture(
                new RtTextureCatalog.ModelQuads(true, List.of(quad)),
                RtTextureCatalog.FaceTexture.missing(),
                FaceDirection.POSITIVE_Z
        );

        require(generated.uv0() == uv0 && generated.uv1() == uv1
                        && generated.uv2() == uv2 && generated.uv3() == uv3,
                "selected model publication must retain generated-face UV order, not baked vertex order");
    }

    private static void normalizesEverySimpleCubeFacePublication() {
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);
        int[] canonicalUvs = {uv0, uv1, uv2, uv3};
        List<RtTextureCatalog.ModelQuad> rotated = new java.util.ArrayList<>();
        for (FaceDirection direction : FaceDirection.values()) {
            float[] canonicalPositions = generatedFacePositions(direction);
            float[] rotatedPositions = rotateVertices(canonicalPositions, 1, 3);
            RtTextureCatalog.FaceTexture texture = new RtTextureCatalog.FaceTexture(
                    7,
                    canonicalUvs[1], canonicalUvs[2], canonicalUvs[3], canonicalUvs[0],
                    false, -1, false, true, RtTextureCatalog.RENDER_LAYER_SOLID
            );
            rotated.add(new RtTextureCatalog.ModelQuad(rotatedPositions, direction, texture, true));
        }

        List<RtTextureCatalog.ModelQuad> normalized =
                VanillaMaterialExtractor.normalizeSimpleCubeQuads(rotated);
        require(normalized.size() == FaceDirection.values().length,
                "simple cube normalization must retain every face");
        for (RtTextureCatalog.ModelQuad quad : normalized) {
            int[] actualUvs = {
                    quad.texture().uv0(), quad.texture().uv1(),
                    quad.texture().uv2(), quad.texture().uv3()
            };
            require(java.util.Arrays.equals(actualUvs, canonicalUvs),
                    "simple cube UVs must follow generated vertex order for " + quad.direction());
            require(java.util.Arrays.equals(quad.positions(), generatedFacePositions(quad.direction())),
                    "simple cube positions must use generated vertex order for " + quad.direction());
        }
    }

    private static float[] generatedFacePositions(FaceDirection direction) {
        return switch (direction) {
            case NEGATIVE_X -> new float[]{0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0};
            case POSITIVE_X -> new float[]{1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1};
            case NEGATIVE_Y -> new float[]{0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1};
            case POSITIVE_Y -> new float[]{0, 1, 1, 1, 1, 1, 1, 1, 0, 0, 1, 0};
            case NEGATIVE_Z -> new float[]{1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0};
            case POSITIVE_Z -> new float[]{0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1};
        };
    }

    private static float[] rotateVertices(float[] values, int rotation, int stride) {
        float[] rotated = new float[values.length];
        for (int vertex = 0; vertex < 4; vertex++) {
            int sourceVertex = (vertex + rotation) & 3;
            System.arraycopy(values, sourceVertex * stride, rotated, vertex * stride, stride);
        }
        return rotated;
    }

    private static void acceptsSixteenUnitModelCoordinates() {
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);

        int[] ordered = VanillaQuadGeometry.reorderFaceUvsForGeneratedVertices(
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
                expectFailure(() -> VanillaQuadGeometry.reorderFaceUvsForGeneratedVertices(
                        FaceDirection.POSITIVE_Y,
                        new float[9],
                        new int[4]
                )) instanceof IllegalArgumentException,
                "malformed quad positions should be rejected"
        );
        require(
                expectFailure(() -> VanillaQuadGeometry.reorderFaceUvsForGeneratedVertices(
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

    private static <V> V resolvePosition(
            PositionedModelSelectionCache<V> cache,
            int voxelTypeId,
            int worldX,
            int worldY,
            int worldZ,
            Supplier<? extends V> resolver
    ) {
        return resolvePosition(
                cache,
                cache.generation(),
                voxelTypeId,
                worldX,
                worldY,
                worldZ,
                resolver
        );
    }

    private static <V> V resolvePosition(
            PositionedModelSelectionCache<V> cache,
            long expectedGeneration,
            int voxelTypeId,
            int worldX,
            int worldY,
            int worldZ,
            Supplier<? extends V> resolver
    ) {
        while (true) {
            V cached = cache.find(expectedGeneration, voxelTypeId, worldX, worldY, worldZ);
            if (cached != null) {
                return cached;
            }
            if (!cache.isCurrent(expectedGeneration)) {
                return resolver.get();
            }
            boolean owner = cache.beginMiss(
                    expectedGeneration,
                    voxelTypeId,
                    worldX,
                    worldY,
                    worldZ
            );
            if (!owner) {
                continue;
            }
            try {
                V resolved = resolver.get();
                cache.publishMiss(
                        expectedGeneration,
                        voxelTypeId,
                        worldX,
                        worldY,
                        worldZ,
                        resolved
                );
                return resolved;
            } catch (RuntimeException | Error failure) {
                cache.failMiss(expectedGeneration, voxelTypeId, worldX, worldY, worldZ);
                throw failure;
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
