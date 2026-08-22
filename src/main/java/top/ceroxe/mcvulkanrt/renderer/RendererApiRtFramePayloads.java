package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;

/** Canonical, provider-independent encodings for captured frame-global facts. */
public final class RendererApiRtFramePayloads {
    /** Position, rotations, projection/view matrices, medium bytes, and detached state. */
    public static final int CAMERA_STATE_V1_BYTES = 208;

    private RendererApiRtFramePayloads() {
    }

    /**
     * Encodes the exact captured camera record without converting it to a Minecraft object
     * category. The fixed-size medium field is bounded so a malformed or unbounded label cannot
     * allocate on the render path.
     */
    public static ByteBuffer cameraStateV1(SemanticViewState view) {
        Objects.requireNonNull(view, "view");
        byte[] medium = view.medium().getBytes(StandardCharsets.UTF_8);
        if (medium.length > 32) throw new IllegalArgumentException("captured frame medium exceeds 32 UTF-8 bytes");
        ByteBuffer bytes = ByteBuffer.allocateDirect(CAMERA_STATE_V1_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putDouble(view.x()).putDouble(view.y()).putDouble(view.z());
        bytes.putFloat(view.xRotation()).putFloat(view.yRotation())
                .putFloat(view.fieldOfView()).putFloat(view.depthFar());
        float[] matrix = new float[16];
        view.copyViewRotationTo(matrix);
        for (float value : matrix) bytes.putFloat(value);
        view.copyViewRotationProjectionTo(matrix);
        for (float value : matrix) bytes.putFloat(value);
        bytes.putInt(medium.length).put(medium);
        while (bytes.position() < CAMERA_STATE_V1_BYTES - 4) bytes.put((byte)0);
        bytes.putInt(view.detached() ? 1 : 0).flip();
        return bytes;
    }
}
