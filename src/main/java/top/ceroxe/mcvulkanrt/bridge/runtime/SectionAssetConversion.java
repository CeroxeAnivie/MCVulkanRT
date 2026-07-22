package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.AffineTransform;
import top.ceroxe.mcvulkanrt.renderer.api.MeshAsset;
import top.ceroxe.mcvulkanrt.renderer.api.SceneInstance;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;

import java.util.List;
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
                checked.normals(),
                checked.tangents(),
                checked.textureCoordinates(),
                checked.lightmapCoordinates(),
                checked.vertexColorsRgba8(),
                checked.indices(),
                checked.triangleMaterialIds()
        );
    }

    public static SceneInstance instance(CompiledSectionFacts facts, long instanceId, long meshId) {
        return instance(facts, instanceId, meshId, 1.0F);
    }

    public static SceneInstance instance(
            CompiledSectionFacts facts,
            long instanceId,
            long meshId,
            float surfaceVisibility
    ) {
        Objects.requireNonNull(facts, "facts");
        if (!facts.hasGeometry()) {
            throw new IllegalArgumentException("empty section has removal semantics, not an instance");
        }
        if (instanceId < 0L || meshId < 0L) {
            throw new IllegalArgumentException("asset ids must not be negative");
        }
        return instance(
                facts.sectionX(), facts.sectionY(), facts.sectionZ(),
                instanceId, meshId, surfaceVisibility
        );
    }

    public static SceneInstance instance(CompiledSectionTracker.VisibilityUpdate update) {
        CompiledSectionTracker.VisibilityUpdate checked = Objects.requireNonNull(update, "update");
        return instance(
                checked.coordinate().x(), checked.coordinate().y(), checked.coordinate().z(),
                checked.instanceId(), checked.meshId(), checked.surfaceVisibility()
        );
    }

    private static SceneInstance instance(
            int sectionX,
            int sectionY,
            int sectionZ,
            long instanceId,
            long meshId,
            float surfaceVisibility
    ) {
        float worldX = sectionOrigin(sectionX, "sectionX");
        float worldY = sectionOrigin(sectionY, "sectionY");
        float worldZ = sectionOrigin(sectionZ, "sectionZ");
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
                true,
                surfaceVisibility
        );
    }

    /** Builds the one atomic scene mutation represented by a generation-checked completion. */
    public static SceneDelta delta(CompiledSectionTracker.Admission admission) {
        CompiledSectionTracker.Admission checked = Objects.requireNonNull(admission, "admission");
        return switch (checked.outcome()) {
            case STALE -> SceneDelta.empty();
            case UPSERT -> new SceneDelta(
                    false,
                    new SceneTransaction.Upserts(
                            checked.facts().textures(),
                            checked.facts().materials(),
                            List.of(mesh(checked.facts(), checked.meshId())),
                            List.of(instance(
                                    checked.facts(), checked.instanceId(), checked.meshId(),
                                    checked.surfaceVisibility()
                            )),
                            List.of()
                    ),
                    SceneTransaction.Removals.empty()
            );
            case REMOVE -> new SceneDelta(
                    false,
                    SceneTransaction.Upserts.empty(),
                    new SceneTransaction.Removals(
                            new long[0],
                            new long[0],
                            new long[]{checked.meshId()},
                            new long[]{checked.instanceId()},
                            new long[0]
                    )
            );
        };
    }

    public static SceneDelta retirements(List<CompiledSectionTracker.Retirement> retirements) {
        List<CompiledSectionTracker.Retirement> checked = List.copyOf(
                Objects.requireNonNull(retirements, "retirements")
        );
        long[] meshIds = new long[checked.size()];
        long[] instanceIds = new long[checked.size()];
        for (int index = 0; index < checked.size(); index++) {
            CompiledSectionTracker.Retirement retirement = Objects.requireNonNull(
                    checked.get(index), "retirement"
            );
            meshIds[index] = retirement.meshId();
            instanceIds[index] = retirement.instanceId();
        }
        return new SceneDelta(
                false,
                SceneTransaction.Upserts.empty(),
                new SceneTransaction.Removals(
                        new long[0], new long[0], meshIds, instanceIds, new long[0]
                )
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
