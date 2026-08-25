package top.ceroxe.mcvulkanrt.bridge;

import java.util.Objects;
import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.renderer.RtCaptureCoordinator;

/**
 * Receives the exact model-view argument from the LevelRenderer injection.
 *
 * <p>This relay deliberately lives outside a Mixin class. Mixin copies non-private methods into
 * the target class; keeping cross-Mixin coordination here prevents helper methods from becoming
 * accidental target members while preserving the exact matrix capture boundary.</p>
 */
public final class ModelViewCaptureRelay {
    private ModelViewCaptureRelay() {
    }

    public static void capture(Matrix4fc modelView) {
        Objects.requireNonNull(modelView, "modelView");
        float[] values = new float[16];
        modelView.get(values);
        RtCaptureCoordinator.get().publishCapturedModelViewMatrix(values);
    }
}
