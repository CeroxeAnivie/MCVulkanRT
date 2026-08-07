package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** Reload-time validation for the immutable resource generation's complete API reference graph. */
final class RtAssetReferenceClosure {
    private RtAssetReferenceClosure() {
    }

    static long validate(
            RtResolvedPart[] parts,
            RtResolvedFluidModel[] fluidModels,
            TextureAsset[] textures,
            MaterialAsset[] materials,
            Set<Long> runtimeTextureOwners
    ) {
        Set<Long> textureIds = uniqueTextureIds(textures);
        Set<Long> materialIds = new HashSet<>(hashCapacity(materials.length));
        Set<Long> referencedTextures = new HashSet<>(hashCapacity(textures.length));
        long fingerprint = 0x6a09e667f3bcc909L;
        for (MaterialAsset material : materials) {
            if (!materialIds.add(material.id())) {
                throw new IllegalArgumentException("resource generation contains a duplicate material ID");
            }
            fingerprint = mix(fingerprint, material.id());
            fingerprint = requireTexture(textureIds, referencedTextures, material.baseColorTextureId(), fingerprint);
            fingerprint = requireTexture(textureIds, referencedTextures, material.normalTextureId(), fingerprint);
            fingerprint = requireTexture(
                    textureIds, referencedTextures, material.metallicRoughnessTextureId(), fingerprint
            );
            fingerprint = requireTexture(textureIds, referencedTextures, material.emissiveTextureId(), fingerprint);
        }

        // Frame-time domains do not exist in the immutable block/fluid material graph. Their
        // generation builder must explicitly retain the exact texture IDs they can consume.
        Objects.requireNonNull(runtimeTextureOwners, "runtimeTextureOwners");
        long[] sortedRuntimeOwners = runtimeTextureOwners.stream()
                .mapToLong(Long::longValue)
                .sorted()
                .toArray();
        for (long textureId : sortedRuntimeOwners) {
            if (!textureIds.contains(textureId)) {
                throw new IllegalArgumentException(
                        "runtime texture owner references an absent texture ID"
                );
            }
            referencedTextures.add(textureId);
            fingerprint = mix(fingerprint, textureId);
        }

        Set<Long> referencedMaterials = new HashSet<>(hashCapacity(materials.length));
        for (RtResolvedPart part : parts) {
            for (int bucket = 0; bucket <= RtResolvedPart.UNCULLED_BUCKET; bucket++) {
                for (RtResolvedQuad quad : part.rawQuads(bucket)) {
                    if (!materialIds.contains(quad.materialId())) {
                        throw new IllegalArgumentException("resolved quad references an absent material ID");
                    }
                    referencedMaterials.add(quad.materialId());
                    fingerprint = mix(fingerprint, quad.materialId());
                }
            }
        }
        for (RtResolvedFluidModel fluidModel : fluidModels) {
            long[] fluidMaterialIds = {
                    fluidModel.stillMaterialId(), fluidModel.flowingMaterialId(),
                    fluidModel.overlayMaterialId()
            };
            for (long materialId : fluidMaterialIds) {
                if (materialId < 0L) continue;
                if (!materialIds.contains(materialId)) {
                    throw new IllegalArgumentException("resolved fluid references an absent material ID");
                }
                referencedMaterials.add(materialId);
                fingerprint = mix(fingerprint, materialId);
            }
        }
        if (referencedMaterials.size() != materialIds.size()) {
            throw new IllegalArgumentException("resource generation contains an unreferenced material");
        }
        if (referencedTextures.size() != textureIds.size()) {
            throw new IllegalArgumentException("resource generation contains an unreferenced texture");
        }
        return fingerprint == 0L ? 1L : fingerprint;
    }

    private static Set<Long> uniqueTextureIds(TextureAsset[] textures) {
        Set<Long> ids = new HashSet<>(hashCapacity(textures.length));
        for (TextureAsset texture : textures) {
            if (!ids.add(texture.id())) {
                throw new IllegalArgumentException("resource generation contains a duplicate texture ID");
            }
        }
        return ids;
    }

    private static long requireTexture(
            Set<Long> textureIds,
            Set<Long> referencedTextures,
            long textureId,
            long fingerprint
    ) {
        if (textureId < 0L) return mix(fingerprint, -1L);
        if (!textureIds.contains(textureId)) {
            throw new IllegalArgumentException("material references an absent texture ID");
        }
        referencedTextures.add(textureId);
        return mix(fingerprint, textureId);
    }

    private static int hashCapacity(int entries) {
        return Math.max(16, Math.addExact(entries, entries / 2 + 1));
    }

    private static long mix(long hash, long value) {
        long mixed = value + 0x9e3779b97f4a7c15L;
        mixed ^= mixed >>> 30;
        mixed *= 0xbf58476d1ce4e5b9L;
        mixed ^= mixed >>> 27;
        mixed *= 0x94d049bb133111ebL;
        mixed ^= mixed >>> 31;
        return Long.rotateLeft(hash ^ mixed, 17) * 0x9e3779b97f4a7c15L;
    }
}
