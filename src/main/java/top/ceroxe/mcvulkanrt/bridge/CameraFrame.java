package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Matrix4fc;
import org.joml.Vector4d;

/** Row-major, forward zero-to-one depth, double precision world translation. */
public final class CameraFrame {
    public final long sequence;
    public final int width, height;
    private final double[] cameraToWorld, projection;

    private CameraFrame(long sequence, int width, int height, Matrix4dc camera, Matrix4dc projection) {
        this.sequence = sequence; this.width = width; this.height = height;
        this.cameraToWorld = rowMajor(camera); this.projection = rowMajor(projection);
    }

    public static CameraFrame create(long sequence, int width, int height, Matrix4fc inputProjection,
            Matrix4fc rotation, double x, double y, double z) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Empty viewport");
        Matrix4d p = new Matrix4d(inputProjection);
        Matrix4d inverse = new Matrix4d(p).invert();
        Vector4d eye = inverse.transform(new Vector4d(0, 0, 1, 0));
        if (!Double.isFinite(eye.w) || Math.abs(eye.w) < 1e-12) throw new IllegalArgumentException("Non-perspective projection");
        eye.div(eye.w);
        Matrix4d camera = new Matrix4d().translation(x, y, z).mul(new Matrix4d(rotation).invert()).translate(eye.x, eye.y, eye.z);
        p.translate(eye.x, eye.y, eye.z);
        // Minecraft 26.2 uses reverse Z, [0,1]. Convert z'=w-z.
        for (int column = 0; column < 4; column++) p.set(column, 2, p.get(column, 3) - p.get(column, 2));
        for (double v : rowMajor(camera)) if (!Double.isFinite(v)) throw new IllegalArgumentException("Invalid camera");
        for (double v : rowMajor(p)) if (!Double.isFinite(v)) throw new IllegalArgumentException("Invalid projection");
        return new CameraFrame(sequence, width, height, camera, p);
    }

    public double[] cameraToWorld() { return cameraToWorld.clone(); }
    /** Transforms world-space directions without adding the camera translation. */
    Matrix4d worldToViewRotation(Matrix4d target) {
        target.identity();
        for (int column = 0; column < 3; column++) for (int row = 0; row < 3; row++)
            target.set(column, row, cameraToWorld[column * 4 + row]);
        return target;
    }
    public double x() { return cameraToWorld[3]; }
    public double y() { return cameraToWorld[7]; }
    public double z() { return cameraToWorld[11]; }
    public double[] projection() { return projection.clone(); }
    public boolean sameView(CameraFrame other) {
        return other != null && width == other.width && height == other.height
                && java.util.Arrays.equals(cameraToWorld, other.cameraToWorld)
                && java.util.Arrays.equals(projection, other.projection);
    }
    private static double[] rowMajor(Matrix4dc m) {
        double[] values = new double[16];
        for (int row = 0; row < 4; row++) for (int col = 0; col < 4; col++) values[row * 4 + col] = m.get(col, row);
        return values;
    }
}
