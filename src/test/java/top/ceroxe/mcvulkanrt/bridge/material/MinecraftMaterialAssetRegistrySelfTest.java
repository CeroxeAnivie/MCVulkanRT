package top.ceroxe.mcvulkanrt.bridge.material;

import top.ceroxe.mcvulkanrt.bridge.runtime.SceneAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Verifies stable public asset identity and replacement texture generations. */
public final class MinecraftMaterialAssetRegistrySelfTest {
    private MinecraftMaterialAssetRegistrySelfTest() {
    }

    public static void main(String[] args) {
        preservesStableTextureAndMaterialIdentity();
        replacesPixelsWithoutChangingTextureIdentity();
        exportsRendererRgbaByteOrder();
        rejectsStaleTextureSourcesAfterReload();
        reallocatesChangedTextureDimensionsWithoutChangingId();
        System.out.println("MinecraftMaterialAssetRegistrySelfTest passed");
    }

    private static void preservesStableTextureAndMaterialIdentity() {
        Map<Integer, Long> generations = new HashMap<>();
        generations.put(7, 1L);
        MinecraftMaterialAssetRegistry registry = registry(generations);

        MinecraftMaterialAssetRegistry.MaterialGeneration first = registry.resolve(
                7, MaterialAsset.BlendMode.OPAQUE, 0, 0.0F, true
        );
        MinecraftMaterialAssetRegistry.MaterialGeneration repeated = registry.resolve(
                7, MaterialAsset.BlendMode.OPAQUE, 0, 0.0F, true
        );
        MinecraftMaterialAssetRegistry.MaterialGeneration masked = registry.resolve(
                7, MaterialAsset.BlendMode.MASKED, 0, 0.0F, true
        );
        MinecraftMaterialAssetRegistry.MaterialGeneration translucent = registry.resolve(
                7, MaterialAsset.BlendMode.TRANSLUCENT, 0, 0.0F, true
        );

        require(first.texture() == repeated.texture(), "stable source generation must reuse its immutable texture");
        require(first.material() == repeated.material(), "stable material semantics must reuse one immutable material");
        require(first.material().id() != masked.material().id(), "blend mode must participate in material identity");
        require(first.texture().id() == masked.texture().id(), "blend variants must share one texture identity");
        require(masked.material().alphaCutoff() == 0.5F, "masked terrain must retain an explicit alpha cutoff");
        require(masked.material().shadingModel() == MaterialAsset.ShadingModel.LIGHTMAP_MODULATED,
                "Minecraft terrain must opt into source-compatible lightmap shading");
        require(translucent.material().transmission() == 0.0F
                        && translucent.material().indexOfRefraction() == 1.0F,
                "generic translucent terrain must not be fabricated as refractive water");
    }

    private static void replacesPixelsWithoutChangingTextureIdentity() {
        Map<Integer, Long> generations = new HashMap<>();
        generations.put(4, 1L);
        MinecraftMaterialAssetRegistry registry = registry(generations);
        TextureAsset first = registry.resolve(4, MaterialAsset.BlendMode.OPAQUE, 0, 0.0F, true).texture();

        generations.put(4, 2L);
        var refreshed = registry.refreshTextures(new int[]{4});
        require(refreshed.size() == 1, "one dirty resident texture must produce one replacement");
        TextureAsset replacement = refreshed.get(0);
        require(first.id() == replacement.id(), "animation must replace pixels under one stable texture id");
        require(first != replacement, "a changed source generation must publish a new immutable texture value");
        require(Byte.toUnsignedInt(replacement.rgba8().get(0)) == 2,
                "replacement pixels must come from the new source generation");
        require(replacement.addressU() == first.addressU()
                        && replacement.addressV() == first.addressV()
                        && replacement.filter() == first.filter(),
                "a source generation replacement must preserve its sampler contract");
        require(registry.refreshTextures(new int[]{4}).isEmpty(),
                "an already refreshed generation must not be published twice");
    }

