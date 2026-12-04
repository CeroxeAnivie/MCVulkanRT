package top.ceroxe.mcvulkanrt.terrain;

import it.unimi.dsi.fastutil.ints.IntArrays;
import org.jspecify.annotations.Nullable;
import top.ceroxe.mcvulkanrt.renderer.TranslucentQuadSorting;

/** Partitions a section into groups whose draw order can be decided by a separating face plane. */
final class TerrainPlaneOrder {
    static final int COORDINATES_PER_QUAD = 12;
    private static final int MAX_PARTITION_DEPTH = 12;
    private static final int MAX_PLANE_CANDIDATES = 4;
    static final float PLANE_TOLERANCE = 0.0001f;
    static final int COPLANAR = 1, SPANNING = 3;
    private static final int NEGATIVE = 0, POSITIVE = 2;

    private final float[] positions;
    private final int[] faces;
    private final Node root;

    TerrainPlaneOrder(float[] positions) {
        this(positions, null);
    }

    TerrainPlaneOrder(float[] positions, @Nullable Plane firstPlane) {
        this.positions = positions;
        faces = new int[positions.length / COORDINATES_PER_QUAD];
        for (int i = 0; i < faces.length; i++) faces[i] = i;
        root = partition(0, faces.length, 0, new int[faces.length], new byte[faces.length], firstPlane);
    }

    int[] order(TerrainTranslucency.Camera camera) {
        var sort = new Sort(camera, new int[faces.length], new float[faces.length], new TranslucentQuadSorting());
        root.emit(sort, 0);
        return sort.order;
    }

    boolean crossedPlane(TerrainTranslucency.Camera from, TerrainTranslucency.Camera to) {
        return root.crossedPlane(from, to);
    }

    private Node partition(int start, int end, int depth, int[] scratch, byte[] sides, @Nullable Plane firstPlane) {
        int count = end - start;
        if (count <= 1 || depth == MAX_PARTITION_DEPTH) return new Leaf(start, end);

        int candidates = Math.min(count, MAX_PLANE_CANDIDATES);
        for (int i = firstPlane == null ? 0 : -1; i < candidates; i++) {
            var plane = i < 0 ? firstPlane : Plane.of(positions, faces[start + candidate(i, candidates, count)] * COORDINATES_PER_QUAD);
            if (plane == null) continue;
            int negative = 0, coplanar = 0;
            boolean spanning = false;
            for (int index = start; index < end; index++) {
                int side = plane.side(positions, faces[index] * COORDINATES_PER_QUAD);
                if (side == SPANNING) {
                    spanning = true;
                    break;
                }
                sides[index] = (byte)side;
                if (side == NEGATIVE) negative++;
                else if (side == COPLANAR) coplanar++;
            }
            if (spanning) continue;
            // Only keep planes that partition whole quads. Unresolved groups retain distance ordering.
            if (coplanar == count) return new Leaf(start, end);

            int planeStart = start + negative;
            int planeEnd = planeStart + coplanar;
            int before = start, on = planeStart, after = planeEnd;
            for (int index = start; index < end; index++) {
                int target = switch (sides[index]) {
                    case NEGATIVE -> before++;
                    case COPLANAR -> on++;
                    default -> after++;
                };
                scratch[target] = faces[index];
            }
            System.arraycopy(scratch, start, faces, start, count);
            return new Branch(plane, partition(start, planeStart, depth + 1, scratch, sides, null),
                    new Leaf(planeStart, planeEnd), partition(planeEnd, end, depth + 1, scratch, sides, null));
        }
        return new Leaf(start, end);
    }

    static int candidate(int index, int candidates, int count) { return (2 * index + 1) * count / (2 * candidates); }

    private record Sort(TerrainTranslucency.Camera camera, int[] order, float[] distances, TranslucentQuadSorting decoder) {}

    private interface Node {
        int emit(Sort sort, int output);

        default boolean crossedPlane(TerrainTranslucency.Camera from, TerrainTranslucency.Camera to) { return false; }
    }

    private final class Leaf implements Node {
        private final int start, end;

        private Leaf(int start, int end) {
            this.start = start;
            this.end = end;
        }

        @Override public int emit(Sort sort, int output) {
            int count = end - start;
            System.arraycopy(faces, start, sort.order, output, count);
            if (count > 1) {
                var camera = sort.camera;
                for (int i = start; i < end; i++) {
                    int face = faces[i];
                    sort.distances[face] = sort.decoder.distanceSquared(positions, face * COORDINATES_PER_QUAD,
                            camera.x(), camera.y(), camera.z());
                }
                IntArrays.quickSort(sort.order, output, output + count, (a, b) -> {
                    int distanceOrder = Float.compare(sort.distances[b], sort.distances[a]);
                    return distanceOrder != 0 ? distanceOrder : Integer.compare(a, b);
                });
            }
            return output + count;
        }
    }

    private record Branch(Plane plane, Node negative, Node coplanar, Node positive) implements Node {
        @Override public int emit(Sort sort, int output) {
            boolean eyePositive = plane.positive(sort.camera);
            var far = eyePositive ? negative : positive;
            var near = eyePositive ? positive : negative;
            return near.emit(sort, coplanar.emit(sort, far.emit(sort, output)));
        }

        @Override public boolean crossedPlane(TerrainTranslucency.Camera from, TerrainTranslucency.Camera to) {
            return plane.positive(from) != plane.positive(to)
                    || negative.crossedPlane(from, to) || positive.crossedPlane(from, to);
        }
    }

    record Plane(float x, float y, float z, float offset) {
        static @Nullable Plane of(float[] vertices, int start) {
            float x = vertices[start], y = vertices[start + 1], z = vertices[start + 2];
            float ax = vertices[start + 3] - x, ay = vertices[start + 4] - y, az = vertices[start + 5] - z;
            float bx = vertices[start + 6] - x, by = vertices[start + 7] - y, bz = vertices[start + 8] - z;
            float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
            float length = (float)Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (!(length > 0) || !Float.isFinite(length)) return null;
            nx /= length;
            ny /= length;
            nz /= length;
            var plane = new Plane(nx, ny, nz, -(nx * x + ny * y + nz * z));
            return plane.side(vertices, start) == COPLANAR ? plane : null;
        }

        int side(float[] vertices, int start) {
            boolean negative = false, positive = false;
            for (int i = start; i < start + COORDINATES_PER_QUAD; i += 3) {
                float distance = distance(vertices[i], vertices[i + 1], vertices[i + 2]);
                negative |= distance < -PLANE_TOLERANCE;
                positive |= distance > PLANE_TOLERANCE;
            }
            if (negative && positive) return SPANNING;
            if (negative) return NEGATIVE;
            return positive ? POSITIVE : COPLANAR;
        }

        boolean positive(TerrainTranslucency.Camera camera) {
            return distance(camera.x(), camera.y(), camera.z()) >= 0;
        }

        float distance(float px, float py, float pz) { return x * px + y * py + z * pz + offset; }
    }
}
