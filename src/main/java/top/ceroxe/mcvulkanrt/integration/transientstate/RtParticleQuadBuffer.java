package top.ceroxe.mcvulkanrt.integration.transientstate;

/**
 * Preallocated structure-of-arrays payload for Minecraft's final quad-particle stream.
 *
 * <p>Coordinates remain camera-relative exactly as extracted by vanilla; the frame camera origin
 * is stored once beside the bank so G12 can reconstruct direct world coordinates without adding
 * three doubles to every particle. The published bank is never modified until the following
 * frame begins, which is sufficient for the same-render-thread G11-to-G12 commit boundary.</p>
 */
final class RtParticleQuadBuffer {
    private static final int CAPACITY = RtTransientKind.PARTICLE_QUAD.maximumPerFrame();

    private final byte[] layerFlags = new byte[CAPACITY];
    private final int[] spriteIds = new int[CAPACITY];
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
    private int lastInvalidMask;
    private int lastInvalidSpriteId;
    private int lastInvalidPackedLight;

    void begin(double cameraX, double cameraY, double cameraZ) {
        if (!Double.isFinite(cameraX) || !Double.isFinite(cameraY) || !Double.isFinite(cameraZ)) {
            throw new IllegalArgumentException("particle camera origin must be finite");
        }
        this.cameraX = cameraX;
        this.cameraY = cameraY;
        this.cameraZ = cameraZ;
        size = 0;
        lastInvalidMask = 0;
    }

    void clear() {
        size = 0;
    }

    boolean add(
            boolean translucent,
            int spriteId,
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
        int invalidMask = 0;
        if (!Float.isFinite(x)) invalidMask |= 1;
        if (!Float.isFinite(y)) invalidMask |= 1 << 1;
        if (!Float.isFinite(z)) invalidMask |= 1 << 2;
        if (!Float.isFinite(rotationX)) invalidMask |= 1 << 3;
        if (!Float.isFinite(rotationY)) invalidMask |= 1 << 4;
        if (!Float.isFinite(rotationZ)) invalidMask |= 1 << 5;
        if (!Float.isFinite(rotationW)) invalidMask |= 1 << 6;
        if (!Float.isFinite(scale)) invalidMask |= 1 << 7;
        if (!Float.isFinite(u0)) invalidMask |= 1 << 8;
        if (!Float.isFinite(u1)) invalidMask |= 1 << 9;
        if (!Float.isFinite(v0)) invalidMask |= 1 << 10;
        if (!Float.isFinite(v1)) invalidMask |= 1 << 11;
        if (spriteId < 0) invalidMask |= 1 << 12;
        if (!validParticleLight(packedLight)) invalidMask |= 1 << 13;
        if (invalidMask != 0) {
            lastInvalidMask = invalidMask;
            lastInvalidSpriteId = spriteId;
            lastInvalidPackedLight = packedLight;
            throw new IllegalArgumentException("invalid quad-particle payload");
        }
        int index = size++;
        layerFlags[index] = (byte) (translucent ? 1 : 0);
        spriteIds[index] = spriteId;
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

    double cameraX() { return cameraX; }
    double cameraY() { return cameraY; }
    double cameraZ() { return cameraZ; }
    boolean translucent(int index) { return (layerFlags[index] & 1) != 0; }
    int spriteId(int index) { return spriteIds[index]; }
    float x(int index) { return x[index]; }
    float y(int index) { return y[index]; }
    float z(int index) { return z[index]; }
    float rotationX(int index) { return rotationX[index]; }
    float rotationY(int index) { return rotationY[index]; }
    float rotationZ(int index) { return rotationZ[index]; }
    float rotationW(int index) { return rotationW[index]; }
    float scale(int index) { return scale[index]; }
    float u0(int index) { return u0[index]; }
    float u1(int index) { return u1[index]; }
    float v0(int index) { return v0[index]; }
    float v1(int index) { return v1[index]; }
    int argb(int index) { return argb[index]; }
    int packedLight(int index) { return packedLight[index]; }

    int lastInvalidMask() { return lastInvalidMask; }
    int lastInvalidSpriteId() { return lastInvalidSpriteId; }
    int lastInvalidPackedLight() { return lastInvalidPackedLight; }

    RtParticleQuadSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return new RtParticleQuadSnapshot(
                cameraX, cameraY, cameraZ,
                (layerFlags[index] & 1) != 0, spriteIds[index],
                x[index], y[index], z[index],
                rotationX[index], rotationY[index], rotationZ[index], rotationW[index],
                scale[index], u0[index], u1[index], v0[index], v1[index],
                argb[index], packedLight[index]
        );
    }

    long payloadBytes() {
        return (long) size * (Byte.BYTES + 2L * Integer.BYTES + 12L * Float.BYTES);
    }

    /**
     * Particles have two vanilla light-coordinate ABIs. Ordinary particles use the packed
     * block/sky nibble form, while flame/glow/portal-style particles call
     * {@code LightCoordsUtil.addSmoothBlockEmission} and therefore publish the smooth byte form.
     * Both values are consumed by vanilla's {@code VertexConsumer.setLight}; rejecting the latter
     * would incorrectly fail the whole transient publication for valid emissive particles.
     */
    private static boolean validParticleLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        if (value == (block << 4 | sky << 20)) return true;

        int smoothBlock = value & 0xff;
        int smoothSky = value >>> 16 & 0xff;
        return smoothBlock <= 240 && smoothSky <= 240
                && value == (smoothBlock | smoothSky << 16);
    }
}
