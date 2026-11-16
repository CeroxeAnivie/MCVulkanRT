package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import top.ceroxe.rt.renderer.api.MeshAsset;
import java.util.concurrent.atomic.AtomicLong;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.MeshData;

/** An owned CPU copy; no MeshData, native memory or GPU resource escapes compilation. */
public final class TerrainMesh {
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private static final int[] QUAD_INDICES = {0, 1, 2, 2, 3, 0};
    public final long id = NEXT_ID.incrementAndGet();
    private final byte[] vertices;
    private final float[] sharedPositions;
    private final int[] packedLight;
    private final int[] indices;
    private final int vertexStride;
    private final TerrainVertexFrames frames;
    /** Negative filter only: matching values always require an exact comparison. */
    public final int shadowFingerprint;
    public final int vertexCount;
    public final boolean cutout;
    public final net.minecraft.client.renderer.chunk.ChunkSectionLayer layer;
    public final float minX, minY, minZ, maxX, maxY, maxZ;
    // Render-thread caches live with the immutable source, avoiding a global map retaining chunks.
    private TerrainFrame.Section selected, fading;

    private TerrainMesh(byte[] vertices, int[] indices, int vertexCount, net.minecraft.client.renderer.chunk.ChunkSectionLayer layer, TerrainVertexFrames.Capture normals, int vertexStride) {
        this.vertices = vertices;
        this.sharedPositions=null;this.packedLight=null;
        this.vertexStride = vertexStride;
        this.indices = indices;
        this.vertexCount = vertexCount;
        this.layer = layer;
        this.cutout = layer == net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT;
        var data = ByteBuffer.wrap(vertices).order(ByteOrder.LITTLE_ENDIAN);
        frames = normals == null ? TerrainVertexFrames.EMPTY : normals.finishTerrain(data, vertexCount, indices == null, vertexStride);
        int fingerprint=vertexCount;
        float x0 = Float.POSITIVE_INFINITY, y0 = x0, z0 = x0;
        float x1 = Float.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        for (int i = 0; i < vertexCount; i++) {
            int p = i * vertexStride;
            float x = data.getFloat(p), y = data.getFloat(p + 4), z = data.getFloat(p + 8);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(x);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(y);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(z);
            // Hash the exported value: custom lightmap inputs above 240 clamp
            // identically and must still reach the exact comparison.
            int light=data.getInt(p+vertexStride-4);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((light&65535)/240f,0f,1f));
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((light>>>16)/240f,0f,1f));
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); z0 = Math.min(z0, z);
            x1 = Math.max(x1, x); y1 = Math.max(y1, y); z1 = Math.max(z1, z);
        }
        shadowFingerprint=fingerprint;
        minX = x0; minY = y0; minZ = z0; maxX = x1; maxY = y1; maxZ = z1;
    }

    private TerrainMesh(float[] positions,int[] light,int[] indices,int count,TerrainVertexFrames.Capture normals){
        this.vertices=null;this.sharedPositions=positions;this.packedLight=light;this.indices=indices;
        vertexStride=16;vertexCount=count;layer=net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID;cutout=false;
        frames=normals==null?TerrainVertexFrames.EMPTY:normals.finishTerrain(positions,count,indices==null);
        int fingerprint=count;
        float x0=Float.POSITIVE_INFINITY,y0=x0,z0=x0,x1=Float.NEGATIVE_INFINITY,y1=x1,z1=x1;
        for(int vertex=0;vertex<count;vertex++){
            int first=vertex*3;float x=positions[first],y=positions[first+1],z=positions[first+2];
            fingerprint=31*fingerprint+Float.floatToRawIntBits(x);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(y);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(z);
            int value=light[vertex];
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((value&65535)/240f,0f,1f));
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((value>>>16)/240f,0f,1f));
            x0=Math.min(x0,x);y0=Math.min(y0,y);z0=Math.min(z0,z);
            x1=Math.max(x1,x);y1=Math.max(y1,y);z1=Math.max(z1,z);
        }
        shadowFingerprint=fingerprint;minX=x0;minY=y0;minZ=z0;maxX=x1;maxY=y1;maxZ=z1;
    }
    /** One immutable position owner is shared by compilation and the admitted API asset. */
    public boolean sharesOpaquePositions(){return sharedPositions!=null;}
    public FloatBuffer shadowPositions(){return FloatBuffer.wrap(sharedPositions).asReadOnlyBuffer();}
    public float shadowLight(int vertex,int axis){return Math.clamp(((packedLight[vertex]>>>(axis*16))&65535)/240f,0f,1f);}
    public boolean sameOpaqueVertices(TerrainMesh other){
        return sharedPositions!=null&&other.sharedPositions!=null&&Arrays.equals(packedLight,other.packedLight)
                &&MemorySegment.ofArray(sharedPositions).mismatch(MemorySegment.ofArray(other.sharedPositions))==-1;
    }
    public MeshAsset shadowAsset(long residentId,int[] exportedIndices,long[] materials){
        if(sharedPositions==null)throw new IllegalStateException("Terrain positions are not canonical opaque storage");
        float[] light=new float[vertexCount*2];
        for(int vertex=0;vertex<vertexCount;vertex++){
            light[vertex*2]=shadowLight(vertex,0);light[vertex*2+1]=shadowLight(vertex,1);
        }
        return frames.adoptMesh(residentId,sharedPositions,new float[0],light,new int[0],exportedIndices,materials);
    }

    public static TerrainMesh copy(MeshData mesh, boolean cutout) {
        return copy(mesh,cutout?net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT:net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID);
    }
    public static TerrainMesh copy(MeshData mesh, net.minecraft.client.renderer.chunk.ChunkSectionLayer layer) {
        var state = mesh.drawState();
        if (state.format().getVertexSize() != 28 || state.primitiveTopology() != PrimitiveTopology.QUADS) {
            throw new IllegalArgumentException("Unsupported terrain vertex layout/topology");
        }
        int count = state.vertexCount();
        if (count < 0 || count % 4 != 0 || state.indexCount() != count / 4 * 6) {
            throw new IllegalArgumentException("Invalid quad counts");
        }
        ByteBuffer source = mesh.vertexBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        if (source.remaining() != Math.multiplyExact(count, 28)) throw new IllegalArgumentException("Invalid vertex byte count");
        // Raster retains the original BLOCK buffer. Opaque shadow casters need only xyz and the lightmap.
        int stride = layer == net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID ? 16 : 28;
        byte[] vertices=stride==28?new byte[Math.multiplyExact(count,stride)]:null;
        float[] positions=stride==16?new float[Math.multiplyExact(count,3)]:null;
        int[] light=stride==16?new int[count]:null;
        if(vertices!=null)source.get(vertices);
        else {
            int base=source.position();
            for(int vertex=0;vertex<count;vertex++){
                int from=base+vertex*28,to=vertex*3;
                positions[to]=source.getFloat(from);positions[to+1]=source.getFloat(from+4);positions[to+2]=source.getFloat(from+8);
                light[vertex]=source.getInt(from+24);
            }
        }
        int[] indices = null;
        if (mesh.indexBuffer() != null) {
            indices = new int[state.indexCount()];
            ByteBuffer ib = mesh.indexBuffer().duplicate().order(ByteOrder.nativeOrder());
            for (int i = 0; i < indices.length; i++) {
                indices[i] = state.indexType().bytes == 2 ? Short.toUnsignedInt(ib.getShort()) : ib.getInt();
                if (indices[i] < 0 || indices[i] >= count) throw new IllegalArgumentException("Invalid terrain index");
            }
        }
        var normals=mesh instanceof TerrainVertexFrames.Mesh normal?normal.mcvulkanrt$takeNormals():null;
        return positions!=null?new TerrainMesh(positions,light,indices,count,normals)
                :new TerrainMesh(vertices,indices,count,layer,normals,stride);
    }

    public boolean sequentialQuads() { return indices == null; }
    public int vertexStride() { return vertexStride; }
    public int lightOffset() { return vertexStride - 4; }
    public ByteBuffer vertices() {
        if(vertices!=null)return ByteBuffer.wrap(vertices).asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        // Compatibility view only. Production conversion/comparison consumes the
        // canonical channels above without rebuilding this interleaved copy.
        var copy=ByteBuffer.allocate(vertexCount*16).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<vertexCount;vertex++)copy.putFloat(sharedPositions[vertex*3])
                .putFloat(sharedPositions[vertex*3+1]).putFloat(sharedPositions[vertex*3+2]).putInt(packedLight[vertex]);
        return copy.flip().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
    }
    public TerrainFrame.Section section(int x, int y, int z, float visibility) {
        var cached = visibility == 1f ? selected : fading;
        if (cached == null || cached.x() != x || cached.y() != y || cached.z() != z || cached.visibility() != visibility) {
            cached = new TerrainFrame.Section(this, x, y, z, visibility);
            if (visibility == 1f) selected = cached; else fading = cached;
        }
        return cached;
    }
    public boolean textured(){return cutout || layer.translucent();}
    public TerrainVertexFrames frames() { return frames; }
    public int indexCount() { return vertexCount / 4 * 6; }
    public int index(int i) {
        java.util.Objects.checkIndex(i, indexCount());
        return indices == null ? i / 6 * 4 + QUAD_INDICES[i % 6] : indices[i];
    }
    /** Source snapshot arrays only, excluding object headers, API geometry and GPU storage. */
    public long ownedArrayBytes() { return (vertices!=null?vertices.length:(sharedPositions.length+packedLight.length)*4L) + (indices == null ? 0L : indices.length * 4L) + frames.bytes(); }
}
