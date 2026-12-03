package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.BitSet;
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
    private float[] atlasCenters;
    private float[] opaqueAtlasUv;
    private int[] opaqueColors;
    private final int[] indices;
    private final int vertexStride;
    private final long uniformPackedLight;
    private final TerrainVertexFrames frames;
    /** Negative filter only: matching values always require an exact comparison. */
    public final int shadowFingerprint;
    private TerrainRoughness roughness;
    public TerrainRoughness roughness(){return roughness;}
    private java.util.BitSet emissiveVertices;
    private SealedSectionCells sealedCells;
    SealedSectionCells sealedCells() { return sealedCells; }
    public boolean emissiveVertex(int vertex){return emissiveVertices!=null&&emissiveVertices.get(vertex);}
    public boolean hasEmissiveVertices(){return emissiveVertices!=null&&!emissiveVertices.isEmpty();}
    public boolean sameSurfaceFlags(TerrainMesh other){return java.util.Objects.equals(emissiveVertices,other.emissiveVertices);}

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
        int firstLight = vertexCount == 0 ? 0 : data.getInt(vertexStride - 4);
        int lightDifferences = 0;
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
            lightDifferences |= light ^ firstLight;
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((light&65535)/240f,0f,1f));
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((light>>>16)/240f,0f,1f));
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); z0 = Math.min(z0, z);
            x1 = Math.max(x1, x); y1 = Math.max(y1, y); z1 = Math.max(z1, z);
        }
        shadowFingerprint=fingerprint;
        uniformPackedLight = vertexCount != 0 && lightDifferences == 0 ? Integer.toUnsignedLong(firstLight) : -1L;
        minX = x0; minY = y0; minZ = z0; maxX = x1; maxY = y1; maxZ = z1;
    }

    private TerrainMesh(float[] positions,int firstLight,int[] light,int[] indices,int count,TerrainVertexFrames.Capture normals){
        this.vertices=null;this.sharedPositions=positions;this.packedLight=light;this.indices=indices;
        uniformPackedLight = light==null && count!=0 ? Integer.toUnsignedLong(firstLight) : -1L;
        vertexStride=16;vertexCount=count;layer=net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID;cutout=false;
        frames=normals==null?TerrainVertexFrames.EMPTY:normals.finishTerrain(positions,count,indices==null);
        int fingerprint=count;
        float x0=Float.POSITIVE_INFINITY,y0=x0,z0=x0,x1=Float.NEGATIVE_INFINITY,y1=x1,z1=x1;
        for(int vertex=0;vertex<count;vertex++){
            int first=vertex*3;float x=positions[first],y=positions[first+1],z=positions[first+2];
            fingerprint=31*fingerprint+Float.floatToRawIntBits(x);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(y);
            fingerprint=31*fingerprint+Float.floatToRawIntBits(z);
            int value=light==null?firstLight:light[vertex];
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((value&65535)/240f,0f,1f));
            fingerprint=31*fingerprint+Float.floatToRawIntBits(Math.clamp((value>>>16)/240f,0f,1f));
            x0=Math.min(x0,x);y0=Math.min(y0,y);z0=Math.min(z0,z);
            x1=Math.max(x1,x);y1=Math.max(y1,y);z1=Math.max(z1,z);
        }
        shadowFingerprint=fingerprint;minX=x0;minY=y0;minZ=z0;maxX=x1;maxY=y1;maxZ=z1;
    }
    /** One immutable position owner is shared by compilation and the admitted API asset. */
    public boolean sharesOpaquePositions(){return sharedPositions!=null;}
    public boolean hasAtlasCenters(){return atlasCenters!=null;}
    public float atlasCenterU(int quad){return atlasCenters[quad*2];}
    public float atlasCenterV(int quad){return atlasCenters[quad*2+1];}
    public boolean hasOpaqueAppearance(){return opaqueAtlasUv!=null;}
    public float opaqueAtlasUv(int vertex,int axis){return opaqueAtlasUv[vertex*2+axis];}
    public boolean hasOpaqueColors(){return opaqueColors!=null;}
    public int opaqueColor(int vertex){return opaqueColors[vertex];}
    public FloatBuffer shadowPositions(){return FloatBuffer.wrap(sharedPositions).asReadOnlyBuffer();}
    private int opaqueLight(int vertex){return packedLight==null?(int)uniformPackedLight:packedLight[vertex];}
    public float shadowLight(int vertex,int axis){return Math.clamp(((opaqueLight(vertex)>>>(axis*16))&65535)/240f,0f,1f);}
    public boolean sameOpaqueVertices(TerrainMesh other){
        return sharedPositions!=null&&other.sharedPositions!=null&&uniformPackedLight==other.uniformPackedLight&&Arrays.equals(packedLight,other.packedLight)
                &&MemorySegment.ofArray(sharedPositions).mismatch(MemorySegment.ofArray(other.sharedPositions))==-1
                &&Arrays.equals(atlasCenters,other.atlasCenters)
                &&Arrays.equals(opaqueAtlasUv,other.opaqueAtlasUv)&&Arrays.equals(opaqueColors,other.opaqueColors);
    }
    /** Equal immutable compiler inputs imply equal exported channels within one atlas generation. */
    public boolean sameCapturedInputs(TerrainMesh other){
        return other!=null&&layer==other.layer&&vertexCount==other.vertexCount&&vertexStride==other.vertexStride
                &&shadowFingerprint==other.shadowFingerprint&&sameSurfaceFlags(other)
                &&(roughness==null?other.roughness==null:roughness.same(other.roughness))
                &&Arrays.equals(indices,other.indices)&&Arrays.equals(vertices,other.vertices)
                &&uniformPackedLight==other.uniformPackedLight&&Arrays.equals(packedLight,other.packedLight)&&Arrays.equals(opaqueColors,other.opaqueColors)
                &&sameFloats(sharedPositions,other.sharedPositions)&&sameFloats(atlasCenters,other.atlasCenters)
                &&sameFloats(opaqueAtlasUv,other.opaqueAtlasUv)&&frames.sameEncoding(other.frames);
    }
    static boolean sameFloats(float[] a,float[] b){
        return a==b||(a!=null&&b!=null&&a.length==b.length&&MemorySegment.ofArray(a).mismatch(MemorySegment.ofArray(b))==-1);
    }
    public MeshAsset shadowAsset(long residentId,int[] exportedIndices,long[] materials){
        return shadowAsset(residentId,exportedIndices,materials,new float[0]);
    }
    public MeshAsset shadowAsset(long residentId,int[] exportedIndices,long[] materials,float[] uv){
        return shadowAsset(residentId,exportedIndices,materials,uv,null);
    }
    public MeshAsset shadowAsset(long residentId,int[] exportedIndices,long[] materials,float[] uv,float[] uniformLight){
        return shadowAsset(residentId,IntBuffer.wrap(exportedIndices).asReadOnlyBuffer(),
                LongBuffer.wrap(materials).asReadOnlyBuffer(),uv,uniformLight);
    }

    public MeshAsset shadowAsset(long residentId,IntBuffer exportedIndices,LongBuffer materials,float[] uv,float[] uniformLight){
        if(sharedPositions==null)throw new IllegalStateException("Terrain positions are not canonical opaque storage");
        float[] light=uniformLight==null?new float[vertexCount*2]:uniformLight;
        if(uniformLight==null)for(int vertex=0;vertex<vertexCount;vertex++){
            light[vertex*2]=shadowLight(vertex,0);light[vertex*2+1]=shadowLight(vertex,1);
        }
        return frames.adoptMesh(residentId,sharedPositions,uv,light,opaqueColors==null?new int[0]:opaqueColors,
                exportedIndices,materials);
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
        var flags = mesh instanceof TerrainSurfaceFlags.Mesh tagged ? tagged : null;
        var rasterOnly = flags == null ? null : flags.mcvulkanrt$takeRasterOnlyQuads();
        var emissive = flags == null ? null : flags.mcvulkanrt$takeEmissiveVertices();
        if (layer.translucent() && rasterOnly != null)
            return copyRayQuads(source, count, layer, rasterOnly, emissive);
        int sourcePosition=source.position();
        // Raster retains the original BLOCK buffer. Keep only the channels used by ray geometry and shading.
        int stride = layer == net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID ? 16 : 28;
        float[] atlasCenters=stride==16?new float[count/4*2]:null;
        // Lamp-side caustics also use these UVs when the camera dielectric signal is disabled.
        float[] opaqueUv=stride==16?new float[count*2]:null;
        int[] opaqueColors=null;
        byte[] vertices=stride==28?new byte[Math.multiplyExact(count,stride)]:null;
        float[] positions=stride==16?new float[Math.multiplyExact(count,3)]:null;
        int firstLight=positions!=null&&count>0?source.getInt(sourcePosition+24):0;
        int[] light=null;
        if(atlasCenters!=null)for(int quad=0;quad<count/4;quad++){
            float u=0,v=0;
            for(int corner=0;corner<4;corner++){
                int offset=sourcePosition+(quad*4+corner)*28+16;
                float s=source.getFloat(offset),t=source.getFloat(offset+4);
                u+=s;v+=t;
                int vertex=quad*4+corner;
                int position=vertex*3;
                positions[position]=source.getFloat(offset-16);positions[position+1]=source.getFloat(offset-12);positions[position+2]=source.getFloat(offset-8);
                int packed=source.getInt(offset+8);
                if(light==null&&packed!=firstLight){
                    light=new int[count];Arrays.fill(light,0,vertex,firstLight);
                }
                if(light!=null)light[vertex]=packed;
                opaqueUv[vertex*2]=s;opaqueUv[vertex*2+1]=t;
                int color=source.getInt(offset-4)|0xff000000;
                if(opaqueColors==null&&color!=0xffffffff){
                    opaqueColors=new int[count];
                    Arrays.fill(opaqueColors,0,vertex,0xffffffff);
                }
                if(opaqueColors!=null)opaqueColors[vertex]=color;
            }
            atlasCenters[quad*2]=u*.25f;atlasCenters[quad*2+1]=v*.25f;
        }
        var roughness=mesh instanceof TerrainRoughness.Mesh tagged?tagged.mcvulkanrt$takeRoughness():null;
        var opaqueRoughness=roughness!=null&&positions!=null?roughness.finish(source,count):null;
        if(vertices!=null)source.get(vertices);
        int[] indices = null;
        if (mesh.indexBuffer() != null) {
            boolean canonicalQuads = true;
            ByteBuffer ib = mesh.indexBuffer().duplicate().order(ByteOrder.nativeOrder());
            for (int i = 0; i < state.indexCount(); i++) {
                int index = state.indexType().bytes == 2 ? Short.toUnsignedInt(ib.getShort()) : ib.getInt();
                if (index < 0 || index >= count) throw new IllegalArgumentException("Invalid terrain index");
                if (index != i / 6 * 4 + QUAD_INDICES[i % 6]) canonicalQuads = false;
            }
            if (!canonicalQuads) {
                indices = new int[state.indexCount()];
                ib = mesh.indexBuffer().duplicate().order(ByteOrder.nativeOrder());
                for (int i = 0; i < indices.length; i++)
                    indices[i] = state.indexType().bytes == 2 ? Short.toUnsignedInt(ib.getShort()) : ib.getInt();
            }
        }
        var normals=mesh instanceof TerrainVertexFrames.Mesh normal?normal.mcvulkanrt$takeNormals():null;
        var captured=positions!=null?new TerrainMesh(positions,firstLight,light,indices,count,normals)
                :new TerrainMesh(vertices,indices,count,layer,normals,stride);
        captured.atlasCenters=atlasCenters;
        captured.opaqueAtlasUv=opaqueUv;
        captured.opaqueColors=opaqueColors;
        captured.emissiveVertices=emissive;
        captured.roughness=opaqueRoughness;
        // The native SOLID export uses opaque materials. Custom indices can leave holes in an apparent quad.
        if (positions != null && indices == null && (emissive == null || emissive.isEmpty())) {
            captured.sealedCells = SealedSectionCells.fromOpaqueQuads(positions);
        }
        return captured;
    }

    static TerrainMesh copyRayQuads(ByteBuffer source,int count,net.minecraft.client.renderer.chunk.ChunkSectionLayer layer,
            BitSet rasterOnly,BitSet emissive) {
        final int stride = 28;
        final int quadBytes = 4 * stride;
        int quads = count / 4;
        if (rasterOnly.length() > quads) throw new IllegalArgumentException("Raster-only quad exceeds vertex buffer");
        int rayQuads = quads - rasterOnly.cardinality();
        if (rayQuads == 0) return null;
        byte[] packed = new byte[Math.multiplyExact(rayQuads, quadBytes)];
        BitSet packedEmission = emissive == null ? null : new BitSet();
        int writtenQuads = 0;
        for (int first = rasterOnly.nextClearBit(0); first < quads; ) {
            int end = rasterOnly.nextSetBit(first);
            if (end < 0) end = quads;
            source.get(source.position() + first * quadBytes, packed, writtenQuads * quadBytes, (end - first) * quadBytes);
            if (emissive != null) for (int vertex = emissive.nextSetBit(first * 4); vertex >= 0 && vertex < end * 4;
                    vertex = emissive.nextSetBit(vertex + 1))
                packedEmission.set(writtenQuads * 4 + vertex - first * 4);
            writtenQuads += end - first;
            first = rasterOnly.nextClearBit(end);
        }
        // Minecraft's sorted index buffer remains on the raster mesh. Rays can use sequential quads.
        var captured = new TerrainMesh(packed, null, rayQuads * 4, layer, null, stride);
        captured.emissiveVertices = packedEmission != null && !packedEmission.isEmpty() ? packedEmission : null;
        return captured;
    }

    public boolean sequentialQuads() { return indices == null; }
    public int vertexStride() { return vertexStride; }
    public int lightOffset() { return vertexStride - 4; }
    /** Identical native block/sky light pair in the interleaved snapshot, or -1 if unavailable. */
    public long uniformPackedLight() { return uniformPackedLight; }
    public ByteBuffer vertices() {
        if(vertices!=null)return ByteBuffer.wrap(vertices).asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        // Compatibility view only. Production conversion/comparison consumes the
        // canonical channels above without rebuilding this interleaved copy.
        var copy=ByteBuffer.allocate(vertexCount*16).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<vertexCount;vertex++)copy.putFloat(sharedPositions[vertex*3])
                .putFloat(sharedPositions[vertex*3+1]).putFloat(sharedPositions[vertex*3+2]).putInt(opaqueLight(vertex));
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
    public long ownedArrayBytes() { return (vertices!=null?vertices.length:(sharedPositions.length+(packedLight==null?0L:packedLight.length))*4L) + (atlasCenters==null?0:atlasCenters.length*4L) + (opaqueAtlasUv==null?0:opaqueAtlasUv.length*4L) + (opaqueColors==null?0:opaqueColors.length*4L) + (indices == null ? 0L : indices.length * 4L) + frames.bytes() + (emissiveVertices == null ? 0L : emissiveVertices.size()/8L)+(roughness==null?0:roughness.ownedArrayBytes())+(sealedCells==null?0L:sealedCells.bytes()); }
}
