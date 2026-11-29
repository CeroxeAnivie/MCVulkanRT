package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.BitSet;
import net.minecraft.core.Direction;
import top.ceroxe.rt.renderer.api.Medium;

/** Section-local outward triangles grouped by one stable optical profile. */
public final class OpticalMediumMesh {
    private final String profileId;
    private final Medium medium;
    private final float[] positions;
    private final int[] indices;
    private final int[] interfaceIndices;
    private final byte[] rasterFaces;
    private final OpticalMediumContainment containment;

    public OpticalMediumMesh(String profileId, Medium medium, float[] positions, int[] indices) {
        this(profileId, medium, positions, indices, null, null, false);
    }

    private OpticalMediumMesh(String profileId, Medium medium, float[] positions, int[] indices,
            int[] interfaceIndices, byte[] rasterFaces, boolean owned) {
        if (profileId == null || profileId.isBlank() || medium == null || positions == null || indices == null
                || positions.length % 3 != 0 || indices.length % 3 != 0) {
            throw new IllegalArgumentException("Invalid optical medium mesh");
        }
        this.profileId = profileId;
        this.medium = medium;
        this.positions = owned ? positions : positions.clone();
        this.indices = owned ? indices : indices.clone();
        this.interfaceIndices = interfaceIndices == null ? this.indices : interfaceIndices;
        this.rasterFaces = rasterFaces;
        for (int index : this.indices) {
            if (index < 0 || index >= positions.length / 3) throw new IllegalArgumentException("Invalid triangle index");
        }
        containment = new OpticalMediumContainment(this.positions, this.indices);
    }

    public String profileId() { return profileId; }
    public Medium medium() { return medium; }
    public float[] positions() { return positions.clone(); }
    public int[] indices() { return indices.clone(); }
    public FloatBuffer positionView() { return FloatBuffer.wrap(positions).asReadOnlyBuffer(); }
    public IntBuffer indexView() { return IntBuffer.wrap(indices).asReadOnlyBuffer(); }
    IntBuffer interfaceIndexView() { return IntBuffer.wrap(interfaceIndices).asReadOnlyBuffer(); }
    int interfaceTriangleCount() { return interfaceIndices.length / 3; }
    boolean hasRasterFaces() { return rasterFaces != null; }
    int rasterVertexCount() { return rasterFaces.length * 4; }
    int rasterFace(int vertex) { return rasterFaces[vertex >>> 2]; }
    public int triangleCount() { return indices.length / 3; }

    /**
     * Tests the closed, oriented geometry in section-local coordinates without allocating.
     * On a surface, ownership is the limit from +X, then +Z, then +Y, in decreasing priority.
     * In particular, axis-aligned section caps include the minimum and exclude the maximum.
     */
    public boolean contains(float localX, float localY, float localZ) {
        return containment.contains(localX, localY, localZ);
    }

    static final class Builder {
        private float[] positions = new float[96];
        private int[] indices = new int[48];
        private int[] owners = new int[8];
        private int vertices;
        private int indexCount;
        private int owner;
        private BitSet hiddenFaces;
        private byte[] rasterFaces;

        Builder() {}
        Builder(boolean water) { if (water) rasterFaces = new byte[owners.length]; }

        void cell(int x, int y, int z) {
            owner = x | z << 6 | y << 12;
        }

        void face(Direction face, boolean visible, float ax, float ay, float az, float bx, float by, float bz,
                float cx, float cy, float cz, float dx, float dy, float dz) {
            ensure(4, 6);
            int first = vertices;
            int quad = first >>> 2;
            if (!visible) {
                if (hiddenFaces == null) hiddenFaces = new BitSet();
                hiddenFaces.set(quad);
            }
            if (quad == owners.length) {
                owners = Arrays.copyOf(owners, quad * 2);
                if (rasterFaces != null) rasterFaces = Arrays.copyOf(rasterFaces, owners.length);
            }
            if (rasterFaces != null) rasterFaces[quad] = switch (face) {
                case DOWN -> 0;
                case UP -> 1;
                case NORTH -> 2;
                case SOUTH -> 3;
                case WEST -> 4;
                case EAST -> 5;
            };
            owners[quad] = owner;
            vertex(ax, ay, az); vertex(bx, by, bz); vertex(cx, cy, cz); vertex(dx, dy, dz);
            indices[indexCount++] = first; indices[indexCount++] = first + 1; indices[indexCount++] = first + 2;
            indices[indexCount++] = first; indices[indexCount++] = first + 2; indices[indexCount++] = first + 3;
        }

        private void vertex(float x, float y, float z) {
            int at = vertices++ * 3;
            positions[at] = x; positions[at + 1] = y; positions[at + 2] = z;
        }

        boolean isEmpty() { return indexCount == 0; }

