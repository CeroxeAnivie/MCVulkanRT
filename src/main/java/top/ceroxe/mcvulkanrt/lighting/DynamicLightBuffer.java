package top.ceroxe.mcvulkanrt.lighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Exact sub-block positions, RGB and emitter radius; no light-count cutoff or scene transactions. */
public final class DynamicLightBuffer {
    public static final int MAGIC = 0x4d434432, HEADER_WORDS = 16, STRIDE = 8;
    private double[] values = new double[64], previous = new double[0];
    private final float[] moon = new float[4], previousMoon = new float[4];
    private int count, previousCount = -1;
    private BlockLightIndex.SectionRange previousRange;
    private ResourceData data;
    private int rejected;
    private long nextWarning;
    public void begin() { count = 0; rejected = 0; Arrays.fill(moon, 0); }
    public int sourceCount() { return count; }
    public int rejectedSources() { return rejected; }
    public void moon(float x, float y, float z, float intensity) {
        moon[0] = x; moon[1] = y; moon[2] = z; moon[3] = intensity;
    }
    public void add(double x, double y, double z, float level, int rgb, float radius) {
        if (!valid(x, y, z, level, radius)) throw new IllegalArgumentException(
                        "Invalid emitter: position=("+x+", "+y+", "+z+"), level="+level+", radius="+radius);
        if (level == 0 || (rgb & 0xffffff) == 0) return;
        int base = count++ * STRIDE;
        if (base + STRIDE > values.length) values = Arrays.copyOf(values, Math.max(base + STRIDE, values.length * 2));
        values[base] = x; values[base + 1] = y; values[base + 2] = z; values[base + 3] = level;
        values[base + 4] = (rgb >> 16) & 255; values[base + 5] = (rgb >> 8) & 255;
        values[base + 6] = rgb & 255; values[base + 7] = radius;
    }

    /** Native observations are isolated at admission; malformed data cannot stop unrelated RT. */
    public boolean addObserved(Object source, double x, double y, double z, float level, int rgb, float radius) {
        if (!valid(x, y, z, level, radius)) {
            rejected++;
            long now = System.nanoTime();
            if (now >= nextWarning) {
                nextWarning = now + 5_000_000_000L;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn(
                        "Rejected light observation: source={}, position=({}, {}, {}), level={}, radius={}; other sources remain active",
                        source == null ? "unknown" : source.getClass().getName(), x, y, z, level, radius);
            }
            return false;
        }
        int before = count;
        add(x, y, z, level, rgb, radius);
        return count != before;
    }

    /** Keep authored reach separate from visual power without changing V4's shader record. */
    public boolean addObserved(Object source, double x, double y, double z, float level, int rgb, float radius, float power) {
        if (!Float.isFinite(power) || power < 0 || power > 1) {
            rejected++;
            long now = System.nanoTime();
            if (now >= nextWarning) {
                nextWarning = now + 5_000_000_000L;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Rejected light observation: source={}, power={}",
                        source == null ? "unknown" : source.getClass().getName(), power);
            }
            return false;
        }
        if (power == 0 && valid(x, y, z, level, radius)) return false;
        if (!addObserved(source, x, y, z, level, rgb, radius)) return false;
        int base = (count - 1) * STRIDE;
        for (int channel = 4; channel <= 6; channel++) values[base + channel] *= power;
        return true;
    }

    private static boolean valid(double x, double y, double z, float level, float radius) {
        return coordinate(x) && coordinate(y) && coordinate(z) && Float.isFinite(level)
                && Float.isFinite(radius) && level >= 0 && level <= 15 && radius >= 0 && radius <= .5f;
    }
    private static boolean coordinate(double value) {
        // The section format uses signed block coordinates; reject before int saturation or float overflow.
        return Double.isFinite(value) && value >= Integer.MIN_VALUE && value < (double)Integer.MAX_VALUE + 1;
    }
    public ResourceData finish(BlockLightIndex.SectionRange range) {
        int used = count * STRIDE;
        if (data != null && count == previousCount && java.util.Objects.equals(range, previousRange)
                && Arrays.equals(moon, previousMoon) && Arrays.equals(values, 0, used, previous, 0, used)) return data;
        var sections = new LinkedHashMap<BlockLightIndex.Section, ArrayList<Integer>>();
        int selected = 0;
        for (int i = 0; i < count; i++) {
            int base = i * STRIDE;
            var section = new BlockLightIndex.Section(section(values[base]), section(values[base+1]), section(values[base+2]));
            if (range != null && !range.contains(section)) continue;
            sections.computeIfAbsent(section, key -> new ArrayList<>()).add(base); selected++;
        }
        int buckets = 2;
        while (buckets < sections.size() * 2L) buckets = Math.multiplyExact(buckets, 2);
        var bytes = ByteBuffer.allocate(Math.multiplyExact(HEADER_WORDS + buckets * 8 + selected * STRIDE, 4)).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0, MAGIC).putInt(4, buckets-1).putInt(8, selected).putInt(12, sections.size());
        for (int i = 0; i < 4; i++) bytes.putFloat((4+i)*4, moon[i]);
        int cursor = HEADER_WORDS + buckets * 8;
        for (var entry : sections.entrySet()) {
            var s = entry.getKey(); int bucket = BlockLightIndex.hash(s.x(), s.y(), s.z()) & (buckets-1);
            while (bytes.getInt((HEADER_WORDS + bucket*8 + 4)*4) != 0) bucket = (bucket+1)&(buckets-1);
            int offset = (HEADER_WORDS + bucket*8)*4;
            bytes.putInt(offset, s.x()).putInt(offset+4, s.y()).putInt(offset+8, s.z());
            bytes.putInt(offset+12, cursor).putInt(offset+16, entry.getValue().size());
            for (int source : entry.getValue()) {
                bytes.putFloat(cursor++*4, (float)(values[source]-s.x()*16.0));
                bytes.putFloat(cursor++*4, (float)(values[source+1]-s.y()*16.0));
                bytes.putFloat(cursor++*4, (float)(values[source+2]-s.z()*16.0));
                bytes.putFloat(cursor++*4, (float)values[source+3]);
                for (int channel = 4; channel <= 6; channel++) bytes.putFloat(cursor++*4, (float)values[source+channel]/255f);
                bytes.putFloat(cursor++*4, (float)values[source+7]);
            }
        }
        data = new ResourceData(bytes);
        if (previous.length < used) previous = new double[values.length];
        System.arraycopy(values, 0, previous, 0, used);
        System.arraycopy(moon, 0, previousMoon, 0, 4);
        previousCount = count; previousRange = range;
        return data;
    }
    public static ResourceData empty() { return Empty.DATA; }
    private static final class Empty { static final ResourceData DATA = new DynamicLightBuffer().finish(null); }
    private static int section(double value) { return Math.floorDiv((int)Math.floor(value), 16); }
}
