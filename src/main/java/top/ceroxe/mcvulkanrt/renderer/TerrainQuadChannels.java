package top.ceroxe.mcvulkanrt.renderer;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.LinkedHashMap;

/** Immutable canonical quad channels owned by the render thread. */
final class TerrainQuadChannels {
    private static final int MAX_SHARED_QUADS = 32_768;
    private static final long LIGHT_BYTES_LIMIT = 2L * 1024 * 1024;
    private final LinkedHashMap<Integer, UniformLight> lights = new LinkedHashMap<>(64, .75f, true);
    private int[] indices = new int[0];
    private long[] materials = new long[0];
    // Immutable prefixes survive cache replacement while an admitted mesh still uses them.
    private static final int MAX_MATERIAL_PREFIXES = 16;
    private final LinkedHashMap<Long, long[]> materialPrefixes = new LinkedHashMap<>(16, .75f, true);
    private long lightBytes;

    private record UniformLight(long packed, float[] values) {
        long bytes() { return (long) values.length * Float.BYTES; }
    }

    IntBuffer indices(int count) {
        if (count > indices.length) {
            int[] grown = Arrays.copyOf(indices, capacity(count / 6) * 6);
            for (int at = indices.length; at < grown.length; at += 6) {
                int first = at / 6 * 4;
                grown[at] = first;
                grown[at + 1] = first + 1;
                grown[at + 2] = first + 2;
                grown[at + 3] = first + 2;
                grown[at + 4] = first + 3;
                grown[at + 5] = first;
            }
            if (grown.length / 6 <= MAX_SHARED_QUADS) indices = grown;
            return IntBuffer.wrap(grown, 0, count).asReadOnlyBuffer();
        }
        return IntBuffer.wrap(indices, 0, count).asReadOnlyBuffer();
    }

    LongBuffer materials(int count) {
        if (count > materials.length) {
            int quads = count / 2 + (count & 1);
            long[] grown = Arrays.copyOf(materials, capacity(quads) * 2);
            Arrays.fill(grown, materials.length, grown.length, 1L);
            if (grown.length / 2 <= MAX_SHARED_QUADS) materials = grown;
            return LongBuffer.wrap(grown, 0, count).asReadOnlyBuffer();
        }
        return LongBuffer.wrap(materials, 0, count).asReadOnlyBuffer();
    }

    LongBuffer materials(int count, long material) {
        if (material == 1L) return materials(count);
        long[] values = materialPrefixes.get(material);
        if (values == null || values.length < count) {
            int size = capacity((count + 1) / 2) * 2;
            values = new long[size];
            Arrays.fill(values, material);
            if (size <= MAX_SHARED_QUADS * 2) {
                materialPrefixes.put(material, values);
                if (materialPrefixes.size() > MAX_MATERIAL_PREFIXES) materialPrefixes.pollFirstEntry();
            }
        }
        return LongBuffer.wrap(values, 0, count).asReadOnlyBuffer();
    }

    private static int capacity(int quads) {
        if (quads <= 1 || quads > MAX_SHARED_QUADS) return quads;
        return Integer.highestOneBit(quads - 1) * 2;
    }

    float[] uniformLightmap(int vertices, long packed) {
        long bytes = (long) vertices * 2 * Float.BYTES;
        if (packed < 0 || bytes > LIGHT_BYTES_LIMIT) return null;
        UniformLight cached = lights.get(vertices);
        if (cached != null && cached.packed == packed) return cached.values;
        if (cached != null) lightBytes -= lights.remove(vertices).bytes();
        var oldest = lights.values().iterator();
        while (lightBytes + bytes > LIGHT_BYTES_LIMIT && oldest.hasNext()) {
            lightBytes -= oldest.next().bytes();
            oldest.remove();
        }
        float block = Math.min((packed & 0xffff) / 240f, 1f);
        float sky = Math.min((packed >>> 16) / 240f, 1f);
        float[] light = new float[vertices * 2];
        for (int i = 0; i < light.length; i += 2) {
            light[i] = block;
            light[i + 1] = sky;
        }
        lights.put(vertices, new UniformLight(packed, light));
        lightBytes += bytes;
        return light;
    }
}
