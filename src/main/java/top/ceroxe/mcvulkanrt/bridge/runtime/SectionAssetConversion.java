package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.AffineTransform;
import top.ceroxe.mcvulkanrt.renderer.api.MeshAsset;
import top.ceroxe.mcvulkanrt.renderer.api.SceneInstance;

import java.util.Objects;

/** Converts complete section facts into renderer-api assets without leaking Minecraft types. */
public final class SectionAssetConversion {
    private SectionAssetConversion() {
    }

    public static MeshAsset mesh(CompiledSectionFacts facts, long meshId) {
        CompiledSectionFacts checked = Objects.requireNonNull(facts, "facts");
        if (!checked.hasGeometry()) {
            throw new IllegalArgumentException("empty section has removal semantics, not a mesh asset");
        }
        if (meshId < 0L) {
            throw new IllegalArgumentException("meshId must not be negative");
        }
        return new MeshAsset(
                meshId,
                checked.positions(),
                new float[0],
                new float[0],
                new float[0],
                new int[0],
                checked.indices(),
                checked.triangleMaterialIds()
        );
    }

    public static SceneInstance instance(CompiledSectionFacts facts, long instanceId, long meshId) {
        Objects.requireNonNull(facts, "facts");
        if (!facts.hasGeometry()) {
            throw new IllegalArgumentException("empty section has removal semantics, not an instance");
        }
        if (instanceId < 0L || meshId < 0L) {
            throw new IllegalArgumentException("asset ids must not be negative");
        }
        float worldX = sectionOrigin(facts.sectionX(), "sectionX");
        float worldY = sectionOrigin(facts.sectionY(), "sectionY");
        float worldZ = sectionOrigin(facts.sectionZ(), "sectionZ");
        return new SceneInstance(
                instanceId,
                meshId,
                new AffineTransform(new float[]{
                        1.0F, 0.0F, 0.0F, worldX,
                        0.0F, 1.0F, 0.0F, worldY,
                        0.0F, 0.0F, 1.0F, worldZ
                }),
                SceneInstance.Mobility.STATIC,
                0xff,
                true
        );
    }

    private static float sectionOrigin(int sectionCoordinate, String name) {
        float value = (float) Math.multiplyExact((long) sectionCoordinate, 16L);
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " cannot be represented by the renderer transform");
        }
        return value;
    }
}
