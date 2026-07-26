package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import top.ceroxe.rt.renderer.api.CameraState;

import java.util.Objects;
import java.util.Optional;

/** Converts one fully extracted Minecraft camera snapshot into the RTAPI basis contract. */
final class MinecraftCameraAdapter {
    private static final float PERSPECTIVE_EPSILON = 1.0e-4F;

    private MinecraftCameraAdapter() {
    }

    static Optional<CameraState> adapt(CameraRenderState camera) {
        Objects.requireNonNull(camera, "camera");
        if (!camera.initialized) {
            return Optional.empty();
        }

        Matrix4fc projection = camera.projectionMatrix;
        float scaleX = Math.abs(projection.m00());
        float scaleY = Math.abs(projection.m11());
        boolean perspective = Math.abs(projection.m23()) > PERSPECTIVE_EPSILON
                && Math.abs(projection.m33()) <= PERSPECTIVE_EPSILON;
        if (!perspective
                || !Float.isFinite(scaleX)
                || !Float.isFinite(scaleY)
                || scaleX <= PERSPECTIVE_EPSILON
                || scaleY <= PERSPECTIVE_EPSILON) {
            return Optional.empty();
        }

        float tanHalfFovX = 1.0F / scaleX;
        float tanHalfFovY = 1.0F / scaleY;
        Vector3f forward = new Vector3f(0.0F, 0.0F, -1.0F).rotate(camera.orientation);
        Vector3f right = new Vector3f(1.0F, 0.0F, 0.0F).rotate(camera.orientation);
        Vector3f up = new Vector3f(0.0F, 1.0F, 0.0F).rotate(camera.orientation);

        return Optional.of(CameraState.explicitBasis(camera.pos.x, camera.pos.y, camera.pos.z)
                .forward(forward.x, forward.y, forward.z)
                .right(right.x, right.y, right.z)
                .up(up.x, up.y, up.z)
                .projectionTangents(tanHalfFovX, tanHalfFovY)
                .build());
    }
}
