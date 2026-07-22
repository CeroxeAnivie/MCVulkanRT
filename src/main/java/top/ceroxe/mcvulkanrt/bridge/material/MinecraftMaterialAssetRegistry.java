package top.ceroxe.mcvulkanrt.bridge.material;

import top.ceroxe.mcvulkanrt.bridge.runtime.SceneAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;

import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.IntToLongFunction;

/**
 * Stable Minecraft-material to renderer-api identity map.
 *
 * <p>Texture animation replaces pixels under one renderer texture id. Blend/emission changes use
 * a distinct material id but still share that texture. The registry owns only identities; pixel
 * generations remain immutable values exported by {@link VanillaMaterialExtractor}.</p>
 */
public final class MinecraftMaterialAssetRegistry {
    private final SceneAssetIdAllocator ids;
    private final Map<Integer, Long> textureIds = new HashMap<>();
    private final Map<Integer, CachedTexture> textures = new HashMap<>();
    private final Map<MaterialKey, Long> materialIds = new HashMap<>();
    private final Map<MaterialKey, MaterialAsset> materials = new HashMap<>();
    private final IntToLongFunction textureGeneration;
    private final BiFunction<Integer, Long, VanillaMaterialExtractor.ExportedTexture> textureExporter;

    public MinecraftMaterialAssetRegistry(SceneAssetIdAllocator ids) {
        this(
                ids,
                VanillaMaterialExtractor::textureGeneration,
                VanillaMaterialExtractor::exportTextureGeneration
        );
    }

    MinecraftMaterialAssetRegistry(
            SceneAssetIdAllocator ids,
            IntToLongFunction textureGeneration,
            BiFunction<Integer, Long, VanillaMaterialExtractor.ExportedTexture> textureExporter
    ) {
        this.ids = Objects.requireNonNull(ids, "ids");
        this.textureGeneration = Objects.requireNonNull(textureGeneration, "textureGeneration");
        this.textureExporter = Objects.requireNonNull(textureExporter, "textureExporter");
    }

    public synchronized MaterialGeneration resolve(
            int vanillaTextureId,
            MaterialAsset.BlendMode blendMode,
            int emissiveColorRgba8,
            float emissiveStrength,
            boolean doubleSided
    ) {
        if (vanillaTextureId < 0) {
            throw new IllegalArgumentException("vanillaTextureId must not be negative");
        }
        MaterialAsset.BlendMode checkedBlend = Objects.requireNonNull(blendMode, "blendMode");
        long textureId = textureIds.computeIfAbsent(
                vanillaTextureId,
                ignored -> ids.next(SceneAssetIdAllocator.Domain.TEXTURE)
        );
        MaterialKey key = new MaterialKey(
                vanillaTextureId, checkedBlend, emissiveColorRgba8,
                emissiveStrength, doubleSided
        );
        long materialId = materialIds.computeIfAbsent(
                key,
                ignored -> ids.next(SceneAssetIdAllocator.Domain.MATERIAL)
        );
        TextureAsset texture = resolveTexture(vanillaTextureId, textureId);
        MaterialAsset material = materials.computeIfAbsent(key, ignored -> new MaterialAsset(
                    materialId,
                    checkedBlend,
                    0xffff_ffff,
                    textureId,
                    -1L,
                    -1L,
                    -1L,
                    emissiveColorRgba8,
                    emissiveStrength,
                    checkedBlend == MaterialAsset.BlendMode.MASKED ? 0.5F : 0.0F,
                    // Vanilla terrain describes diffuse color and alpha behavior, not authored
                    // PBR metal/roughness/transmission. Neutral dielectric values preserve those
                    // facts without pretending every translucent quad is refractive water.
                    1.0F,
                    0.0F,
                    0.0F,
                    1.0F,
                    doubleSided,
                    MaterialAsset.ShadingModel.LIGHTMAP_MODULATED
            ));
        return new MaterialGeneration(texture, material);
    }

    private TextureAsset resolveTexture(int vanillaTextureId, long rendererTextureId) {
        long observedGeneration = textureGeneration.applyAsLong(vanillaTextureId);
        if (observedGeneration <= 0L) {
            throw new IllegalStateException("texture source returned a non-positive generation");
        }
        CachedTexture current = textures.get(vanillaTextureId);
        if (current != null && current.sourceGeneration == observedGeneration) {
            return current.asset;
        }
        VanillaMaterialExtractor.ExportedTexture exported = Objects.requireNonNull(
                textureExporter.apply(vanillaTextureId, rendererTextureId),
                "textureExporter result"
        );
        if (exported.asset().id() != rendererTextureId) {
            throw new IllegalStateException("texture exporter changed the assigned renderer id");
        }
        if (current == null || exported.sourceGeneration() >= current.sourceGeneration) {
            current = new CachedTexture(exported.sourceGeneration(), exported.asset());
            textures.put(vanillaTextureId, current);
        }
        return current.asset;
    }

    /** Refreshes only API-resident vanilla slots reported dirty by the animation owner. */
    public synchronized List<TextureAsset> refreshTextures(int[] vanillaTextureIds) {
        Objects.requireNonNull(vanillaTextureIds, "vanillaTextureIds");
        ArrayList<TextureAsset> replacements = new ArrayList<>();
        for (int vanillaTextureId : vanillaTextureIds) {
            if (vanillaTextureId < 0) {
                throw new IllegalArgumentException("vanilla texture ids must not be negative");
            }
            Long rendererTextureId = textureIds.get(vanillaTextureId);
            if (rendererTextureId == null) {
                continue;
            }
            CachedTexture previous = textures.get(vanillaTextureId);
            TextureAsset current = resolveTexture(vanillaTextureId, rendererTextureId);
            if (previous == null || previous.asset != current) {
                replacements.add(current);
            }
        }
        return List.copyOf(replacements);
    }

    public record MaterialGeneration(TextureAsset texture, MaterialAsset material) {
        public MaterialGeneration {
            texture = Objects.requireNonNull(texture, "texture");
            material = Objects.requireNonNull(material, "material");
            if (material.baseColorTextureId() != texture.id()) {
                throw new IllegalArgumentException("material generation must reference its texture");
            }
        }
    }

    private record MaterialKey(
            int vanillaTextureId,
            MaterialAsset.BlendMode blendMode,
            int emissiveColorRgba8,
            float emissiveStrength,
            boolean doubleSided
    ) {
        private MaterialKey {
            if (!Float.isFinite(emissiveStrength) || emissiveStrength < 0.0F) {
                throw new IllegalArgumentException("emissiveStrength must be finite and non-negative");
            }
        }
    }

    private record CachedTexture(long sourceGeneration, TextureAsset asset) {
        private CachedTexture {
            if (sourceGeneration <= 0L) {
                throw new IllegalArgumentException("sourceGeneration must be positive");
            }
            asset = Objects.requireNonNull(asset, "asset");
        }
    }
}
