package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.Arrays;

/** Immutable camera state captured at the same frame boundary as the geometry. */
public record RtRenderIrCamera(
        float[] viewProjection,
        double x,
        double y,
        double z
) {
    public RtRenderIrCamera {
        if (viewProjection == null || viewProjection.length != 16) {
            throw new IllegalArgumentException("viewProjection must contain exactly 16 values");
        }
        for (float value : viewProjection) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("viewProjection contains a non-finite value");
            }
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("camera position must be finite");
        }
        viewProjection = viewProjection.clone();
    }

    @Override
    public float[] viewProjection() {
        return viewProjection.clone();
    }

    public boolean sameBits(RtRenderIrCamera other) {
        if (other == null || Double.doubleToLongBits(x) != Double.doubleToLongBits(other.x)
                || Double.doubleToLongBits(y) != Double.doubleToLongBits(other.y)
                || Double.doubleToLongBits(z) != Double.doubleToLongBits(other.z)) {
            return false;
        }
        return Arrays.equals(viewProjection, other.viewProjection);
    }

    /** Stable content hash used by hot-path admission without cloning the matrix. */
    public long fingerprint() {
        long hash = 0xCBF2_9CE4_8422_2325L;
        for (float value : viewProjection) {
            hash ^= Float.floatToRawIntBits(value);
            hash *= 0x1000_0000_01B3L;
        }
        hash ^= Double.doubleToRawLongBits(x);
        hash *= 0x1000_0000_01B3L;
        hash ^= Double.doubleToRawLongBits(y);
        hash *= 0x1000_0000_01B3L;
        hash ^= Double.doubleToRawLongBits(z);
        return hash * 0x1000_0000_01B3L;
    }
}
