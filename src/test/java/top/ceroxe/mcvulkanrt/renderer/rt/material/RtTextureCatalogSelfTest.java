package top.ceroxe.mcvulkanrt.renderer.rt.material;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;

import java.util.List;

public final class RtTextureCatalogSelfTest {
    private RtTextureCatalogSelfTest() {
    }

    public static void main(String[] args) {
        reordersQuadUvsToGeneratedFaceVertexOrder();
        acceptsSixteenUnitModelCoordinates();
        keepsTranslucentLayersOutOfAlphaCutoutAnyHit();
        computesAlphaCutoutFromQuadUvRegion();
        updatesScopedTexturePixelsAndRevision();
        reusesSnapshotWithinOneTextureRevision();
        advancesAnimatedTexturePixelsOnCatalogTicks();
        preservesLoadedAnimatedTextureMetadataDuringRegistration();
        rejectsMalformedUvReorderInputs();
        System.out.println("RtTextureCatalogSelfTest passed");
    }

    private static void reordersQuadUvsToGeneratedFaceVertexOrder() {
        int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
        int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
        int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
        int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);

        int[] ordered = RtTextureCatalog.reorderFaceUvsForGeneratedVertices(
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

        int[] ordered = RtTextureCatalog.reorderFaceUvsForGeneratedVertices(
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
                expectFailure(() -> RtTextureCatalog.reorderFaceUvsForGeneratedVertices(
                        FaceDirection.POSITIVE_Y,
                        new float[9],
                        new int[4]
                )) instanceof IllegalArgumentException,
                "malformed quad positions should be rejected"
        );
        require(
                expectFailure(() -> RtTextureCatalog.reorderFaceUvsForGeneratedVertices(
                        FaceDirection.POSITIVE_Y,
                        new float[12],
                        new int[3]
                )) instanceof IllegalArgumentException,
                "malformed quad UVs should be rejected"
        );
    }

    private static void keepsTranslucentLayersOutOfAlphaCutoutAnyHit() {
        require(
                RtTextureCatalog.materialAlphaCutout(ChunkSectionLayer.CUTOUT.name(), true),
                "CUTOUT layer with transparent texels must use alpha-cutout any-hit"
        );
        ChunkSectionLayer cutoutMipped = optionalLayer("CUTOUT_MIPPED");
        if (cutoutMipped != null) {
            require(
                    RtTextureCatalog.materialAlphaCutout(cutoutMipped.name(), true),
                    "CUTOUT_MIPPED layer with transparent texels must use alpha-cutout any-hit"
            );
        }
        require(
                !RtTextureCatalog.materialAlphaCutout(ChunkSectionLayer.CUTOUT.name(), false),
                "CUTOUT layer without transparent texels should stay in opaque geometry"
        );
        require(
                !RtTextureCatalog.materialAlphaCutout(ChunkSectionLayer.SOLID.name(), true),
                "SOLID layer must not infer alpha-cutout from texture transparency alone"
        );
        require(
                !RtTextureCatalog.materialAlphaCutout(ChunkSectionLayer.TRANSLUCENT.name(), true),
                "TRANSLUCENT water/glass layer must not be routed through masked any-hit"
        );
    }

