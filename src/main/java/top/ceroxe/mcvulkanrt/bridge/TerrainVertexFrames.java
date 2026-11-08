package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Owned native normals only; the shadow shader does not use tangents or replacement topology. */
public final class TerrainVertexFrames {
    public interface Mesh {
        void mcvulkanrt$normals(float[] normals);
        float[] mcvulkanrt$takeNormals();
    }
    public static final TerrainVertexFrames EMPTY = new TerrainVertexFrames(null);
    private final float[] normals;
    private TerrainVertexFrames(float[] normals) { this.normals = normals; }

    /** Ownership transfers from MeshData. The captured float values are never changed. */
    static TerrainVertexFrames borrow(float[] captured, ByteBuffer vertices, int count, boolean sequentialQuads) {
        if (!ComponentTiming.ENABLED) return borrowUntimed(captured, vertices, count, sequentialQuads);
        long started = ComponentTiming.start();
        var result = borrowUntimed(captured, vertices, count, sequentialQuads);
        ComponentTiming.end("normals.convert", started);
        ComponentTiming.count("normals.convert.meshes", 1);
        ComponentTiming.count("normals.convert.vertices", count);
        ComponentTiming.count("normals.convert.retainedBytes", result.bytes());
        if (!result.hasAuthoredNormals()) ComponentTiming.count("normals.convert.payloadsOmitted", 1);
        return result;
    }

    private static TerrainVertexFrames borrowUntimed(float[] captured, ByteBuffer vertices, int count, boolean sequentialQuads) {
        if (captured == null) return EMPTY;
        if (captured.length != Math.multiplyExact(count, 3)) throw new IllegalArgumentException("Invalid native normal count");
        // Prove the native normal equals geometry before omitting 12 bytes/vertex.
        // Arbitrary topology and non-axis/smooth authored normals retain their data.
        if (sequentialQuads && count % 4 == 0) {
            boolean redundant = true;
            for (int first = 0; first < count; first += 4) {
                if (!geometricAxisQuad(captured, vertices, first)) { redundant = false; break; }
            }
            if (redundant) return EMPTY;
        }
        return new TerrainVertexFrames(captured);
    }

    private static boolean geometricAxisQuad(float[] n, ByteBuffer vertices, int first) {
        int p = first * 3, axis = -1;
        float nx = 0, ny = 0, nz = 0;
        for (int vertex = 0; vertex < 4; vertex++) {
            int i = p + vertex * 3;
            float x = n[i], y = n[i + 1], z = n[i + 2];
            if (x == 0 && y == 0 && z == 0) continue; // Missing normal uses geometry.
            if (axis < 0) {
                axis = (x == 1 || x == -1) && y == 0 && z == 0 ? 0
                        : (y == 1 || y == -1) && x == 0 && z == 0 ? 1
                        : (z == 1 || z == -1) && x == 0 && y == 0 ? 2 : -1;
                if (axis < 0) return false;
                nx = x; ny = y; nz = z;
            } else if (x != nx || y != ny || z != nz) return false;
        }
        if (axis < 0) return true;
        float plane = vertices.getFloat(first * 28 + axis * 4);
        for (int vertex = 1; vertex < 4; vertex++)
            if (vertices.getFloat((first + vertex) * 28 + axis * 4) != plane) return false;
        int a = (axis + 1) % 3, b = (axis + 2) % 3;
        return nondegenerate(vertices, first, first + 1, first + 2, a, b)
                && nondegenerate(vertices, first + 2, first + 3, first, a, b);
    }
    private static boolean nondegenerate(ByteBuffer vertices, int i, int j, int k, int a, int b) {
        double x = vertices.getFloat(i * 28 + a * 4), y = vertices.getFloat(i * 28 + b * 4);
        double area = (vertices.getFloat(j * 28 + a * 4) - x) * (vertices.getFloat(k * 28 + b * 4) - y)
                - (vertices.getFloat(j * 28 + b * 4) - y) * (vertices.getFloat(k * 28 + a * 4) - x);
        return Double.isFinite(area) && area != 0;
    }
    public boolean hasAuthoredNormals() { return normals != null; }
    public long bytes() { return normals == null ? 0 : normals.length * 4L; }
    public float normal(int vertex, int axis) { return normals[vertex * 3 + axis]; }
    public MeshAsset.Builder applyTo(MeshAsset.Builder builder) { return normals == null ? builder : builder.normals(normals); }

    /** Capture MC's final floats directly; no quantization or repeated normalization. */
    public static final class Capture {
        private float[] values = new float[0];
        private int highest = -1;
        public void vertex(int vertex, float x, float y, float z) {
            if (vertex < 0) throw new IllegalArgumentException("Negative native vertex");
            int end = Math.multiplyExact(vertex + 1, 3);
            if (end > values.length) values = Arrays.copyOf(values, Math.max(end, Math.max(768, values.length * 2)));
            int offset = end - 3;
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) x = y = z = 0;
            values[offset] = x; values[offset + 1] = y; values[offset + 2] = z;
            highest = Math.max(highest, vertex);
        }
        /** One final trim transfers ownership; unprovided vertices remain zero. */
        public float[] finish(int vertexCount) {
            if (!ComponentTiming.ENABLED) return finishUntimed(vertexCount);
            long started = ComponentTiming.start();
            var result = finishUntimed(vertexCount);
            ComponentTiming.end("normals.capture", started);
            ComponentTiming.count("normals.capture.buffers", 1);
            ComponentTiming.count("normals.capture.vertexSpan", vertexCount);
            ComponentTiming.count("normals.capture.finalizedBytes", result.length * 4L);
            return result;
        }

        private float[] finishUntimed(int vertexCount) {
            if (vertexCount <= highest) throw new IllegalArgumentException("Captured normal exceeds native vertex count");
            int length = Math.multiplyExact(vertexCount, 3);
            float[] result = values.length == length ? values : Arrays.copyOf(values, length);
            values = new float[0]; highest = -1;
            return result;
        }
    }
}
