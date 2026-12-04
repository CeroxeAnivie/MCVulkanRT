package top.ceroxe.mcvulkanrt.terrain;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.terrain.TerrainPlaneOrder.Plane;

import static top.ceroxe.mcvulkanrt.terrain.TerrainPlaneOrder.COORDINATES_PER_QUAD;
import static top.ceroxe.mcvulkanrt.terrain.TerrainPlaneOrder.SPANNING;

/** Builds a second set of raster faces only in sections that contain crossing planes. */
public final class TerrainFaceSplit {
    private static final int MAX_CANDIDATES = 8;
    private static final int MAX_FRAGMENTS = 1024;
    private static final int VERTEX_BYTES = 28, VERTICES_PER_QUAD = 4, INDICES_PER_QUAD = 6;
    private static final int QUAD_BYTES = VERTEX_BYTES * VERTICES_PER_QUAD;

    public record Raster(MeshData mesh, MeshData.SortState sorting) {}

    record IndexLayout(Plane plane, CompactVectorArray originalCentroids, int[] rasterFaces, int paddingFace) {
        int[] indices(int[] order, boolean enhanced) {
            if (enhanced) {
                for (int i = 0; i < order.length; i++) order[i] = rasterFaces[order[i]];
                return order;
            }
            // Both modes write into the same index allocation. Pad vanilla's shorter list with zero-area draws.
            int[] padded = Arrays.copyOf(order, rasterFaces.length);
            Arrays.fill(padded, order.length, padded.length, paddingFace);
            return padded;
        }
    }

    record SplitMesh(byte[] vertices, float[] sortingPositions, IndexLayout layout) {}

    private TerrainFaceSplit() {}

    public static @Nullable Raster expand(MeshData original, MeshData.SortState vanilla, ByteBufferBuilder target,
            TerrainTranslucency.Camera camera) {
        var geometry = TerrainTranslucency.of(vanilla);
        if (geometry == null || original.drawState().format() != DefaultVertexFormat.BLOCK) return null;
        var split = split(original.vertexBuffer(), geometry.positions(), vanilla.centroids());
        if (split == null) return null;

        MemoryUtil.memCopy(split.vertices, target.reserve(split.vertices.length), 0, split.vertices.length);
        int vertexCount = split.vertices.length / VERTEX_BYTES;
        var originalDraw = original.drawState();
        var draw = new MeshData.DrawState(originalDraw.format(), vertexCount, split.layout.rasterFaces.length * INDICES_PER_QUAD,
                originalDraw.primitiveTopology(), IndexType.least(vertexCount));
        var mesh = new MeshData(target.build(), draw);
        try {
            ((TerrainTranslucency.Owner)(Object)mesh).mcvulkanrt$translucency(new TerrainTranslucency(split.sortingPositions, split.layout));
            return new Raster(mesh, mesh.sortQuads(target, camera));
        } catch (RuntimeException | Error failure) {
            mesh.close();
            throw failure;
        }
    }

    static @Nullable SplitMesh split(ByteBuffer source, float[] positions, CompactVectorArray originalCentroids) {
        int count = positions.length / COORDINATES_PER_QUAD;
        var vertices = source.slice().order(ByteOrder.nativeOrder());
        int candidates = Math.min(count, MAX_CANDIDATES);
        for (int i = 0; i < candidates; i++) {
            int candidate = TerrainPlaneOrder.candidate(i, candidates, count);
            var plane = Plane.of(positions, candidate * COORDINATES_PER_QUAD);
            if (plane == null) continue;
            var mesh = trySplit(vertices, positions, originalCentroids, plane, candidate, count);
            if (mesh != null) return mesh;
        }
        return null;
    }

    private static @Nullable SplitMesh trySplit(ByteBuffer vertices, float[] positions, CompactVectorArray originalCentroids,
            Plane plane, int candidate, int count) {
        IntArrayList spanning = null;
        boolean crossesCandidate = false;
        int pivot = candidate * COORDINATES_PER_QUAD;
        for (int face = 0; face < count; face++) {
            int offset = face * COORDINATES_PER_QUAD;
            if (plane.side(positions, offset) != SPANNING) continue;
            if (!uniformLight(vertices, face * QUAD_BYTES)) return null;
            if (!crossesCandidate && boundsOverlap(positions, pivot, offset)) {
                var other = Plane.of(positions, offset);
                crossesCandidate = other != null && other.side(positions, pivot) == SPANNING;
            }
            if (spanning == null) spanning = new IntArrayList();
            spanning.add(face);
            if (spanning.size() > MAX_FRAGMENTS / 6) return null;
        }
        if (!crossesCandidate || spanning == null) return null;

        var fragments = new ArrayList<Vertex[]>();
        for (int face : spanning) {
            int start = face * QUAD_BYTES;
            Vertex a = Vertex.read(vertices, start), b = Vertex.read(vertices, start + VERTEX_BYTES);
            Vertex c = Vertex.read(vertices, start + 2 * VERTEX_BYTES), d = Vertex.read(vertices, start + 3 * VERTEX_BYTES);
            clipTriangle(plane, fragments, a, b, c);
            clipTriangle(plane, fragments, c, d, a);
        }

        // Preserve Minecraft's original indices and vertex attributes for the disabled setting.
        int activeCount = count - spanning.size() + fragments.size();
        if (activeCount <= count) return null;
        int[] activeFaces = new int[activeCount];
        float[] activePositions = new float[activeCount * COORDINATES_PER_QUAD];
        int active = 0, splitIndex = 0;
        for (int face = 0; face < count; face++) {
            if (splitIndex < spanning.size() && face == spanning.getInt(splitIndex)) {
                splitIndex++;
                continue;
            }
            activeFaces[active] = face;
            System.arraycopy(positions, face * COORDINATES_PER_QUAD, activePositions, active * COORDINATES_PER_QUAD, COORDINATES_PER_QUAD);
            active++;
        }

        int padding = count + fragments.size();
        var expanded = ByteBuffer.allocate((padding + 1) * QUAD_BYTES).order(ByteOrder.nativeOrder());
        expanded.put(vertices.duplicate());
        for (int piece = 0; piece < fragments.size(); piece++, active++) {
            activeFaces[active] = count + piece;
            int offset = active * COORDINATES_PER_QUAD;
            for (var vertex : fragments.get(piece)) {
                vertex.write(expanded);
                activePositions[offset++] = vertex.x;
                activePositions[offset++] = vertex.y;
                activePositions[offset++] = vertex.z;
            }
        }
        var paddingVertex = Vertex.read(vertices, 0);
        for (int i = 0; i < VERTICES_PER_QUAD; i++) paddingVertex.write(expanded);
        return new SplitMesh(expanded.array(), activePositions, new IndexLayout(plane, originalCentroids, activeFaces, padding));
    }

