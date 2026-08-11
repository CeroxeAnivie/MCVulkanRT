package top.ceroxe.mcvulkanrt.integration.capture;

/** Immutable object-to-world transform for one persistent geometry resource. */
public record RtRenderIrTransform(float[] matrix) {
    public RtRenderIrTransform {
        if (matrix == null || matrix.length != 16) {
            throw new IllegalArgumentException("transform matrix must contain exactly 16 values");
        }
        for (float value : matrix) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("transform contains a non-finite value");
            }
        }
        matrix = matrix.clone();
    }

    public static RtRenderIrTransform identity() {
        return new RtRenderIrTransform(new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        });
    }

    /** Compares immutable transform contents without allocating a defensive matrix view. */
    public boolean sameBits(RtRenderIrTransform other) {
        if (other == null) return false;
        if (matrix == other.matrix) return true;
        for (int i = 0; i < matrix.length; i++) {
            if (Float.floatToRawIntBits(matrix[i])
                    != Float.floatToRawIntBits(other.matrix[i])) return false;
        }
        return true;
    }

    /** Stable content hash used by hot-path admission without calling the cloning accessor. */
    public long fingerprint() {
        long hash = 0xCBF2_9CE4_8422_2325L;
        for (float value : matrix) {
            hash ^= Float.floatToRawIntBits(value);
            hash *= 0x1000_0000_01B3L;
        }
        return hash;
    }

    /**
     * Record-generated array equality would compare the backing matrix by identity.  The
     * transform is an immutable value object at the capture boundary, so revision admission must
     * treat independently materialized equal matrices as the same content.
     */
    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof RtRenderIrTransform transform)) return false;
        return sameBits(transform);
    }

    @Override
    public int hashCode() {
        int hash = 1;
        for (float value : matrix) {
            hash = 31 * hash + Float.floatToRawIntBits(value);
        }
        return hash;
    }

    @Override
    public float[] matrix() {
        return matrix.clone();
    }
}
