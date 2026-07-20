package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Quaternionfc;
import org.joml.Vector3f;
import top.ceroxe.mcvulkanrt.renderer.FastInverseSqrt;

/** Immutable, normalized camera basis translated from Minecraft's orientation convention. */
record MinecraftCameraBasis(Vector3f forward, Vector3f right, Vector3f up) {
    private static final Vector3f MC_FORWARD = new Vector3f(0.0F, 0.0F, -1.0F);
    private static final Vector3f MC_LEFT = new Vector3f(-1.0F, 0.0F, 0.0F);
    private static final Vector3f MC_UP = new Vector3f(0.0F, 1.0F, 0.0F);

    MinecraftCameraBasis {
        if (forward == null || right == null || up == null) {
            throw new IllegalArgumentException("camera basis requires all axes");
        }
    }

    static MinecraftCameraBasis fromOrientation(Quaternionfc orientation) {
        if (orientation == null) return null;
        Vector3f forward = new Vector3f(MC_FORWARD).rotate(orientation);
        Vector3f right = new Vector3f(MC_LEFT).rotate(orientation).negate();
        Vector3f up = new Vector3f(MC_UP).rotate(orientation);
        if (!normalize(forward) || !normalize(right) || !normalize(up)) return null;
        return new MinecraftCameraBasis(forward, right, up);
    }

    private static boolean normalize(Vector3f vector) {
        float lengthSquared = vector.lengthSquared();
        if (!Float.isFinite(lengthSquared) || lengthSquared < 1.0e-12F) return false;
        vector.mul(FastInverseSqrt.inverseSqrt(lengthSquared));
        return Float.isFinite(vector.x()) && Float.isFinite(vector.y()) && Float.isFinite(vector.z());
    }
}