    private static boolean uniformLight(ByteBuffer vertices, int start) {
        int first = vertices.getInt(start + 24);
        for (int i = 1; i < VERTICES_PER_QUAD; i++) {
            if (first != vertices.getInt(start + i * VERTEX_BYTES + 24)) return false;
        }
        return true;
    }

    private static boolean boundsOverlap(float[] positions, int a, int b) {
        for (int axis = 0; axis < 3; axis++) {
            float aMin = Float.POSITIVE_INFINITY, aMax = Float.NEGATIVE_INFINITY;
            float bMin = Float.POSITIVE_INFINITY, bMax = Float.NEGATIVE_INFINITY;
            for (int vertex = axis; vertex < COORDINATES_PER_QUAD; vertex += 3) {
                aMin = Math.min(aMin, positions[a + vertex]);
                aMax = Math.max(aMax, positions[a + vertex]);
                bMin = Math.min(bMin, positions[b + vertex]);
                bMax = Math.max(bMax, positions[b + vertex]);
            }
            if (aMax < bMin || bMax < aMin) return false;
        }
        return true;
    }

    private static void clipTriangle(Plane plane, ArrayList<Vertex[]> fragments, Vertex a, Vertex b, Vertex c) {
        var triangle = new Vertex[]{a, b, c};
        float[] distances = {a.distance(plane), b.distance(plane), c.distance(plane)};
        Vertex[] intersections = new Vertex[3];
        for (int i = 0; i < 3; i++) {
            int next = (i + 1) % 3;
            if (distances[i] * distances[next] >= 0) continue;
            // Interpolate from the same endpoint on both triangles of a quad so their shared edge stays closed.
            int negative = distances[i] < 0 ? i : next;
            int positive = negative == i ? next : i;
            float t = distances[negative] / (distances[negative] - distances[positive]);
            intersections[i] = triangle[negative].interpolate(triangle[positive], t);
        }
        // Interpolate along the original two triangles so the split preserves their diagonal and UV mapping.
        for (int side = -1; side <= 1; side += 2) {
            Vertex[] polygon = new Vertex[4];
            int count = 0;
            for (int i = 0; i < 3; i++) {
                if (side * distances[i] >= 0) polygon[count++] = triangle[i];
                if (intersections[i] != null) polygon[count++] = intersections[i];
            }
            for (int i = 1; i + 1 < count; i++) {
                fragments.add(new Vertex[]{polygon[0], polygon[i], polygon[i + 1], polygon[i + 1]});
            }
        }
    }

    private record Vertex(float x, float y, float z, int rgba, float u, float v, int light) {
        static Vertex read(ByteBuffer buffer, int offset) {
            return new Vertex(buffer.getFloat(offset), buffer.getFloat(offset + 4), buffer.getFloat(offset + 8),
                    buffer.getInt(offset + 12), buffer.getFloat(offset + 16), buffer.getFloat(offset + 20), buffer.getInt(offset + 24));
        }

        void write(ByteBuffer buffer) { buffer.putFloat(x).putFloat(y).putFloat(z).putInt(rgba).putFloat(u).putFloat(v).putInt(light); }

        float distance(Plane plane) { return plane.distance(x, y, z); }

        Vertex interpolate(Vertex end, float t) {
            int color = 0;
            for (int channel = 0; channel < Integer.SIZE; channel += Byte.SIZE) {
                color |= Math.round(lerp((rgba >>> channel) & 255, (end.rgba >>> channel) & 255, t)) << channel;
            }
            return new Vertex(lerp(x, end.x, t), lerp(y, end.y, t), lerp(z, end.z, t), color,
                    lerp(u, end.u, t), lerp(v, end.v, t), light);
        }

        private static float lerp(float start, float end, float t) { return Math.fma(end - start, t, start); }
    }
}
