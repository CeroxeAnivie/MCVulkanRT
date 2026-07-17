package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.IdentityHashMap;
import java.util.Objects;

/**
 * Owns detached camera snapshots for one vanilla submission frame.
 *
 * <p>Vanilla submits every entity in a level-render pass with the same camera render state.
 * Capturing that state once establishes a stable RT coordinate-space boundary without paying for
 * a position, matrix, and frustum-adjacent allocation for every submitted owner.</p>
 */
final class VanillaFrameCameraSnapshots {
    private final IdentityHashMap<CameraRenderState, Snapshot> snapshots = new IdentityHashMap<>();

    Snapshot snapshot(CameraRenderState source) {
        Objects.requireNonNull(source, "camera");
        Objects.requireNonNull(source.pos, "camera.pos");
        return snapshots.computeIfAbsent(source, Snapshot::new);
    }

    void clear() {
        snapshots.clear();
    }

    int count() {
        return snapshots.size();
    }

    /** A detached camera state that capture sessions treat as read-only. */
    static final class Snapshot {
        private final CameraRenderState camera;

        private Snapshot(CameraRenderState source) {
            Vec3 position = Objects.requireNonNull(source.pos, "camera.pos");
            CameraRenderState copy = new CameraRenderState();
            copy.pos = new Vec3(position.x, position.y, position.z);
            copy.viewRotationMatrix = new Matrix4f(source.viewRotationMatrix);
            camera = copy;
        }

        CameraRenderState camera() {
            return camera;
        }
    }
}
