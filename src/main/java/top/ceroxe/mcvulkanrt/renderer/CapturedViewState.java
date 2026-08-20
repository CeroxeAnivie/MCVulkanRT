package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;

/**
 * Immutable camera facts captured at the same render-thread boundary as the world draw stream.
 * The matrices are copied once from Minecraft's current camera; no later query can observe a
 * different tick, interpolation value, or fluid medium.
 */
public record CapturedViewState(double x, double y, double z, float xRotation, float yRotation,
        float fieldOfView, float depthFar, String medium, boolean detached,
        float[] viewRotation, float[] viewRotationProjection) {
    public CapturedViewState {
        requireFinite(x, "x");
        requireFinite(y, "y");
        requireFinite(z, "z");
        requireFinite(xRotation, "xRotation");
        requireFinite(yRotation, "yRotation");
        requireFinite(fieldOfView, "fieldOfView");
        requireFinite(depthFar, "depthFar");
        if (fieldOfView <= 0.0f || depthFar <= 0.0f) {
            throw new IllegalArgumentException("camera FOV and depthFar must be positive");
        }
        medium = Objects.requireNonNull(medium, "medium");
        if (medium.isBlank()) throw new IllegalArgumentException("camera medium must not be blank");
        viewRotation = copyMatrix(viewRotation, "viewRotation");
        viewRotationProjection = copyMatrix(viewRotationProjection, "viewRotationProjection");
    }

    /** Returns a defensive copy because a frame may outlive the Minecraft render callback. */
    @Override
    public float[] viewRotation() {
        return viewRotation.clone();
    }

    /** Returns a defensive copy because a frame may outlive the Minecraft render callback. */
    @Override
    public float[] viewRotationProjection() {
        return viewRotationProjection.clone();
    }

    public void copyViewRotationTo(float[] destination) {
        copyTo(viewRotation, destination, "viewRotation destination");
    }

    public void copyViewRotationProjectionTo(float[] destination) {
        copyTo(viewRotationProjection, destination, "viewRotationProjection destination");
    }

    private static float[] copyMatrix(float[] source, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != 16) throw new IllegalArgumentException(name + " must contain 16 values");
        for (float value : source) requireFinite(value, name);
        return source.clone();
    }

    private static void copyTo(float[] source, float[] destination, String name) {
        Objects.requireNonNull(destination, name);
        if (destination.length != 16) throw new IllegalArgumentException(name + " must contain 16 values");
        System.arraycopy(source, 0, destination, 0, 16);
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException(name + " must be finite");
    }

    private static void requireFinite(float value, String name) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException(name + " must be finite");
    }
}
