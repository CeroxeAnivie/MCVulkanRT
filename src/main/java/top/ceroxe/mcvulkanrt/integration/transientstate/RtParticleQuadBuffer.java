package top.ceroxe.mcvulkanrt.integration.transientstate;

/**
 * Preallocated structure-of-arrays payload for Minecraft's final quad-particle stream.
 *
 * <p>Coordinates remain camera-relative exactly as extracted by vanilla; the frame camera origin
 * is stored once beside the bank so G12 can reconstruct direct world coordinates without adding
 * three doubles to every particle. The published bank is never modified until the following
 * frame begins, which is sufficient for the same-render-thread G11→G9 commit boundary.</p>
 */
final class RtParticleQuadBuffer {
    private static final int CAPACITY = RtTransientKind.PARTICLE_QUAD.maximumPerFrame();

    private final byte[] layerFlags = new byte[CAPACITY];
    private final int[] atlasLocationHashes = new int[CAPACITY];
    private final float[] x = new float[CAPACITY];
    private final float[] y = new float[CAPACITY];
    private final float[] z = new float[CAPACITY];
    private final float[] rotationX = new float[CAPACITY];
    private final float[] rotationY = new float[CAPACITY];
    private final float[] rotationZ = new float[CAPACITY];
    private final float[] rotationW = new float[CAPACITY];
    private final float[] scale = new float[CAPACITY];
    private final float[] u0 = new float[CAPACITY];
    private final float[] u1 = new float[CAPACITY];
    private final float[] v0 = new float[CAPACITY];
    private final float[] v1 = new float[CAPACITY];
    private final int[] argb = new int[CAPACITY];
    private final int[] packedLight = new int[CAPACITY];

    private double cameraX;
    private double cameraY;
    private double cameraZ;
    private int size;

    void begin(double cameraX, double cameraY, double cameraZ) {
        if (!Double.isFinite(cameraX) || !Double.isFinite(cameraY) || !Double.isFinite(cameraZ)) {
            throw new IllegalArgumentException("particle camera origin must be finite");
        }
        this.cameraX = cameraX;
        this.cameraY = cameraY;
        this.cameraZ = cameraZ;
        size = 0;
    }

    void clear() {
        size = 0;
    }

    boolean add(
            boolean translucent,
            int atlasLocationHash,
            float x,
            float y,
            float z,
            float rotationX,
            float rotationY,
            float rotationZ,
            float rotationW,
            float scale,
            float u0,
            float u1,
            float v0,
            float v1,
            int argb,
            int packedLight
    ) {
        if (size == CAPACITY) return false;
        // Do not require a positive scale. Vanilla's final stream intentionally publishes zero
        // for the first sample of clamped fade-in curves and negative values for the first part
        // of the firework-overlay sine curve; both are consumed by QuadParticleRenderState.
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                || !Float.isFinite(rotationX) || !Float.isFinite(rotationY)
                || !Float.isFinite(rotationZ) || !Float.isFinite(rotationW)
                || !Float.isFinite(scale) || !Float.isFinite(u0) || !Float.isFinite(u1)
                || !Float.isFinite(v0) || !Float.isFinite(v1)
                || atlasLocationHash == 0 || !validPackedLight(packedLight)) {
            throw new IllegalArgumentException("invalid quad-particle payload");
        }
        int index = size++;
        layerFlags[index] = (byte) (translucent ? 1 : 0);
        atlasLocationHashes[index] = atlasLocationHash;
        this.x[index] = x;
        this.y[index] = y;
        this.z[index] = z;
        this.rotationX[index] = rotationX;
        this.rotationY[index] = rotationY;
        this.rotationZ[index] = rotationZ;
        this.rotationW[index] = rotationW;
        this.scale[index] = scale;
        this.u0[index] = u0;
        this.u1[index] = u1;
        this.v0[index] = v0;
        this.v1[index] = v1;
        this.argb[index] = argb;
        this.packedLight[index] = packedLight;
        return true;
    }

    int size() {
        return size;
    }

    RtParticleQuadSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return new RtParticleQuadSnapshot(
                cameraX, cameraY, cameraZ,
                (layerFlags[index] & 1) != 0, atlasLocationHashes[index],
                x[index], y[index], z[index],
                rotationX[index], rotationY[index], rotationZ[index], rotationW[index],
                scale[index], u0[index], u1[index], v0[index], v1[index],
                argb[index], packedLight[index]
        );
    }

    long payloadBytes() {
        return (long) size * (Byte.BYTES + 2L * Integer.BYTES + 12L * Float.BYTES);
    }

    private static boolean validPackedLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        return value == (block << 4 | sky << 20);
    }
}