    private static void exportsRendererRgbaByteOrder() {
        TextureAsset missing = VanillaMaterialExtractor.exportTextureAsset(0, 17L);
        ByteBuffer pixels = missing.rgba8();
        require(Byte.toUnsignedInt(pixels.get(0)) == 255
                        && Byte.toUnsignedInt(pixels.get(1)) == 0
                        && Byte.toUnsignedInt(pixels.get(2)) == 255
                        && Byte.toUnsignedInt(pixels.get(3)) == 255,
                "packed extractor pixels must export tightly packed R,G,B,A bytes");
    }

    private static void rejectsStaleTextureSourcesAfterReload() {
        TextureSourceGenerationLedger ledger = new TextureSourceGenerationLedger();
        Object firstContents = new Object();
        var first = ledger.requestReference("minecraft:block/stone", firstContents);
        require(!first.published() && ledger.publish(first.ticket()),
                "the first source generation must publish once");
        require(ledger.requestReference("minecraft:block/stone", firstContents).published(),
                "the same SpriteContents identity must reuse its published generation");

        ledger.invalidateResources();
        Object replacementContents = new Object();
        var replacement = ledger.requestReference("minecraft:block/stone", replacementContents);
        require(!ledger.isCurrent(first.ticket()) && !ledger.publish(first.ticket()),
                "a worker from the retired resource generation must not publish old pixels");
        require(ledger.publish(replacement.ticket()),
                "the replacement SpriteContents generation must remain publishable");

        var valueFirst = ledger.requestValue("minecraft:textures/gui/icon.png", new String("same"));
        require(ledger.publish(valueFirst.ticket()), "the first value-owned source must publish");
        require(ledger.requestValue("minecraft:textures/gui/icon.png", new String("same")).published(),
                "value-owned resource identifiers must not reload for equivalent values");
    }

    private static void reallocatesChangedTextureDimensionsWithoutChangingId() {
        String name = "mcvulkanrt:selftest/reload-resize";
        try (RtTextureCatalog.TestTextureScope scope = RtTextureCatalog.installTestTexturesForSelfTest(
                List.of(new RtTextureCatalog.TestTexture(name, 1, 1, new int[]{0xff00_00ff}))
        )) {
            int textureId = scope.textureId(name);
            int textureCount = RtTextureCatalog.snapshot().textureCount();
            RtTextureCatalog.replaceTexture(
                    textureId,
                    2,
                    1,
                    new int[]{0xff00_ff00, 0xffff_0000}
            );
            RtTextureCatalog.Snapshot replaced = RtTextureCatalog.snapshot();
            int[] records = replaced.textureRecords();
            int recordOffset = textureId * RtTextureCatalog.INTS_PER_TEXTURE_RECORD;
            require(replaced.textureCount() == textureCount,
                    "resource resize must preserve the stable texture slot count");
            require(records[recordOffset + 1] == 2 && records[recordOffset + 2] == 1,
                    "resource resize must publish the replacement dimensions");
        }
    }

    private static MinecraftMaterialAssetRegistry registry(Map<Integer, Long> generations) {
        return new MinecraftMaterialAssetRegistry(
                new SceneAssetIdAllocator(),
                textureId -> generations.getOrDefault(textureId, 0L),
                (textureId, rendererId) -> {
                    long generation = generations.getOrDefault(textureId, 0L);
                    byte value = (byte) generation;
                    return new VanillaMaterialExtractor.ExportedTexture(
                            generation,
                            new TextureAsset(
                                    rendererId, 1, 1,
                                    TextureAsset.ColorSpace.SRGB,
                                    TextureAsset.AddressMode.REPEAT,
                                    TextureAsset.AddressMode.CLAMP_TO_EDGE,
                                    TextureAsset.Filter.LINEAR,
                                    new byte[]{value, 0, 0, (byte) 255}
                            )
                    );
                }
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
