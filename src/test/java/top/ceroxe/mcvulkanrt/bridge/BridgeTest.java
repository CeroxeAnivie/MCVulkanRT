package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BridgeTest {
    @Test void rowCopyRespectsInputPositionAndPreservesRgba() {
        ByteBuffer source = ByteBuffer.wrap(new byte[]{99, 1, 2, 3, 4, 5, 6, 7, 8, 88});
        source.position(1).limit(9);
        ByteBuffer destination = ByteBuffer.allocate(8);
        CpuPresenter.copyFlipped(source, destination, 1, 2);
        assertArrayEquals(new byte[]{5, 6, 7, 8, 1, 2, 3, 4}, destination.array());
        assertEquals(1, source.position());
    }
    @Test void effectiveEyeRebasePreservesWorldToClipIncludingBobAndLargeCoordinates() {
        // Reverse depth perspective with translation and roll folded into the projection.
        Matrix4f p = new Matrix4f().setPerspective((float)Math.toRadians(70), 1.7f, 1200f, .05f, true)
                .rotateZ(.08f).translate(.01f, -.025f, 0);
        Matrix4f rotation = new Matrix4f().rotationY(.7f).rotateX(.2f);
        double x = 30_000_000.125, y = 73.75, z = -29_999_999.875;
        CameraFrame frame = CameraFrame.create(4, 1700, 1000, p, rotation, x, y, z);
        Matrix4d camera = fromRows(frame.cameraToWorld());
        Matrix4d forward = fromRows(frame.projection());
        for (var point : new Vector4d[]{new Vector4d(1, 2, -10, 1), new Vector4d(-3, -1, -100, 1)}) {
            Vector4d world = new Matrix4d().translation(x, y, z).mul(new Matrix4d(rotation).invert()).transform(new Vector4d(point));
            Vector4d expected = new Matrix4d(p).transform(new Vector4d(point));
            expected.z = expected.w - expected.z;
            Vector4d actual = forward.transform(new Matrix4d(camera).invert().transform(world));
            for (int i = 0; i < 4; i++) assertEquals(expected.get(i), actual.get(i), 2e-7);
        }
        double[] copy = frame.cameraToWorld(); copy[3] = 0;
        assertNotEquals(0, frame.cameraToWorld()[3]);
    }
    private static Matrix4d fromRows(double[] v) {
        Matrix4d m = new Matrix4d();
        for (int r = 0; r < 4; r++) for (int c = 0; c < 4; c++) m.set(c, r, v[r * 4 + c]);
        return m;
    }
}
