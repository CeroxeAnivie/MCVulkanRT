package top.ceroxe.mcvulkanrt.integration.api;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.LongBuffer;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedSceneSnapshot;
import top.ceroxe.rt.renderer.api.MaterialAsset;

/** Identity and dependency audit for one self-contained final-geometry snapshot. */
final class RtPreparedAssetIds {
    private final LongOpenHashSet textureUpserts = new LongOpenHashSet();
    private final LongOpenHashSet materialUpserts = new LongOpenHashSet();
    private final LongOpenHashSet meshUpserts = new LongOpenHashSet();
    private final LongOpenHashSet instanceUpserts = new LongOpenHashSet();
    private RtPreparedAssetIds() {
    }

    static RtPreparedAssetIds collect(RtPreparedSceneSnapshot snapshot, long terrainTextureId) {
        RtPreparedAssetIds ids = new RtPreparedAssetIds();
        ids.add(snapshot);
        if (ids.textureUpserts.contains(terrainTextureId)) {
            throw new IllegalArgumentException(
                    "prepared texture collides with the shared terrain atlas"
            );
        }
        ids.validateClosure(snapshot, terrainTextureId);
        return ids;
    }

    private void add(RtPreparedSceneSnapshot snapshot) {
        if (snapshot == null) return;
        for (int index = 0; index < snapshot.textureCount(); index++) {
            addId(textureUpserts, snapshot.texture(index).id(), "texture");
        }
        for (int index = 0; index < snapshot.materialCount(); index++) {
            addId(materialUpserts, snapshot.material(index).id(), "material");
        }
        for (int index = 0; index < snapshot.meshCount(); index++) {
            addId(meshUpserts, snapshot.mesh(index).id(), "mesh");
        }
        for (int index = 0; index < snapshot.instanceCount(); index++) {
            addId(instanceUpserts, snapshot.instance(index).id(), "instance");
        }
    }

    private void validateClosure(RtPreparedSceneSnapshot snapshot, long terrainTextureId) {
        if (snapshot == null) return;
        for (int index = 0; index < snapshot.materialCount(); index++) {
            MaterialAsset material = snapshot.material(index);
            requireTexture(material.baseColorTextureId(), terrainTextureId, material.id());
            requireTexture(material.normalTextureId(), terrainTextureId, material.id());
            requireTexture(material.metallicRoughnessTextureId(), terrainTextureId, material.id());
            requireTexture(material.emissiveTextureId(), terrainTextureId, material.id());
        }
        for (int index = 0; index < snapshot.meshCount(); index++) {
            var mesh = snapshot.mesh(index);
            LongBuffer materialIds = mesh.triangleMaterialIds();
            while (materialIds.hasRemaining()) {
                long materialId = materialIds.get();
                if (!materialUpserts.contains(materialId)) {
                    throw new IllegalArgumentException(
                            "prepared mesh " + mesh.id()
                                    + " references missing material " + materialId
                    );
                }
            }
        }
        for (int index = 0; index < snapshot.instanceCount(); index++) {
            var instance = snapshot.instance(index);
            if (!meshUpserts.contains(instance.meshAssetId())) {
                throw new IllegalArgumentException(
                        "prepared instance " + instance.id()
                                + " references missing mesh " + instance.meshAssetId()
                );
            }
        }
    }

    private void requireTexture(long textureId, long terrainTextureId, long materialId) {
        if (textureId < 0L || textureId == terrainTextureId) return;
        if (!textureUpserts.contains(textureId)) {
            throw new IllegalArgumentException(
                    "prepared material " + materialId
                            + " references missing texture " + textureId
            );
        }
    }

    private static void addId(LongOpenHashSet destination, long id, String kind) {
        if (id <= 0L || !destination.add(id)) {
            throw new IllegalArgumentException(
                    "duplicate or invalid prepared " + kind + " id=" + id
            );
        }
    }
}
