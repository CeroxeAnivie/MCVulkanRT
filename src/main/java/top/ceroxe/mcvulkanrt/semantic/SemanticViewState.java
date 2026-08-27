package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;

/**
 * Frame-space facts.  The view matrix is kept complete; a rotation-only value
 * is never substituted for it.  Arrays are copied at this tiny boundary so a
 * mutable JOML object cannot leak into a sealed package.
 */
public record SemanticViewState(MatrixLayout layout, float[] viewMatrix, float[] projectionMatrix,
        float[] viewProjectionMatrix, DepthConvention depthConvention, FramebufferOrigin framebufferOrigin,
        double cameraX, double cameraY, double cameraZ, float xRot, float yRot, float depthFar) {
    public SemanticViewState(MatrixLayout layout, float[] viewMatrix, float[] projectionMatrix) {
        this(layout, viewMatrix, projectionMatrix, multiply(projectionMatrix, viewMatrix),
                DepthConvention.OPENGL_NEGATIVE_ONE_TO_ONE, FramebufferOrigin.BOTTOM_LEFT,
                0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f);
    }

    public SemanticViewState(MatrixLayout layout, float[] viewMatrix, float[] projectionMatrix,
            double cameraX, double cameraY, double cameraZ, float xRot, float yRot, float depthFar) {
        this(layout, viewMatrix, projectionMatrix, multiply(projectionMatrix, viewMatrix),
                DepthConvention.OPENGL_NEGATIVE_ONE_TO_ONE, FramebufferOrigin.BOTTOM_LEFT,
                cameraX, cameraY, cameraZ, xRot, yRot, depthFar);
    }

    public SemanticViewState {
        if (layout == null || viewMatrix == null || viewMatrix.length != 16
                || projectionMatrix == null || projectionMatrix.length != 16
                || viewProjectionMatrix == null || viewProjectionMatrix.length != 16
                || depthConvention == null || framebufferOrigin == null) {
            throw new IllegalArgumentException("semantic matrices must contain sixteen values");
        }
        viewMatrix = viewMatrix.clone();
        projectionMatrix = projectionMatrix.clone();
        viewProjectionMatrix = viewProjectionMatrix.clone();
    }

    @Override
    public float[] viewMatrix() {
        return viewMatrix.clone();
    }

    @Override
    public float[] projectionMatrix() {
        return projectionMatrix.clone();
    }

    @Override
    public float[] viewProjectionMatrix() {
        return viewProjectionMatrix.clone();
    }

    public boolean complete() {
        for (float value : viewMatrix) if (!Float.isFinite(value)) return false;
        for (float value : projectionMatrix) if (!Float.isFinite(value)) return false;
        for (float value : viewProjectionMatrix) if (!Float.isFinite(value)) return false;
        return Float.isFinite((float)cameraX) && Float.isFinite((float)cameraY)
                && Float.isFinite((float)cameraZ) && Float.isFinite(xRot)
                && Float.isFinite(yRot) && Float.isFinite(depthFar) && depthFar > 0.0f;
    }

    public long stableHash() {
        long value = layout.ordinal();
        for (float entry : viewMatrix) value = mix(value ^ Float.floatToRawIntBits(entry));
        if (projectionMatrix != null) for (float entry : projectionMatrix) value = mix(value ^ Float.floatToRawIntBits(entry));
        for (float entry : viewProjectionMatrix) value = mix(value ^ Float.floatToRawIntBits(entry));
        value = mix(value ^ depthConvention.ordinal());
        value = mix(value ^ framebufferOrigin.ordinal());
        value = mix(value ^ Double.doubleToRawLongBits(cameraX));
        value = mix(value ^ Double.doubleToRawLongBits(cameraY));
        value = mix(value ^ Double.doubleToRawLongBits(cameraZ));
        value = mix(value ^ Float.floatToRawIntBits(xRot));
        value = mix(value ^ Float.floatToRawIntBits(yRot));
        value = mix(value ^ Float.floatToRawIntBits(depthFar));
        return value;
    }

    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        return value ^ value >>> 31;
    }

    private static float[] multiply(float[] left, float[] right) {
        if (left == null || right == null || left.length != 16 || right.length != 16) return null;
        float[] result = new float[16];
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                float value = 0.0f;
                for (int k = 0; k < 4; k++) value += left[k * 4 + row] * right[column * 4 + k];
                result[column * 4 + row] = value;
            }
        }
        return result;
    }
}
