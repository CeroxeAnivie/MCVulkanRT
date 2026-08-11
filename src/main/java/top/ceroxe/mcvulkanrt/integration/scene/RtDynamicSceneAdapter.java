package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;

/** Lossless, backend-neutral translation from the frozen Render IR into the G3 scene contract. */
final class RtDynamicSceneAdapter {
    private RtDynamicSceneAdapter() {
    }

    static RtDynamicSceneFrame adapt(
            RtRenderIr source,
            long publicationSequence,
            long dynamicSceneRevision,
            long textureRevision,
            long textureFingerprint
    ) {
        Objects.requireNonNull(source, "source");
        if (publicationSequence < 0L || dynamicSceneRevision < 0L || textureRevision <= 0L) {
            throw new IllegalArgumentException("dynamic source revisions are outside bounds");
        }

        List<RtDynamicInstance> instances = new ArrayList<>(source.sections().size());
        Map<Long, RtDynamicMaterial> materials = new LinkedHashMap<>();
        Map<Long, RtDynamicTexture> textures = new LinkedHashMap<>();
        for (RtRenderIrSection section : source.sections()) {
            instances.add(RtDynamicInstance.fromSection(section, section.geometryRevision()));
            RtMaterialBinding binding = section.material();
            RtDynamicMaterial material = new RtDynamicMaterial(
                    binding.materialId(), section.materialRevision(), binding.textureId(),
                    binding.blendMode(), binding.alphaCutoff(), 0xffff_ffff
            );
            RtDynamicMaterial previousMaterial = materials.putIfAbsent(material.materialId(), material);
            if (previousMaterial != null && !previousMaterial.equals(material)) {
                throw new IllegalArgumentException(
                        "material identity carries conflicting resolved bindings: " + material.materialId());
            }
            RtDynamicTexture texture = new RtDynamicTexture(
                    binding.textureId(), textureRevision,
                    mixTextureFingerprint(textureFingerprint, binding.textureId())
            );
            RtDynamicTexture previousTexture = textures.putIfAbsent(texture.textureId(), texture);
            if (previousTexture != null && !previousTexture.equals(texture)) {
                throw new IllegalArgumentException(
                        "texture identity carries conflicting source revisions: " + texture.textureId());
            }
        }
        return new RtDynamicSceneFrame(
                publicationSequence, dynamicSceneRevision, source.sceneRevision(), textureRevision,
                source.frameSequence(),
                instances, List.copyOf(materials.values()), List.copyOf(textures.values())
        );
    }

    private static long mixTextureFingerprint(long sourceFingerprint, long textureId) {
        long hash = sourceFingerprint ^ textureId;
        return hash * 0x1000_0000_01B3L;
    }
}
