package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.BitSet;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Section-local outward triangles grouped by one stable optical profile. */
public final class OpticalMediumMesh {
    private final String profileId;
    private final Medium medium;
    private final float[] positions;
    // Only present if repairing an RT vertex fan would move or retriangulate a host quad.
    private final float[] originalRasterQuads;
    private final int[] indices;
    private final int rasterIndexCount;
    private static final byte[] NO_INSETS = new byte[0];
    private final byte[] waterInsets;
    private final BitSet continuationFaces;
    private final OpticalMediumContainment containment;
    private final MeshAsset.Topology topology;

    public OpticalMediumMesh(String profileId, Medium medium, float[] positions, int[] indices) {
        this(profileId, medium, positions, indices, -1, NO_INSETS, new BitSet(), null, false);
    }

    private OpticalMediumMesh(String profileId, Medium medium, float[] positions, int[] indices, int rasterIndexCount, byte[] waterInsets, BitSet continuationFaces, float[] originalRasterQuads, boolean owned) {
        if (profileId == null || profileId.isBlank() || medium == null || positions == null || indices == null
                || positions.length % 3 != 0 || indices.length % 3 != 0) {
            throw new IllegalArgumentException("Invalid optical medium mesh");
        }
        this.profileId = profileId;
        this.medium = medium;
        this.positions = owned ? positions : positions.clone();
        this.indices = owned ? indices : indices.clone();
        this.originalRasterQuads = originalRasterQuads;
        this.rasterIndexCount = rasterIndexCount;
        this.waterInsets = waterInsets;
        this.continuationFaces = continuationFaces;
        topology = indices.length == 0 ? null : MeshAsset.Topology.adoptImmutableArrays(this.positions, this.indices);
        // Builder-owned boundaries are finalized by the section compiler. Resolve the
        // heavy closure check there and reuse it during render-thread admission.
        if (owned && topology != null) topology.isClosedManifold();
        containment = new OpticalMediumContainment(this.positions, this.indices);
    }

    public String profileId() { return profileId; }
    public Medium medium() { return medium; }
    public float[] positions() { return positions.clone(); }
    public int[] indices() { return indices.clone(); }
    public FloatBuffer positionView() { return FloatBuffer.wrap(positions).asReadOnlyBuffer(); }
    public IntBuffer indexView() { return IntBuffer.wrap(indices).asReadOnlyBuffer(); }
    public MeshAsset.Topology topology() {
        if (topology == null) throw new IllegalStateException("Empty optical boundary cannot be published");
        return topology;
    }
    public int triangleCount() { return indices.length / 3; }
    public boolean sameBoundary(OpticalMediumMesh other) {
        return this == other || (profileId.equals(other.profileId) && medium.equals(other.medium)
                && rasterIndexCount == other.rasterIndexCount && Arrays.equals(waterInsets, other.waterInsets) && continuationFaces.equals(other.continuationFaces)
                && Arrays.equals(indices, other.indices) && Arrays.equals(positions, other.positions)
                && Arrays.equals(originalRasterQuads, other.originalRasterQuads));
    }
    /** Source, containment index and exported mesh channels charged to a hidden boundary. */
    public long parkedPayloadBytes() {
        long source = (long) positions.length * Float.BYTES + (long) indices.length * Integer.BYTES;
        long waterFrames = profileId.equals("water") && rasterIndexCount() > 0 ? (long) positions.length * 3 * Float.BYTES : 0;
        return 2 * source + containment.indexBytes() + continuationFaces.size() / 8L + waterInsets.length
                + (long) triangleCount() * Long.BYTES + waterFrames
                + (originalRasterQuads == null ? 0L : (long) originalRasterQuads.length * Float.BYTES);
    }
    public void assignContinuationMaterial(long[] materials, long id) {
        for (int i = continuationFaces.nextSetBit(0); i >= 0; i = continuationFaces.nextSetBit(i + 1)) materials[i] = id;
    }
    public int rasterIndexCount() { return originalRasterQuads != null ? originalRasterQuads.length / 12 * 6 : rasterIndexCount < 0 ? indices.length : rasterIndexCount; }
    int rasterVertexCount() {
        return originalRasterQuads != null ? originalRasterQuads.length / 3
                : hasWaterSurfaceRange() ? rasterIndexCount / 6 * 4 : positions.length / 3;
    }
    void writeRasterIndices(IntBuffer out) {
        if (originalRasterQuads == null) { out.put(indices, 0, rasterIndexCount()); return; }
        for (int v=0; v<rasterVertexCount(); v+=4) out.put(v).put(v+1).put(v+2).put(v).put(v+2).put(v+3);
    }
    boolean hasWaterSurfaceRange() { return rasterIndexCount >= 0; }
    int waterTopVertices() { return (rasterIndexCount/6-waterInsets.length)*4; }