        private void ensure(int vertexCount, int triangleIndices) {
            int neededVertices = (vertices + vertexCount) * 3;
            if (neededVertices > positions.length) positions = Arrays.copyOf(positions, Math.max(neededVertices, positions.length * 2));
            int neededIndices = indexCount + triangleIndices;
            if (neededIndices > indices.length) indices = Arrays.copyOf(indices, Math.max(neededIndices, indices.length * 2));
        }

        OpticalMediumMesh build(String id, Medium medium) {
            // Raster quads keep their own face direction. RT-only edge splits can share a
            // midpoint across two faces; that midpoint has no single raster inset direction.
            int[] visible = null;
            byte[] faces = null;
            if (rasterFaces != null) {
                int quads = vertices >>> 2;
                faces = Arrays.copyOf(rasterFaces, quads);
                visible = new int[(quads - (hiddenFaces == null ? 0 : hiddenFaces.cardinality())) * 6];
                if (hiddenFaces == null) {
                    System.arraycopy(indices, 0, visible, 0, visible.length);
                } else {
                    int offset = 0;
                    for (int first = hiddenFaces.nextClearBit(0); first < quads;) {
                        int hidden = hiddenFaces.nextSetBit(first);
                        int end = hidden < 0 ? quads : hidden;
                        int length = (end - first) * 6;
                        System.arraycopy(indices, first * 6, visible, offset, length);
                        offset += length;
                        first = hiddenFaces.nextClearBit(end);
                    }
                }
            }
            // A single occupied cell cannot pinch against itself.
            for (int quad = 1; quad < (vertices >>> 2); quad++) {
                if (owners[quad] == owners[0]) continue;
                separateTangencies();
                break;
            }
            return new OpticalMediumMesh(id, medium, Arrays.copyOf(positions, vertices * 3),
                    Arrays.copyOf(indices, indexCount), visible, faces, true);
        }

        private void separateTangencies() {
            // The API welds exact coordinates. Link face corners through their actual surface
            // edges, not through zero-area contacts, then nudge only separate vertex fans.
            int count = vertices;
            float[] points = positions;
            var positionIds = new Long2IntOpenHashMap(count);
            positionIds.defaultReturnValue(-1);
            int[] ids = new int[count], fans = new int[count], nextEdge = new int[count];
            for (int i = 0; i < count; i++) {
                int p = i * 3;
                long key = positionKey(points[p], points[p + 1], points[p + 2]);
                int previous = positionIds.get(key);
                while (previous != -1 && !samePosition(points, p, previous * 3)) {
                    key = mix(key + 0x9e3779b97f4a7c15L);
                    previous = positionIds.get(key);
                }
                if (previous == -1) {
                    positionIds.put(key, i);
                    ids[i] = i;
                } else {
                    ids[i] = previous;
                }
                fans[i] = i;
            }
            var edges = new Long2IntOpenHashMap(count / 2);
            edges.defaultReturnValue(-1);
            for (int i = 0; i < count; i++) {
                int a = ids[i], b = ids[nextCorner(i)];
                long edge = (long) Math.min(a, b) << 32 | Math.max(a, b);
                nextEdge[i] = edges.put(edge, i);
            }
            IntArrayList contactEdges = null;
            for (int edge : edges.values()) {
                int second = nextEdge[edge];
                if (second == -1) continue;
                if (nextEdge[second] == -1) {
                    joinEdge(fans, edge, second);
                    continue;
                }
                // At a checkerboard edge, pair the two sides of each occupied wedge.
                if (contactEdges == null) contactEdges = new IntArrayList();
                contactEdges.add(edge);
                for (int a = edge; a != -1; a = nextEdge[a]) {
                    for (int b = nextEdge[a]; b != -1; b = nextEdge[b]) {
                        if (opposingWedge(a, b, ids)) {
                            joinEdge(fans, a, b);
                        }
                    }
                }
            }
            int[] firstFan = new int[count];
            Arrays.fill(firstFan, -1);
            for (int i = 0; i < count; i++) {
                int root = root(fans, i), at = ids[i];
                if (firstFan[at] == -1) firstFan[at] = root;
                else if (firstFan[at] != root) firstFan[at] = -2;
            }
            for (int i = 0; i < count; i++) {
                if (firstFan[ids[i]] != -2) continue;
                int cell = owners[root(fans, i) >>> 2], p = i * 3;
                points[p] = inset(points[p], center(cell & 63));
                points[p + 1] = inset(points[p + 1], (cell >>> 12) + .5f);
                points[p + 2] = inset(points[p + 2], center((cell >>> 6) & 63));
            }
            if (contactEdges != null) splitCoincidentEdges(contactEdges, ids, nextEdge, count);
        }

        private boolean opposingWedge(int a, int b, int[] ids) {
            return owners[a >>> 2] == owners[b >>> 2] && ids[a] == ids[nextCorner(b)];
        }

