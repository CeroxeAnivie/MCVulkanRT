package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.ARGB;

/** Borrow MC's authored tint before its AO/cardinal lighting is baked into raster vertices. */
public final class TerrainAlbedo {
    private static final ThreadLocal<Integer> tint = new ThreadLocal<>();
    private static final LongAdder captured = new LongAdder(), corrected = new LongAdder();
    private TerrainAlbedo() {}

    public interface Buffer {
        void mcvulkanrt$captureAlbedo();
        void mcvulkanrt$captureAlbedo(int c0, int c1, int c2, int c3);
    }
    public interface Quad {
        void mcvulkanrt$saveColors();
        void mcvulkanrt$tintColors(int argb);
    }
    public interface Mesh {
        void mcvulkanrt$albedo(int[] quadTints);
        int[] mcvulkanrt$takeAlbedo();
    }
    public static Integer enter(int argb) {
        Integer previous = tint.get();
        tint.set(argb);
        return previous;
    }
    public static void exit(Integer previous) {
        if (previous == null) tint.remove(); else tint.set(previous);
    }
    public static Integer current() { return tint.get(); }
    public static long capturedQuads() { return captured.sum(); }
    public static long correctedQuads() { return corrected.sum(); }

    /** Only the owned RT copy changes. The source MeshData still contains MC's raster lighting. */
    static void apply(ByteBuffer ownedVertices, int vertexCount, int[] quadTints) {
        if (quadTints == null) return;
        if (quadTints.length % 5 != 0) throw new IllegalArgumentException("Invalid terrain quad colors");
        int end = 0;
        for (int i = 0; i < quadTints.length; i += 5) {
            int first = quadTints[i];
            if (first < end || first > vertexCount - 4) throw new IllegalArgumentException("Terrain tint lies outside its quad");
            boolean changed = false;
            for (int vertex = first; vertex < first + 4; vertex++) {
                int rgba = ARGB.toABGR(quadTints[i + 1 + vertex - first]);
                int offset = vertex * 28 + 12;
                changed |= ownedVertices.getInt(offset) != rgba;
                ownedVertices.putInt(offset, rgba);
            }
            end = first + 4;
            captured.increment();
            if (changed) corrected.increment();
        }
    }
}