    /** Share the height gradient across coincident top corners. Walls keep their own geometric normal. */
    void writeInterfaceVertices(FloatBuffer out) {
        writeRasterPositions(out);
        int count = rasterVertexCount(), tops = hasWaterSurfaceRange() ? waterTopVertices() : 0;
        var first = new Long2IntOpenHashMap(tops);
        first.defaultReturnValue(-1);
        float[] slopes = new float[tops * 3];
        int[] corner = new int[tops];
        for (int v = 0; v < tops; v++) {
            int p = v * 3, q = (v & ~3) * 3;
            long key = ((long) Math.round(out.get(p) * 4096) << 42)
                    ^ ((long) Math.round(out.get(p + 1) * 4096) << 21)
                    ^ Math.round(out.get(p + 2) * 4096);
            int id = first.putIfAbsent(key, p);
            if (id < 0) id = p;
            corner[v] = id;
            // NW, SW, SE, NE. Each corner contributes its two incident edge slopes once.
            switch (v & 3) {
                case 0 -> { slopes[id] += out.get(q+1)-out.get(q+10); slopes[id+1] += out.get(q+1)-out.get(q+4); }
                case 1 -> { slopes[id] += out.get(q+4)-out.get(q+7); slopes[id+1] += out.get(q+1)-out.get(q+4); }
                case 2 -> { slopes[id] += out.get(q+4)-out.get(q+7); slopes[id+1] += out.get(q+10)-out.get(q+7); }
                case 3 -> { slopes[id] += out.get(q+1)-out.get(q+10); slopes[id+1] += out.get(q+10)-out.get(q+7); }
            }
            slopes[id+2]++;
        }
        for (int v = count - 1; v >= 0; v--) {
            int id = v < tops ? corner[v] : -1;
            for (int i = 2; i >= 0; i--) out.put(v*5+i, out.get(v*3+i));
            out.put(v*5+3, id < 0 ? 0 : slopes[id]/slopes[id+2]);
            out.put(v*5+4, id < 0 ? 0 : slopes[id+1]/slopes[id+2]);
        }
        out.position(count * 5);
    }

    /** Host polygon offsets affect the depth test only. The RT mesh must remain watertight. */
    void writeRasterPositions(FloatBuffer out) {
        float[] positions = originalRasterQuads != null ? originalRasterQuads : this.positions;
        if(!hasWaterSurfaceRange()){out.put(positions);return;}
        int p=waterTopVertices()*3;
        out.put(positions,0,p);
        final float inset=.001f; // FluidRenderer.tesselate, in blocks
        for(byte flags:waterInsets){
            int side=flags&~(WaterMediumGeometry.UP|WaterMediumGeometry.DOWN);
            float dx=side==WaterMediumGeometry.WEST?inset:side==WaterMediumGeometry.EAST?-inset:0;
            float dz=side==WaterMediumGeometry.NORTH?inset:side==WaterMediumGeometry.SOUTH?-inset:0;
            boolean middleTop=side==WaterMediumGeometry.NORTH||side==WaterMediumGeometry.EAST;
            for(int v=0;v<4;v++,p+=3){
                boolean top=side!=0&&(middleTop?(v==1||v==2):v>=2);
                float dy=top?((flags&WaterMediumGeometry.UP)!=0?-inset:0):((flags&WaterMediumGeometry.DOWN)!=0?inset:0);
                out.put(positions[p]+dx).put(positions[p+1]+dy).put(positions[p+2]+dz);
            }
        }
    }

    /**
     * Tests the closed, oriented geometry in section-local coordinates without allocating.
     * On a surface, ownership is the limit from +X, then +Z, then +Y, in decreasing priority.
     * In particular, axis-aligned section caps include the minimum and exclude the maximum.
     */
    public boolean contains(float localX, float localY, float localZ) {
        return containment.contains(localX, localY, localZ);
    }

    static final class Builder {
        // The compiler reuses a worker across sections. Keep scratch for ordinary
        // boundaries and leave unusually large boundaries to a one-shot allocation.
        private static final int MAX_RETAINED_CORNERS = 8192;
        private static final int INITIAL_POSITION_VALUES = 96, INITIAL_INDICES = 48, INITIAL_OWNERS = 8;
        private static final ThreadLocal<TangencyScratch> TANGENCY_SCRATCH =
                ThreadLocal.withInitial(() -> new TangencyScratch(256));

        private static final class TangencyScratch {
            final Long2IntOpenHashMap positionIds;
            final int[] ids, fans, nextEdge, firstFan;

            TangencyScratch(int capacity) {
                positionIds = new Long2IntOpenHashMap(capacity);
                positionIds.defaultReturnValue(-1);
                ids = new int[capacity];
                fans = new int[capacity];
                nextEdge = new int[capacity];
                firstFan = new int[capacity];
            }
        }