        private void splitCoincidentEdges(IntArrayList contacts, int[] ids, int[] nextEdge, int count) {
            // Alternating wedges can meet again at both ends. In that case the distinct
            // topological edges still weld to one straight segment without a midpoint.
            int[] midpoint = null;
            for (int i = 0; i < contacts.size(); i++) {
                int edge = contacts.getInt(i), end = nextCorner(edge);
                for (int other = nextEdge[edge]; other != -1; other = nextEdge[other]) {
                    if (owners[edge >>> 2] == owners[other >>> 2]) continue;
                    boolean reversed = ids[edge] != ids[other];
                    int otherStart = reversed ? nextCorner(other) : other;
                    int otherEnd = reversed ? other : nextCorner(other);
                    if (!samePosition(positions, edge * 3, otherStart * 3)
                            || !samePosition(positions, end * 3, otherEnd * 3)) continue;
                    if (midpoint == null) midpoint = new int[count];
                    splitWedge(edge, edge, ids, nextEdge, midpoint);
                    splitWedge(edge, other, ids, nextEdge, midpoint);
                    break;
                }
            }
            if (midpoint == null) return;
            for (int a = 0, offset = 0; a < count; a += 4, offset += 6) {
                splitTriangle(offset, a, a + 1, a + 2, midpoint[a], midpoint[a + 1]);
                splitTriangle(offset + 3, a + 2, a + 3, a, midpoint[a + 2], midpoint[a + 3]);
            }
        }

        private void splitWedge(int head, int edge, int[] ids, int[] nextEdge, int[] midpoint) {
            int end = nextCorner(edge) * 3, start = edge * 3, owner = owners[edge >>> 2];
            ensure(1, 0);
            int middle = vertices;
            vertex(inset((positions[start] + positions[end]) * .5f, center(owner & 63)),
                    inset((positions[start + 1] + positions[end + 1]) * .5f, (owner >>> 12) + .5f),
                    inset((positions[start + 2] + positions[end + 2]) * .5f, center((owner >>> 6) & 63)));
            // The twin can precede this edge in the linked list, so start at the group head.
            midpoint[edge] = middle;
            for (int other = head; other != -1; other = nextEdge[other]) {
                if (other != edge && opposingWedge(edge, other, ids)) {
                    midpoint[other] = middle;
                    break;
                }
            }
        }

        private void splitTriangle(int offset, int a, int b, int c, int ab, int bc) {
            if (ab == 0 && bc == 0) return;
            ensure(0, ab != 0 && bc != 0 ? 6 : 3);
            if (ab == 0) {
                triangle(offset, a, b, bc);
                triangle(indexCount, a, bc, c);
            } else {
                triangle(offset, a, ab, c);
                triangle(indexCount, ab, b, bc == 0 ? c : bc);
                if (bc != 0) {
                    indexCount += 3;
                    triangle(indexCount, ab, bc, c);
                }
            }
            indexCount += 3;
        }

        private void triangle(int offset, int a, int b, int c) {
            indices[offset] = a;
            indices[offset + 1] = b;
            indices[offset + 2] = c;
        }

        private static float center(int cell) {
            return cell / 3 + switch (cell % 3) { case 0 -> 7 / 32f; case 1 -> .5f; default -> 25 / 32f; };
        }

        private static long positionKey(float x, float y, float z) {
            long key = (Float.floatToIntBits(x == 0 ? 0 : x) * 0x9e3779b97f4a7c15L)
                    ^ Long.rotateLeft(Float.floatToIntBits(y == 0 ? 0 : y) * 0xc2b2ae3d27d4eb4fL, 21)
                    ^ Long.rotateLeft(Float.floatToIntBits(z == 0 ? 0 : z) * 0x165667b19e3779f9L, 43);
            return mix(key);
        }

        private static long mix(long value) {
            value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
            value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
            return value ^ (value >>> 31);
        }

        private static boolean samePosition(float[] points, int a, int b) {
            return points[a] == points[b] && points[a + 1] == points[b + 1] && points[a + 2] == points[b + 2];
        }

        private static float inset(float coordinate, float center) {
            if (coordinate == 0 || coordinate == 16 || coordinate == center) return coordinate;
            return coordinate + Math.copySign(1 / 65536f, center - coordinate);
        }

        private static int nextCorner(int corner) { return (corner & ~3) | ((corner + 1) & 3); }

        private static void joinEdge(int[] fans, int a, int b) {
            union(fans, a, nextCorner(b));
            union(fans, b, nextCorner(a));
        }

        private static void union(int[] fans, int a, int b) {
            int first = root(fans, a), second = root(fans, b);
            if (first == second) return;
            // Keep the minimum corner as the fan root. Tangency offsets then use one
            // deterministic owner for every face incident to that vertex, even across cells.
            if (first < second) fans[second] = first;
            else fans[first] = second;
        }

        private static int root(int[] fans, int corner) {
            while (fans[corner] != corner) {
                fans[corner] = fans[fans[corner]];
                corner = fans[corner];
            }
            return corner;
        }
    }
}