    private static void computesAlphaCutoutFromQuadUvRegion() {
        try (RtTextureCatalog.TestTextureScope scope = RtTextureCatalog.installTestTexturesForSelfTest(List.of(
                new RtTextureCatalog.TestTexture(
                        "mcvulkanrt:selftest/region_cutout",
                        4,
                        4,
                        new int[]{
                                rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(0, 0, 0, 0),
                                rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(0, 0, 0, 0),
                                rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(0, 0, 0, 0),
                                rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(255, 0, 0, 255), rgba8(0, 0, 0, 0)
                        }
                )
        ))) {
            int textureId = scope.textureId("mcvulkanrt:selftest/region_cutout");
            int opaque0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
            int opaque1 = RtTextureCatalog.packUv16(0.5F, 0.0F);
            int opaque2 = RtTextureCatalog.packUv16(0.5F, 1.0F);
            int opaque3 = RtTextureCatalog.packUv16(0.0F, 1.0F);
            int cutout0 = RtTextureCatalog.packUv16(0.75F, 0.0F);
            int cutout1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
            int cutout2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
            int cutout3 = RtTextureCatalog.packUv16(0.75F, 1.0F);

            require(
                    !RtTextureCatalog.textureRegionHasAlphaCutoutTexels(textureId, opaque0, opaque1, opaque2, opaque3),
                    "opaque UV island must not inherit alpha-cutout from unused transparent texels"
            );
            require(
                    RtTextureCatalog.textureRegionHasAlphaCutoutTexels(textureId, cutout0, cutout1, cutout2, cutout3),
                    "UV island covering alpha-zero texels must be marked alpha-cutout"
            );
            require(
                    RtTextureCatalog.materialAlphaCutout(ChunkSectionLayer.CUTOUT.name(),
                            RtTextureCatalog.textureRegionHasAlphaCutoutTexels(textureId, cutout0, cutout1, cutout2, cutout3)),
                    "CUTOUT layer must consume region-level alpha-zero texels"
            );
            require(
                    !RtTextureCatalog.materialAlphaCutout(ChunkSectionLayer.TRANSLUCENT.name(),
                            RtTextureCatalog.textureRegionHasAlphaCutoutTexels(textureId, cutout0, cutout1, cutout2, cutout3)),
                    "TRANSLUCENT layer must stay out of masked any-hit even when a region has alpha-zero texels"
            );
        }

        try (RtTextureCatalog.TestTextureScope scope = RtTextureCatalog.installTestTexturesForSelfTest(List.of(
                new RtTextureCatalog.TestTexture(
                        "mcvulkanrt:selftest/region_translucent",
                        2,
                        2,
                        new int[]{
                                rgba8(80, 120, 255, 128), rgba8(80, 120, 255, 128),
                                rgba8(80, 120, 255, 128), rgba8(80, 120, 255, 128)
                        }
                )
        ))) {
            int textureId = scope.textureId("mcvulkanrt:selftest/region_translucent");
            int uv0 = RtTextureCatalog.packUv16(0.0F, 0.0F);
            int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
            int uv2 = RtTextureCatalog.packUv16(1.0F, 1.0F);
            int uv3 = RtTextureCatalog.packUv16(0.0F, 1.0F);

            require(
                    !RtTextureCatalog.textureRegionHasAlphaCutoutTexels(textureId, uv0, uv1, uv2, uv3),
                    "translucent but non-zero alpha texels must not become alpha-cutout"
            );
        }

        try (RtTextureCatalog.TestTextureScope scope = RtTextureCatalog.installAnimatedTestTexturesForSelfTest(List.of(
                new RtTextureCatalog.TestAnimatedTexture(
                        "mcvulkanrt:selftest/animated_region_cutout",
                        2,
                        2,
                        List.of(
                                new int[]{
                                        rgba8(60, 180, 80, 255), rgba8(60, 180, 80, 255),
                                        rgba8(60, 180, 80, 255), rgba8(60, 180, 80, 255)
                                },
                                new int[]{
                                        rgba8(60, 180, 80, 255), rgba8(0, 0, 0, 0),
                                        rgba8(60, 180, 80, 255), rgba8(60, 180, 80, 255)
                                }
                        ),
                        1
                )
        ))) {
            int textureId = scope.textureId("mcvulkanrt:selftest/animated_region_cutout");
            int uv0 = RtTextureCatalog.packUv16(0.5F, 0.0F);
            int uv1 = RtTextureCatalog.packUv16(1.0F, 0.0F);
            int uv2 = RtTextureCatalog.packUv16(1.0F, 0.5F);
            int uv3 = RtTextureCatalog.packUv16(0.5F, 0.5F);

            require(
                    RtTextureCatalog.textureRegionHasAlphaCutoutTexels(textureId, uv0, uv1, uv2, uv3),
                    "animated cutout regions must account for alpha-zero texels in any authored frame"
            );
        }
    }

