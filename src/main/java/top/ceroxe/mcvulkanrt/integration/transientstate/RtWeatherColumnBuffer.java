package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Preallocated payload for vanilla rain/snow column instances. */
final class RtWeatherColumnBuffer {
    private static final int CAPACITY = RtTransientKind.WEATHER_COLUMN.maximumPerFrame();

    private final byte[] snow = new byte[CAPACITY];
    private final int[] x = new int[CAPACITY];
    private final int[] z = new int[CAPACITY];
    private final int[] bottomY = new int[CAPACITY];
    private final int[] topY = new int[CAPACITY];
    private final float[] uOffset = new float[CAPACITY];
    private final float[] vOffset = new float[CAPACITY];
    private final int[] packedLight = new int[CAPACITY];
    private int size;
    private float intensity;
    private int radius;

    void begin() {
        size = 0;
        intensity = 0.0F;
        radius = 0;
    }

    boolean add(
            boolean snow,
            int x,
            int z,
            int bottomY,
            int topY,
            float uOffset,
            float vOffset,
            int packedLight,
            float intensity,
            int radius
    ) {
        if (size == CAPACITY) return false;
        if (bottomY > topY || !Float.isFinite(uOffset) || !Float.isFinite(vOffset)
                || !Float.isFinite(intensity) || intensity < 0.0F || intensity > 1.0F
                || radius < 0 || !validPackedLight(packedLight)) {
            throw new IllegalArgumentException("invalid weather-column payload");
        }
        if (size != 0 && (this.intensity != intensity || this.radius != radius)) {
            throw new IllegalArgumentException("weather frame metadata changed within one frame");
        }
        this.intensity = intensity;
        this.radius = radius;
        int index = size++;
        this.snow[index] = (byte) (snow ? 1 : 0);
        this.x[index] = x;
        this.z[index] = z;
        this.bottomY[index] = bottomY;
        this.topY[index] = topY;
        this.uOffset[index] = uOffset;
        this.vOffset[index] = vOffset;
        this.packedLight[index] = packedLight;
        return true;
    }

    int size() {
        return size;
    }

    boolean snow(int index) { return snow[index] != 0; }
    int x(int index) { return x[index]; }
    int z(int index) { return z[index]; }
    int bottomY(int index) { return bottomY[index]; }
    int topY(int index) { return topY[index]; }
    float uOffset(int index) { return uOffset[index]; }
    float vOffset(int index) { return vOffset[index]; }
    int packedLight(int index) { return packedLight[index]; }
    float intensity() { return intensity; }
    int radius() { return radius; }

    RtWeatherColumnSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return new RtWeatherColumnSnapshot(
                snow[index] != 0, x[index], z[index], bottomY[index], topY[index],
                uOffset[index], vOffset[index], packedLight[index], intensity, radius
        );
    }

    long payloadBytes() {
        return (long) size * (Byte.BYTES + 5L * Integer.BYTES + 2L * Float.BYTES)
                + (size == 0 ? 0L : Float.BYTES + Integer.BYTES);
    }

    private static boolean validPackedLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        return value == (block << 4 | sky << 20);
    }
}
