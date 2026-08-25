package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;

/** Canonical, provider-independent encodings for captured frame-global facts. */
public final class RendererApiRtFramePayloads {
    /** Position, rotations, four matrices, environment, conventions, viewport and bounded names. */
    public static final int CAMERA_STATE_V3_BYTES = 512;

    private RendererApiRtFramePayloads() {
    }

    /**
     * Encodes the exact captured camera record without converting it to a Minecraft object
     * category. The fixed-size medium field is bounded so a malformed or unbounded label cannot
     * allocate on the render path.
     */
    public static ByteBuffer cameraStateV3(SemanticViewState view) {
        Objects.requireNonNull(view, "view");
        byte[] medium = view.medium().getBytes(StandardCharsets.UTF_8);
        byte[] fogType = view.environment().fogType().getBytes(StandardCharsets.UTF_8);
        if (medium.length > 32) throw new IllegalArgumentException("captured frame medium exceeds 32 UTF-8 bytes");
        if (fogType.length > 32) throw new IllegalArgumentException("captured fog type exceeds 32 UTF-8 bytes");
        ByteBuffer bytes = ByteBuffer.allocateDirect(CAMERA_STATE_V3_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putDouble(view.x()).putDouble(view.y()).putDouble(view.z());
        bytes.putFloat(view.xRotation()).putFloat(view.yRotation())
                .putFloat(view.fieldOfView()).putFloat(view.depthFar());
        float[] matrix = new float[16];
        view.copyViewMatrixTo(matrix);
        for (float value : matrix) bytes.putFloat(value);
        view.copyViewRotationTo(matrix);
        for (float value : matrix) bytes.putFloat(value);
        view.copyViewRotationProjectionTo(matrix);
        for (float value : matrix) bytes.putFloat(value);
        view.copyProjectionMatrixTo(matrix);
        for (float value : matrix) bytes.putFloat(value);
        bytes.putInt(view.matrixLayout().ordinal()).putInt(view.depthConvention().ordinal())
                .putInt(view.framebufferOrigin().ordinal());
        SemanticViewState.Viewport viewport = view.viewport();
        bytes.putInt(viewport.x()).putInt(viewport.y()).putInt(viewport.width()).putInt(viewport.height());
        bytes.putDouble(viewport.minDepth()).putDouble(viewport.maxDepth());
        bytes.putInt(medium.length).put(medium);
        while (bytes.position() < 380) bytes.put((byte)0);
        bytes.putInt(view.detached() ? 1 : 0);
        SemanticEnvironmentState environment = view.environment();
        bytes.putInt(fogType.length).put(fogType);
        bytes.putFloat(environment.fogRed()).putFloat(environment.fogGreen())
                .putFloat(environment.fogBlue()).putFloat(environment.fogAlpha());
        bytes.putFloat(environment.environmentalStart()).putFloat(environment.environmentalEnd())
                .putFloat(environment.renderDistanceStart()).putFloat(environment.renderDistanceEnd())
                .putFloat(environment.skyEnd()).putFloat(environment.cloudEnd());
        while (bytes.position() < CAMERA_STATE_V3_BYTES) bytes.put((byte)0);
        bytes.flip();
        return bytes;
    }
}
