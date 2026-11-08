package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Render-thread-owned, bounded by peak resident instances; each publication owns immutable bytes. */
final class SurfaceVisibility {
    private static final int HIDDEN = Float.floatToRawIntBits(-2f);
    private static final ResourceData DEFAULTS = new ResourceData(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN));
    private final IntArrayList free = new IntArrayList();
    private int next = 1;
    private int[] working = new int[128], published;
    private ResourceData data = DEFAULTS;

    static ResourceData defaults() { return DEFAULTS; }
    int allocate() {
        int key = free.isEmpty() ? next++ : free.removeInt(free.size() - 1);
        if (key >= working.length) working = Arrays.copyOf(working, Math.multiplyExact(working.length, 2));
        // -2 means inactive cache; -1 is a selected shadow-only caster. Slots start inactive.
        working[key] = HIDDEN;
        return key;
    }
    void release(int key) { working[key] = HIDDEN; free.add(key); }
    void begin() { Arrays.fill(working, HIDDEN); }
    void select(int key, float visibility) {
        if (!Float.isFinite(visibility) || (visibility < 0 && visibility != -1f) || visibility > 1) throw new IllegalArgumentException("Invalid section fade");
        working[key] = Float.floatToRawIntBits(visibility);
    }
    ResourceData finish() {
        if (!Arrays.equals(working, published)) {
            published = working.clone();
            var bytes = ByteBuffer.allocate(Math.multiplyExact(published.length, 4)).order(ByteOrder.LITTLE_ENDIAN);
            bytes.asIntBuffer().put(published);
            data = new ResourceData(bytes);
        }
        return data;
    }
    void reset() { free.clear(); next = 1; working = new int[128]; published = null; data = DEFAULTS; }
}
