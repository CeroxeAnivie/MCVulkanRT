package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/** Immutable camera and projection facts captured with one semantic frame. */
public record SemanticViewState(double x, double y, double z, float xRotation, float yRotation,
        float fieldOfView, float depthFar, String medium, boolean detached,
        float[] viewMatrix, MatrixLayout matrixLayout, float[] viewRotation,
        float[] viewRotationProjection, float[] projectionMatrix,
        DepthConvention depthConvention, FramebufferOrigin framebufferOrigin, Viewport viewport,
        SemanticEnvironmentState environment) {
    public SemanticViewState {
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
        viewMatrix = copyMatrix(viewMatrix, "viewMatrix");
        matrixLayout = Objects.requireNonNull(matrixLayout, "matrixLayout");
        viewRotation = copyMatrix(viewRotation, "viewRotation");
        viewRotationProjection = copyMatrix(viewRotationProjection, "viewRotationProjection");
        projectionMatrix = copyMatrix(projectionMatrix, "projectionMatrix");
        depthConvention = Objects.requireNonNull(depthConvention, "depthConvention");
        framebufferOrigin = Objects.requireNonNull(framebufferOrigin, "framebufferOrigin");
        viewport = Objects.requireNonNull(viewport, "viewport");
        environment = Objects.requireNonNull(environment, "environment");
    }

    @Override public float[] viewMatrix() { return viewMatrix.clone(); }
    @Override public float[] viewRotation() { return viewRotation.clone(); }
    @Override public float[] viewRotationProjection() { return viewRotationProjection.clone(); }
    @Override public float[] projectionMatrix() { return projectionMatrix.clone(); }

    public void copyViewMatrixTo(float[] destination) {
        copyTo(viewMatrix, destination, "viewMatrix destination");
    }

    public void copyViewRotationTo(float[] destination) {
        copyTo(viewRotation, destination, "viewRotation destination");
    }

    public void copyViewRotationProjectionTo(float[] destination) {
        copyTo(viewRotationProjection, destination, "viewRotationProjection destination");
    }

    public void copyProjectionMatrixTo(float[] destination) {
        copyTo(projectionMatrix, destination, "projectionMatrix destination");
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

    /** Source depth range captured at the OpenGL semantic boundary. */
    public enum DepthConvention {
        NEGATIVE_ONE_TO_ONE,
        ZERO_TO_ONE
    }

    /** Source framebuffer coordinate origin captured at the OpenGL semantic boundary. */
    public enum FramebufferOrigin {
        LOWER_LEFT,
        UPPER_LEFT
    }

    /** Matrix storage convention of every matrix in this frame payload. */
    public enum MatrixLayout {
        COLUMN_MAJOR,
        ROW_MAJOR
    }

    /** Frame-level viewport fact used to bind camera and attachment coordinates. */
    public record Viewport(int x, int y, int width, int height, double minDepth, double maxDepth) {
        public Viewport {
            if (x < 0 || y < 0 || width <= 0 || height <= 0 || !Double.isFinite(minDepth)
                    || !Double.isFinite(maxDepth) || minDepth < 0.0 || maxDepth > 1.0
                    || minDepth > maxDepth) {
                throw new IllegalArgumentException("Invalid semantic frame viewport");
            }
        }
    }
}