        private static TangencyScratch tangencyScratch(int corners) {
            if (corners > MAX_RETAINED_CORNERS) return new TangencyScratch(corners);
            var scratch = TANGENCY_SCRATCH.get();
            if (scratch.ids.length < corners) {
                scratch = new TangencyScratch(Integer.highestOneBit(corners - 1) << 1);
                TANGENCY_SCRATCH.set(scratch);
            }
            return scratch;
        }

        private float[] positions = new float[INITIAL_POSITION_VALUES];
        private float[] originalRasterQuads;
        private void preserveRasterQuads() {
            if (originalRasterQuads == null) {
                int count=rasterIndexCount<0?vertices:rasterIndexCount/6*4;
                originalRasterQuads=Arrays.copyOf(positions,count*3);
            }
        }
        private int[] indices = new int[INITIAL_INDICES];
        private int[] owners = new int[INITIAL_OWNERS];
        private int vertices;
        private int indexCount;
        private int rasterIndexCount = -1;
        private ByteArrayList waterInsets;
        private BitSet continuationFaces = new BitSet();
        private int owner;

        /** Reuse unpublished staging storage. build() publishes only independent snapshots. */
        void reset() {
            vertices = indexCount = owner = 0;
            rasterIndexCount = -1;
            originalRasterQuads = null;
            if (positions.length > MAX_RETAINED_CORNERS * 3) positions = new float[INITIAL_POSITION_VALUES];
            if (indices.length > MAX_RETAINED_CORNERS / 4 * 6) indices = new int[INITIAL_INDICES];
            if (owners.length > MAX_RETAINED_CORNERS / 4) owners = new int[INITIAL_OWNERS];
            if (waterInsets != null) {
                if (waterInsets.elements().length > MAX_RETAINED_CORNERS / 4) waterInsets = null;
                else waterInsets.clear();
            }
            if (continuationFaces.size() > MAX_RETAINED_CORNERS / 2) continuationFaces = new BitSet();
            else continuationFaces.clear();
        }

        void cell(int x, int y, int z) {
            owner = x | z << 6 | y << 12;
        }

        void face(float ax, float ay, float az, float bx, float by, float bz,
                float cx, float cy, float cz, float dx, float dy, float dz) {
            ensure(4, 6);
            int first = vertices;
            int quad = first >>> 2;
            if (quad == owners.length) owners = Arrays.copyOf(owners, quad * 2);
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
        void endWaterSurfaceRange() { rasterIndexCount = indexCount; }
        void waterRasterInset(int flags) {
            if(waterInsets==null) waterInsets=new ByteArrayList();
            waterInsets.add((byte)flags);
        }
        void markNextFaceAsContinuation() { continuationFaces.set(indexCount / 3, indexCount / 3 + 2); }

        private void ensure(int vertexCount, int triangleIndices) {
            int neededVertices = (vertices + vertexCount) * 3;
            if (neededVertices > positions.length) positions = Arrays.copyOf(positions, Math.max(neededVertices, positions.length * 2));
            int neededIndices = indexCount + triangleIndices;
            if (neededIndices > indices.length) indices = Arrays.copyOf(indices, Math.max(neededIndices, indices.length * 2));
        }

        OpticalMediumMesh build(String id, Medium medium) {
            // A single occupied cell cannot pinch against itself.
            for (int quad = 1; quad < (vertices >>> 2); quad++) {
                if (owners[quad] == owners[0]) continue;
                separateTangencies();
                break;
            }
            return new OpticalMediumMesh(id, medium, Arrays.copyOf(positions, vertices * 3),
                    Arrays.copyOf(indices, indexCount), rasterIndexCount, waterInsets==null?NO_INSETS:waterInsets.toByteArray(), (BitSet) continuationFaces.clone(), originalRasterQuads, true);
        }

        private void separateTangencies() {
            // The API welds exact coordinates. Link face corners through their actual surface
            // edges, not through zero-area contacts, then nudge only separate vertex fans.
            int count = vertices;
            float[] points = positions;
            var scratch = tangencyScratch(count);
            var positionIds = scratch.positionIds;
            positionIds.clear();
            int[] ids = scratch.ids, fans = scratch.fans, nextEdge = scratch.nextEdge;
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
            int[] firstFan = scratch.firstFan;
            Arrays.fill(firstFan, 0, count, -1);
            for (int i = 0; i < count; i++) {
                int root = root(fans, i), at = ids[i];
                if (firstFan[at] == -1) firstFan[at] = root;
                else if (firstFan[at] != root) firstFan[at] = -2;
            }
            for (int i = 0; i < count; i++) {
                if (firstFan[ids[i]] != -2) continue;
                preserveRasterQuads();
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
            preserveRasterQuads();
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
            if (continuationFaces.get(offset / 3)) {
                int first = indexCount / 3;
                continuationFaces.set(first, first + (ab != 0 && bc != 0 ? 2 : 1));
            }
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