    private static ChunkSectionLayer optionalLayer(String name) {
        try {
            return Enum.valueOf(ChunkSectionLayer.class, name);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static void updatesScopedTexturePixelsAndRevision() {
        try (RtTextureCatalog.TestTextureScope scope = RtTextureCatalog.installTestTexturesForSelfTest(List.of(
                new RtTextureCatalog.TestTexture(
                        "mcvulkanrt:selftest/static_replace",
                        1,
                        1,
                        new int[]{rgba8(10, 20, 30, 255)}
                )
        ))) {
            int textureId = scope.textureId("mcvulkanrt:selftest/static_replace");
            RtTextureCatalog.Snapshot before = RtTextureCatalog.snapshot();
            scope.replaceTexturePixels(textureId, new int[]{rgba8(200, 40, 20, 255)});
            RtTextureCatalog.Snapshot after = RtTextureCatalog.snapshot();

            require(after.revision() > before.revision(), "texture pixel replacement must advance catalog revision");
            require(texturePixel(after, textureId, 0) == rgba8(200, 40, 20, 255),
                    "texture pixel replacement must affect the uploaded RT texture snapshot");
        }
    }

    private static void reusesSnapshotWithinOneTextureRevision() {
        RtTextureCatalog.Snapshot first = RtTextureCatalog.snapshot();
        RtTextureCatalog.Snapshot second = RtTextureCatalog.snapshot();
        require(first == second, "one texture revision must reuse its immutable flattened snapshot");
    }

    private static void advancesAnimatedTexturePixelsOnCatalogTicks() {
        try (RtTextureCatalog.TestTextureScope scope = RtTextureCatalog.installAnimatedTestTexturesForSelfTest(List.of(
                new RtTextureCatalog.TestAnimatedTexture(
                        "mcvulkanrt:selftest/animated_fire",
                        1,
                        1,
                        List.of(
                                new int[]{rgba8(255, 32, 0, 255)},
                                new int[]{rgba8(255, 224, 32, 255)}
                        ),
                        1
                )
        ))) {
            int textureId = scope.textureId("mcvulkanrt:selftest/animated_fire");
            RtTextureCatalog.Snapshot before = RtTextureCatalog.snapshot();
            RtTextureCatalog.AnimationUpdate update = RtTextureCatalog.advanceAnimations();
            RtTextureCatalog.Snapshot after = RtTextureCatalog.snapshot();

            require(update.animatedTextures() == 1, "catalog tick should see the registered animated texture");
            require(update.changedTextures() == 1, "catalog tick should advance one animated texture frame");
            require(after.revision() > before.revision(), "animated texture tick must advance catalog revision");
            require(texturePixel(after, textureId, 0) == rgba8(255, 224, 32, 255),
                    "animated texture tick must publish the next frame into the RT snapshot");
        }
    }

    private static void preservesLoadedAnimatedTextureMetadataDuringRegistration() {
        try (RtTextureCatalog.TestTextureScope scope =
                     RtTextureCatalog.installLoadedAnimatedTestTexturesForSelfTest(List.of(
                             new RtTextureCatalog.TestAnimatedTexture(
                                     "mcvulkanrt:selftest/loaded_animated_water",
                                     1,
                                     1,
                                     List.of(
                                             new int[]{rgba8(20, 72, 180, 192)},
                                             new int[]{rgba8(32, 96, 220, 192)}
                                     ),
                                     1
                             )
                     ))) {
            int textureId = scope.textureId("mcvulkanrt:selftest/loaded_animated_water");
            RtTextureCatalog.Snapshot before = RtTextureCatalog.snapshot();
            RtTextureCatalog.AnimationUpdate update = RtTextureCatalog.advanceAnimations();
            RtTextureCatalog.Snapshot after = RtTextureCatalog.snapshot();

            require(update.animatedTextures() == 1,
                    "loaded vanilla-style texture registration must preserve animation metadata");
            require(update.changedTextures() == 1,
                    "loaded vanilla-style animated texture should advance on catalog ticks");
            require(after.revision() > before.revision(),
                    "loaded vanilla-style animated texture must advance the material catalog revision");
            require(texturePixel(after, textureId, 0) == rgba8(32, 96, 220, 192),
                    "loaded vanilla-style animated texture must publish its next frame");
        }
    }

    private static int texturePixel(RtTextureCatalog.Snapshot snapshot, int textureId, int localPixelIndex) {
        int[] records = snapshot.textureRecords();
        int[] pixels = snapshot.texturePixels();
        int recordOffset = textureId * RtTextureCatalog.INTS_PER_TEXTURE_RECORD;
        int pixelOffset = records[recordOffset];
        return pixels[pixelOffset + localPixelIndex];
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return (red & 0xFF)
                | ((green & 0xFF) << 8)
                | ((blue & 0xFF) << 16)
                | ((alpha & 0xFF) << 24);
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
