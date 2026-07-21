package top.ceroxe.mcvulkanrt.renderer.host;

import top.ceroxe.mcvulkanrt.renderer.api.AffineTransform;
import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.MeshAsset;
import top.ceroxe.mcvulkanrt.renderer.api.SceneInstance;
import top.ceroxe.mcvulkanrt.renderer.api.SceneLight;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;

import java.util.List;

/** Verifies atomic referential integrity for the public persistent-scene contract. */
public final class PersistentSceneRegistrySelfTest {
    private PersistentSceneRegistrySelfTest() {
    }

    public static void main(String[] args) {
        PersistentSceneRegistry registry = new PersistentSceneRegistry();
        applyCompleteGeneration(registry);
        rejectPartialGenerationWithoutMutation(registry);
        rejectReferencedRemovalWithoutMutation(registry);
        removeCompleteDependencyChain(registry);
        resetAndReplaceGeneration(registry);
        System.out.println("PersistentSceneRegistrySelfTest passed");
    }

    private static void applyCompleteGeneration(PersistentSceneRegistry registry) {
        PersistentSceneRegistry.ApplyResult result = registry.apply(new SceneTransaction(
                0L,
                false,
                new SceneTransaction.Upserts(
                        List.of(texture(1L)),
                        List.of(material(2L, 1L)),
                        List.of(mesh(3L, 2L)),
                        List.of(instance(4L, 3L)),
                        List.of(light(5L))
                ),
                SceneTransaction.Removals.empty()
        ));
        require(result.revision() == 0L, "initial revision changed");
        require(result.textures() == 1 && result.materials() == 1 && result.meshes() == 1
                && result.instances() == 1 && result.lights() == 1, "complete generation was not retained");
    }

    private static void rejectPartialGenerationWithoutMutation(PersistentSceneRegistry registry) {
        expect(IllegalArgumentException.class, () -> registry.apply(new SceneTransaction(
                1L,
                false,
                new SceneTransaction.Upserts(
                        List.of(), List.of(), List.of(mesh(30L, 999L)), List.of(), List.of()
                ),
                SceneTransaction.Removals.empty()
        )));
        PersistentSceneRegistry.Snapshot snapshot = registry.snapshot();
        require(snapshot.revision() == 0L, "failed transaction advanced scene revision");
        require(snapshot.meshes().size() == 1, "failed transaction partially mutated mesh authority");
    }

    private static void rejectReferencedRemovalWithoutMutation(PersistentSceneRegistry registry) {
        expect(IllegalArgumentException.class, () -> registry.apply(new SceneTransaction(
                1L,
                false,
                SceneTransaction.Upserts.empty(),
                new SceneTransaction.Removals(
                        new long[0], new long[0], new long[]{3L}, new long[0], new long[0]
                )
        )));
        require(registry.snapshot().instances().size() == 1, "rejected mesh removal changed instances");
        require(registry.snapshot().meshes().size() == 1, "rejected mesh removal changed meshes");
    }

    private static void removeCompleteDependencyChain(PersistentSceneRegistry registry) {
        PersistentSceneRegistry.ApplyResult result = registry.apply(new SceneTransaction(
                1L,
                false,
                SceneTransaction.Upserts.empty(),
                new SceneTransaction.Removals(
                        new long[]{1L}, new long[]{2L}, new long[]{3L}, new long[]{4L}, new long[]{5L}
                )
        ));
        require(result.textures() == 0 && result.materials() == 0 && result.meshes() == 0
                && result.instances() == 0 && result.lights() == 0, "dependency chain removal was incomplete");
    }

    private static void resetAndReplaceGeneration(PersistentSceneRegistry registry) {
        registry.apply(new SceneTransaction(
                2L,
                true,
                new SceneTransaction.Upserts(
                        List.of(), List.of(material(12L, -1L)), List.of(mesh(13L, 12L)),
                        List.of(instance(14L, 13L)), List.of()
                ),
                SceneTransaction.Removals.empty()
        ));
        PersistentSceneRegistry.Snapshot snapshot = registry.snapshot();
        require(snapshot.revision() == 2L, "reset replacement revision changed");
        require(snapshot.textures().isEmpty() && snapshot.materials().size() == 1
                && snapshot.meshes().size() == 1 && snapshot.instances().size() == 1,
                "reset replacement retained stale generation");
        expect(IllegalArgumentException.class, () -> registry.apply(SceneTransaction.empty(2L)));
    }

    private static TextureAsset texture(long id) {
        return new TextureAsset(
                id, 1, 1, TextureAsset.ColorSpace.SRGB,
                TextureAsset.AddressMode.REPEAT, TextureAsset.AddressMode.REPEAT,
                TextureAsset.Filter.NEAREST, new byte[]{-1, -1, -1, -1}
        );
    }

    private static MaterialAsset material(long id, long textureId) {
        return new MaterialAsset(
                id, MaterialAsset.BlendMode.OPAQUE, 0xffffffff,
                textureId, -1L, -1L, -1L, 0x000000ff,
                0.0F, 0.5F, 1.0F, 0.0F, 0.0F, 1.5F, false
        );
    }

    private static MeshAsset mesh(long id, long materialId) {
        return new MeshAsset(
                id,
                new float[]{0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F},
                new float[0], new float[0], new float[0], new int[0],
                new int[]{0, 1, 2}, new long[]{materialId}
        );
    }

    private static SceneInstance instance(long id, long meshId) {
        return new SceneInstance(id, meshId, AffineTransform.identity(), SceneInstance.Mobility.STATIC, 0xff, true);
    }

    private static SceneLight light(long id) {
        return new SceneLight(
                id, SceneLight.Type.POINT,
                0.0D, 1.0D, 0.0D,
                0.0F, -1.0F, 0.0F,
                1.0F, 1.0F, 1.0F, 10.0F, 8.0F,
                1.0F, -1.0F, true
        );
    }

    private static <T extends Throwable> T expect(Class<T> type, ThrowingRunnable action) {
        try {
            action.run();
        } catch (Throwable failure) {
            if (type.isInstance(failure)) {
                return type.cast(failure);
            }
            throw new AssertionError("expected " + type.getName() + " but caught " + failure, failure);
        }
        throw new AssertionError("expected " + type.getName() + " but no exception was thrown");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Throwable;
    }
}
