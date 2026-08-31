package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Executable stage-1 gate: one owned triangle, one BLAS, one TLAS instance and one output. */
public final class G3Stage1SingleTriangleSelfTest {
    private G3Stage1SingleTriangleSelfTest() {
    }

    public static void main(String[] args) {
        ByteBuffer vertices = ByteBuffer.allocate(G3Stage1SingleTriangle.VERTEX_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(-0.75f).putFloat(-0.5f).putFloat(0.0f)
                .putFloat(0.75f).putFloat(-0.5f).putFloat(0.0f)
                .putFloat(0.0f).putFloat(0.75f).putFloat(0.0f)
                .flip();
        G3Stage1SingleTriangle.Input input = G3Stage1SingleTriangle.input(1L, 0x1234L, vertices, 640, 360);
        long immutableIdentity = input.contentIdentity();
        vertices.putFloat(0, 99.0f);
        require(input.contentIdentity() == immutableIdentity, "stage 1 retained a mutable caller buffer");
        G3Stage1SingleTriangle.Scene scene = G3Stage1SingleTriangle.project(input);
        require(scene.input().complete(), "stage 1 input was not complete");
        require(scene.blasCount() == 1, "stage 1 must create exactly one BLAS");
        require(scene.tlasInstanceCount() == 1, "stage 1 must create exactly one TLAS instance");
        require(scene.output().texture().usage().contains(top.ceroxe.rt.renderer.api.TextureUsage.STORAGE_READ_WRITE),
                "stage 1 output is not storage writable");
        require(scene.blasBuild().geometries().equals(java.util.List.of(scene.geometry())),
                "BLAS geometry is not sourced from the package projection");
        G3Stage1SingleTriangle.Scene same = G3Stage1SingleTriangle.project(input);
        require(scene.contentIdentity() == same.contentIdentity(), "stable geometry identity changed for same bytes");
        require(scene.vertices().id().equals(same.vertices().id()) && scene.blas().id().equals(same.blas().id()),
                "stable content identity did not produce stable API resource identities");

        ByteBuffer changed = ByteBuffer.allocate(G3Stage1SingleTriangle.VERTEX_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        changed.put(input.vertices().asReadOnlyBuffer()).flip();
        changed.putFloat(0, -0.5f);
        G3Stage1SingleTriangle.Input changedInput = G3Stage1SingleTriangle.input(
                2L, input.packageDigest(), changed, 640, 360);
        require(scene.contentIdentity() != G3Stage1SingleTriangle.project(changedInput).contentIdentity(),
                "geometry content change did not produce a new identity");
        require(!scene.vertices().id().equals(G3Stage1SingleTriangle.project(changedInput).vertices().id()),
                "content change reused the previous API vertex resource identity");

        expectFailure(() -> G3Stage1SingleTriangle.input(3L, 1L,
                ByteBuffer.allocate(4), 640, 360), "short package bytes were accepted");
        System.out.println("G3_STAGE1_SINGLE_TRIANGLE_OK blas=1 tlasInstances=1 output=RGBA8_STORAGE");
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (RuntimeException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
