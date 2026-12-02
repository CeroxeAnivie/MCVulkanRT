package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Owned snapshot of a native UV2 or SNORM normal. Most baked faces repeat one value at all corners. */
final class PackedFeatureAttribute {
    enum Kind {
        LIGHT(2), NORMAL(3);
        final int width;
        Kind(int width) { this.width = width; }

        int key(int word) {
            if (this == LIGHT) return Math.min(240, word & 0xffff) | Math.min(240, word >>> 16) << 8;
            // SNORM -128 and -127 both export as -1. The fourth byte is padding.
            int xyz = word & 0xffffff;
            if ((xyz & 0xff) == 0x80) xyz++;
            if ((xyz & 0xff00) == 0x8000) xyz += 0x100;
            if ((xyz & 0xff0000) == 0x800000) xyz += 0x10000;
            return xyz;
        }
    }

    private static final float[] LIGHT = new float[241], NORMAL = new float[256];
    static {
        for (int i = 0; i < LIGHT.length; i++) LIGHT[i] = i / 240f;
        for (int i = 0; i < NORMAL.length; i++) NORMAL[i] = Math.max(-1f, (byte)i / 127f);
    }

    private final Kind kind;
    private final int count, first, step;
    private final int[] keys;
    private volatile float[] expanded;
    private volatile float[] meshValues;
    // Only immutable mesh publications share these values. A public array accessor
    // still materializes its own storage. Bound both entry count and array length.
    private record FaceValues(PackedFeatureAttribute source, float[] values) {}
    private static final AtomicReferenceArray<FaceValues> FACE_VALUES = new AtomicReferenceArray<>(256);
    private static final int MAX_SHARED_VERTICES = 512;

    private PackedFeatureAttribute(Kind kind, int count, int first, int step, int[] keys) {
        this.kind = kind; this.count = count; this.first = first; this.step = step; this.keys = keys;
    }

    static PackedFeatureAttribute decode(Kind kind, ByteBuffer data, int start, int stride, int offset,
                                         int count, int corners, PackedFeatureAttribute previous) {
        if (offset < 0 || count == 0) {
            int size = kind == Kind.NORMAL ? 0 : count;
            if (previous != null && previous.count == size && previous.keys == null && previous.first == 0) return previous;
            return new PackedFeatureAttribute(kind, size, 0, 1, null);
        }
        int base = start + offset;
        int first = kind.key(data.getInt(base));
        boolean uniform = true, flatFaces = true, same = previous != null && previous.count == count;
        for (int i = 0; i < count; i += corners, base += stride * corners) {
            int raw = data.getInt(base);
            int face = kind.key(raw);
            uniform &= face == first;
            // Baked faces commonly repeat the exact native word, including padding.
            if (raw == data.getInt(base + stride) && raw == data.getInt(base + 2 * stride)
                    && (corners == 3 || raw == data.getInt(base + 3 * stride))) {
                if (same) same = previous.matchesFace(i, corners, face);
            } else {
                for (int j = 0; j < corners; j++) {
                    int key = j == 0 ? face : kind.key(data.getInt(base + j * stride));
                    flatFaces &= key == face;
                    if (same && key != previous.at(i + j)) same = false;
                }
            }
            if (!flatFaces && !same) break; // The owned snapshot needs one key per vertex.
        }
        if (same) return previous;
        if (flatFaces && uniform) return new PackedFeatureAttribute(kind, count, first, 1, null);
        int step = flatFaces ? corners : 1;
        var keys = new int[count / step];
        base = start + offset;
        for (int i = 0; i < keys.length; i++, base += step * stride) keys[i] = kind.key(data.getInt(base));
        return new PackedFeatureAttribute(kind, count, first, step, keys);
    }

    private int at(int vertex) { return keys == null ? first : keys[vertex / step]; }
    private boolean matchesFace(int vertex, int corners, int value) {
        if (keys == null) return first == value;
        if (step == corners) return keys[vertex / step] == value;
        for (int j = 0; j < corners; j++) if (at(vertex + j) != value) return false;
        return true;
    }
    int length() { return count * kind.width; }
    long packedBytes() { return keys == null ? 0 : (long)keys.length * Integer.BYTES; }
    int valueHash(){
        int hash=1;
        var table=kind==Kind.LIGHT?LIGHT:NORMAL;
        for(int i=0;i<count;i++){
            int key=at(i);
            hash=31*hash+Float.floatToIntBits(table[key&255]);
            hash=31*hash+Float.floatToIntBits(table[(key>>>8)&255]);
            if(kind==Kind.NORMAL)hash=31*hash+Float.floatToIntBits(table[key>>>16]);
        }
        return hash;
    }
    void copy(int vertex, float[] destination, int at) {
        int key = at(vertex);
        var table = kind == Kind.LIGHT ? LIGHT : NORMAL;
        destination[at] = table[key & 255];
        destination[at + 1] = table[(key >>> 8) & 255];
        if (kind == Kind.NORMAL) destination[at + 2] = table[key >>> 16];
    }
    float[] expanded() {
        var result = expanded;
        if (result == null) synchronized (this) {
            result = expanded;
            if (result == null) {
                result = expandValues();
                expanded = result;
            }
        }
        return result;
    }
    float[] immutableMeshValues() {
        var values=meshValues;
        if(values!=null)return values;
        synchronized(this){
            values=meshValues;
            if(values!=null)return values;
            boolean share=count<=MAX_SHARED_VERTICES&&(keys==null||step!=1);
            int hash=31*(31*(31*count+kind.ordinal())+first)+Arrays.hashCode(keys);
            int slot=(hash^(hash>>>16))&(FACE_VALUES.length()-1);
            var cached=share?FACE_VALUES.get(slot):null;
            if(cached!=null&&same(cached.source))values=cached.values;
            else {
                values=expandValues();
                if(share)FACE_VALUES.set(slot,new FaceValues(this,values));
            }
            // Retention follows the owning geometry, including large and per-corner channels.
            // A global slot collision cannot make the same geometry expand again.
            meshValues=values;
            return values;
        }
    }
    private float[] expandValues() {
        float[] result = new float[length()];
        for (int i = 0; i < count; i++) copy(i, result, i * kind.width);
        return result;
    }
    boolean same(PackedFeatureAttribute other) {
        if (this == other) return true;
        if (kind != other.kind || count != other.count || first != other.first) return false;
        if (step == other.step) return Arrays.equals(keys, other.keys);
        for (int i = 0; i < count; i++) if (at(i) != other.at(i)) return false;
        return true;
    }
}
