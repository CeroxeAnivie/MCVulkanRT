package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicLong;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/** An owned CPU copy; no MeshData, native memory or GPU resource escapes compilation. */
public final class TerrainMesh {
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private static final int[] QUAD_INDICES = {0, 1, 2, 2, 3, 0};
    public final long id = NEXT_ID.incrementAndGet();
    private final byte[] vertices;
    private final int[] indices;
    private final TerrainVertexFrames frames;
    public final int vertexCount;
    public final boolean cutout;
    public final ChunkSectionLayer layer;
    public final float minX, minY, minZ, maxX, maxY, maxZ;
    // Render-thread caches live with the immutable source, avoiding a global map retaining chunks.
    private TerrainFrame.Section selected, fading;
    AtlasReader.MeshTiles atlasTiles;

    private TerrainMesh(byte[] vertices, int[] indices, int vertexCount, ChunkSectionLayer layer,int[] normals) {
        this.vertices = vertices;
        this.indices = indices;
        this.vertexCount = vertexCount;
        this.layer = java.util.Objects.requireNonNull(layer);
        this.cutout = layer == ChunkSectionLayer.CUTOUT;
        var data = ByteBuffer.wrap(vertices).order(ByteOrder.LITTLE_ENDIAN);
        frames=TerrainVertexFrames.prepare(data,vertexCount,indexCount(),this::index,normals);
        float x0 = Float.POSITIVE_INFINITY, y0 = x0, z0 = x0;
        float x1 = Float.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        for (int i = 0; i < vertexCount; i++) {
            int p = i * 28;
            float x = data.getFloat(p), y = data.getFloat(p + 4), z = data.getFloat(p + 8);
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); z0 = Math.min(z0, z);
            x1 = Math.max(x1, x); y1 = Math.max(y1, y); z1 = Math.max(z1, z);
        }
        minX = x0; minY = y0; minZ = z0; maxX = x1; maxY = y1; maxZ = z1;
    }

    public static TerrainMesh copy(MeshData mesh, ChunkSectionLayer layer) {
        return copy(mesh, layer, mesh instanceof TerrainAlbedo.Mesh colors ? colors.mcvulkanrt$takeAlbedo() : null);
    }
    static TerrainMesh copy(MeshData mesh, ChunkSectionLayer layer, int[] quadTints) {
        return copy(mesh,layer,quadTints,mesh instanceof TerrainFaceCopies.Mesh faces?faces.mcvulkanrt$takeBackFaces():null);
    }
    static TerrainMesh copy(MeshData mesh,ChunkSectionLayer layer,int[] quadTints,int[] backFaces) {
        var state = mesh.drawState();
        if (state.format().getVertexSize() != 28 || state.primitiveTopology() != PrimitiveTopology.QUADS) {
            throw new IllegalArgumentException("Unsupported terrain vertex layout/topology");
        }
        int count = state.vertexCount();
        if (count < 0 || count % 4 != 0 || state.indexCount() != count / 4 * 6) {
            throw new IllegalArgumentException("Invalid quad counts");
        }
        byte[] vertices = new byte[Math.multiplyExact(count, 28)];
        ByteBuffer source = mesh.vertexBuffer().duplicate();
        if (source.remaining() != vertices.length) throw new IllegalArgumentException("Invalid vertex byte count");
        source.get(vertices);
        TerrainAlbedo.apply(ByteBuffer.wrap(vertices).order(ByteOrder.LITTLE_ENDIAN), count, quadTints);
        int[] indices = null;
        if (mesh.indexBuffer() != null) {
            indices = new int[state.indexCount()];
            ByteBuffer ib = mesh.indexBuffer().duplicate().order(ByteOrder.nativeOrder());
            for (int i = 0; i < indices.length; i++) {
                indices[i] = state.indexType().bytes == 2 ? Short.toUnsignedInt(ib.getShort()) : ib.getInt();
                if (indices[i] < 0 || indices[i] >= count) throw new IllegalArgumentException("Invalid terrain index");
            }
        }
        if(backFaces!=null&&backFaces.length!=0) {
            int[] nativeIndices=indices;
            indices=TerrainFaceCopies.indices(ByteBuffer.wrap(vertices),count,state.indexCount(),
                    i->nativeIndices==null?i/6*4+QUAD_INDICES[i%6]:nativeIndices[i],backFaces);
        }
        return new TerrainMesh(vertices, indices, count, layer,
                mesh instanceof TerrainVertexFrames.Mesh normals ? normals.mcvulkanrt$takeNormals() : null);
    }
    public static TerrainMesh copy(MeshData mesh, boolean cutout) {
        return copy(mesh, cutout ? ChunkSectionLayer.CUTOUT : ChunkSectionLayer.SOLID);
    }

    public ByteBuffer vertices() { return ByteBuffer.wrap(vertices).asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN); }
    /** Recompiling an unchanged native section must not create a second API upload/BLAS. */
    public boolean sameContent(TerrainMesh other) {
        return this==other || other!=null&&layer==other.layer&&vertexCount==other.vertexCount
                &&java.util.Arrays.equals(vertices,other.vertices)&&java.util.Arrays.equals(indices,other.indices)&&frames.sameNormals(other.frames);
    }
    /** Exact renderer attributes except lightmap, which has an independent typed baseline channel. */
    public boolean sameRtxptContent(TerrainMesh other) {
        if(this==other) return true;
        if(other==null || layer!=other.layer || vertexCount!=other.vertexCount
                || !java.util.Arrays.equals(indices,other.indices)||!frames.sameNormals(other.frames)) return false;
        for(int base=0;base<vertices.length;base+=28)
            if(java.util.Arrays.mismatch(vertices,base,base+24,other.vertices,base,base+24)>=0) return false;
        return true;
    }
    public TerrainFrame.Section section(int x, int y, int z, float visibility) {
        var cached = visibility == 1f ? selected : fading;
        if (cached == null || cached.x() != x || cached.y() != y || cached.z() != z || cached.visibility() != visibility) {
            cached = new TerrainFrame.Section(this, x, y, z, visibility);
            if (visibility == 1f) selected = cached; else fading = cached;
        }
        return cached;
    }
    /** Native BLOCK QUADS were validated before RT-only back-face copies were omitted. */
    public int rasterIndexCount() { return vertexCount/4*6; }
    public int indexCount() { return indices==null?vertexCount/4*6:indices.length; }
    public int index(int i) {
        java.util.Objects.checkIndex(i, indexCount());
        return indices == null ? i / 6 * 4 + QUAD_INDICES[i % 6] : indices[i];
    }
    public TerrainVertexFrames frames(){return frames;}
    /** Source and prepared section-worker arrays; excludes object headers, API geometry and GPU storage. */
    public long ownedArrayBytes() { return vertices.length + (indices == null ? 0L : indices.length * 4L)+frames.bytes(); }
}
