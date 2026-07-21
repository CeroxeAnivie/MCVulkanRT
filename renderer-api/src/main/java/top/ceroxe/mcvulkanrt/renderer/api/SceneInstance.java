package top.ceroxe.mcvulkanrt.renderer.api;

/** Persistent scene instance referencing an immutable mesh asset generation. */
public record SceneInstance(
        long id,
        long meshAssetId,
        AffineTransform transform,
        Mobility mobility,
        int visibilityMask,
        boolean castsShadow
) {
    public SceneInstance {
        MaterialAsset.requireId(id, "id");
        MaterialAsset.requireId(meshAssetId, "meshAssetId");
        transform = java.util.Objects.requireNonNull(transform, "transform");
        mobility = java.util.Objects.requireNonNull(mobility, "mobility");
        if ((visibilityMask & ~0xff) != 0 || visibilityMask == 0) {
            throw new IllegalArgumentException("visibilityMask must contain a non-zero Vulkan 8-bit mask");
        }
    }

    public enum Mobility {
        STATIC,
        DYNAMIC
    }
}
