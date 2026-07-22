package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Suppresses repeated immutable material and texture generations before scene publication.
 *
 * <p>Compiled sections are deliberately self-contained and therefore repeat dependency values.
 * This ledger lives at the composition root, after validation but before the accumulator, so
 * self-contained worker facts do not turn into one full texture upload per section rebuild.</p>
 */
public final class SceneAssetStagingLedger {
    private final Map<Long, TextureAsset> textures = new HashMap<>();
    private final Map<Long, MaterialAsset> materials = new HashMap<>();

    public synchronized SceneDelta filter(SceneDelta delta) {
        SceneDelta checked = Objects.requireNonNull(delta, "delta");
        if (checked.reset()) {
            clear();
        }
        var removedTextureIds = checked.removals().textureIds();
        while (removedTextureIds.hasRemaining()) {
            textures.remove(removedTextureIds.get());
        }
        var removedMaterialIds = checked.removals().materialIds();
        while (removedMaterialIds.hasRemaining()) {
            materials.remove(removedMaterialIds.get());
        }
        ArrayList<TextureAsset> changedTextures = new ArrayList<>();
        for (TextureAsset texture : checked.upserts().textures()) {
            TextureAsset previous = textures.put(texture.id(), texture);
            // TextureAsset is immutable but intentionally has identity equality. The registry
            // reuses the exact instance for one source generation and replaces it on pixel change.
            if (previous != texture) {
                changedTextures.add(texture);
            }
        }
        ArrayList<MaterialAsset> changedMaterials = new ArrayList<>();
        for (MaterialAsset material : checked.upserts().materials()) {
            MaterialAsset previous = materials.put(material.id(), material);
            if (!Objects.equals(previous, material)) {
                changedMaterials.add(material);
            }
        }
        return new SceneDelta(
                checked.reset(),
                new SceneTransaction.Upserts(
                        changedTextures,
                        changedMaterials,
                        checked.upserts().meshes(),
                        checked.upserts().instances(),
                        checked.upserts().lights()
                ),
                checked.removals()
        );
    }

    public synchronized void clear() {
        textures.clear();
        materials.clear();
    }
}
