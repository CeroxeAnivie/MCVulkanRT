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
import top.ceroxe.mcvulkanrt.terrain.TerrainFaceRanges;

/** An owned CPU copy; no MeshData, native memory or GPU resource escapes compilation. */
public final class TerrainMesh {
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private static final int[] QUAD_INDICES = {0, 1, 2, 2, 3, 0};
    public final long id = NEXT_ID.incrementAndGet();
    private final byte[] vertices;
    private final float[] sharedPositions;
    private final int[] packedLight;
    private TerrainAtlasCoordinates opaqueAtlasUv;
    private int[] opaqueColors;
    private boolean cutoutHasAlpha;
    private final int[] indices;
    private final int vertexStride;
    private final long uniformPackedLight;
    private final TerrainVertexFrames frames;
    private TerrainFaceRanges faceRanges;
    public TerrainFaceRanges faceRanges() { return faceRanges; }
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
        this(positions,firstLight,light,indices,count,normals,net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID);
    }

    private TerrainMesh(float[] positions,int firstLight,int[] light,int[] indices,int count,TerrainVertexFrames.Capture normals,
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer layer){
        this.vertices=null;this.sharedPositions=positions;this.packedLight=light;this.indices=indices;
        uniformPackedLight = light==null && count!=0 ? Integer.toUnsignedLong(firstLight) : -1L;
        this.layer=layer;cutout=layer==net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT;
        vertexStride=cutout?28:16;vertexCount=count;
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
    public boolean hasAtlasCenters(){return opaqueAtlasUv!=null;}
    public float atlasCenterU(int quad){return atlasCenter(quad*8);}
    public float atlasCenterV(int quad){return atlasCenter(quad*8+1);}
    private float atlasCenter(int i){
        // Keep the compiler's corner order and initial +0. AtlasReader caches the resulting tile.
        return (0f+opaqueAtlasUv.get(i)+opaqueAtlasUv.get(i+2)+opaqueAtlasUv.get(i+4)+opaqueAtlasUv.get(i+6))*.25f;
    }
    public boolean hasOpaqueAppearance(){return opaqueAtlasUv!=null;}
    public float opaqueAtlasUv(int vertex,int axis){return opaqueAtlasUv.get(vertex*2+axis);}
    public boolean hasOpaqueColors(){return cutout?cutoutHasAlpha:opaqueColors!=null;}
    public int opaqueColor(int vertex){
        int color=opaqueColors==null?-1:opaqueColors[vertex];
        return cutout?color|0x00ffffff:color;
    }
    public FloatBuffer shadowPositions(){return FloatBuffer.wrap(sharedPositions).asReadOnlyBuffer();}
    private int opaqueLight(int vertex){return packedLight==null?(int)uniformPackedLight:packedLight[vertex];}
    public float shadowLight(int vertex,int axis){return Math.clamp(((opaqueLight(vertex)>>>(axis*16))&65535)/240f,0f,1f);}
    public boolean sameOpaqueVertices(TerrainMesh other){
        return sharedPositions!=null&&other.sharedPositions!=null&&uniformPackedLight==other.uniformPackedLight&&Arrays.equals(packedLight,other.packedLight)
                &&MemorySegment.ofArray(sharedPositions).mismatch(MemorySegment.ofArray(other.sharedPositions))==-1
                &&TerrainAtlasCoordinates.same(opaqueAtlasUv,other.opaqueAtlasUv)&&Arrays.equals(opaqueColors,other.opaqueColors);
    }
    /** Equal immutable compiler inputs imply equal exported channels within one atlas generation. */
    public boolean sameCapturedInputs(TerrainMesh other){
        return other!=null&&layer==other.layer&&vertexCount==other.vertexCount&&vertexStride==other.vertexStride
                &&shadowFingerprint==other.shadowFingerprint&&sameSurfaceFlags(other)
                &&(roughness==null?other.roughness==null:roughness.same(other.roughness))
                &&Arrays.equals(indices,other.indices)&&Arrays.equals(vertices,other.vertices)
                &&uniformPackedLight==other.uniformPackedLight&&Arrays.equals(packedLight,other.packedLight)&&Arrays.equals(opaqueColors,other.opaqueColors)
                &&sameFloats(sharedPositions,other.sharedPositions)
                &&TerrainAtlasCoordinates.same(opaqueAtlasUv,other.opaqueAtlasUv)&&frames.sameEncoding(other.frames);
    }
    private long relitFrom;

    /** Established on the compile worker before this snapshot becomes visible to the render thread. */
    void classifyRelight(TerrainMesh old){
        relitFrom=0;
        if(old==null||layer!=old.layer||vertexCount!=old.vertexCount||vertexStride!=old.vertexStride
                ||!sameSurfaceFlags(old)||!Arrays.equals(indices,old.indices)||!frames.sameEncoding(old.frames)
                ||!(roughness==null?old.roughness==null:roughness.same(old.roughness))
                ||!TerrainAtlasCoordinates.same(opaqueAtlasUv,old.opaqueAtlasUv)||!Arrays.equals(opaqueColors,old.opaqueColors))return;
        if(sharedPositions!=null){
            if(!sameFloats(sharedPositions,old.sharedPositions))return;
        }else{
            if(old.vertices==null)return;
            for(int offset=0;offset<vertices.length;offset+=vertexStride){
                int end=offset+lightOffset();
                if(Arrays.mismatch(vertices,offset,end,old.vertices,offset,end)>=0)return;
            }
        }
        relitFrom=old.id;
    }
    public boolean relights(long previousId){return relitFrom!=0&&relitFrom==previousId;}

    public float[] exportedLightmap(){
        var values=new float[vertexCount*2];
        var raw=vertices==null?null:vertices();
        for(int i=0;i<vertexCount;i++){
            int light=raw==null?opaqueLight(i):raw.getInt(i*vertexStride+lightOffset());
            values[2*i]=Math.clamp((light&65535)/240f,0f,1f);
            values[2*i+1]=Math.clamp((light>>>16)/240f,0f,1f);
        }
        return values;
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
        return shadowAssetViews(residentId,TerrainVertexFrames.immutableCopy(exportedIndices),
                TerrainVertexFrames.immutableCopy(materials),uv,uniformLight);
    }

    /** Shares immutable index and material storage with the resident scene. */
    public MeshAsset shadowAssetViews(long residentId,IntBuffer exportedIndices,LongBuffer materials,float[] uv,float[] uniformLight){
        if(sharedPositions==null)throw new IllegalStateException("Terrain positions are not canonical opaque storage");
        float[] light=uniformLight==null?new float[vertexCount*2]:uniformLight;
        if(uniformLight==null)for(int vertex=0;vertex<vertexCount;vertex++){
            light[vertex*2]=shadowLight(vertex,0);light[vertex*2+1]=shadowLight(vertex,1);
        }
        int[] colors=opaqueColors;
        if(cutout){
            colors=cutoutHasAlpha?new int[vertexCount]:null;
            if(colors!=null)for(int i=0;i<colors.length;i++)colors[i]=opaqueColor(i);
        }
        return frames.adoptMeshViews(residentId,sharedPositions,uv,light,colors==null?new int[0]:colors,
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
        // Lamp-side caustics also use these UVs when the camera dielectric signal is disabled.
        boolean cutoutChannels=layer==net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT&&mesh.indexBuffer()==null;
        var opaqueUv=stride==16||cutoutChannels?TerrainAtlasCoordinates.capture(source,count):null;
        int[] opaqueColors=null;
        byte[] vertices=opaqueUv==null?new byte[Math.multiplyExact(count,stride)]:null;
        float[] positions=opaqueUv!=null?new float[Math.multiplyExact(count,3)]:null;
        boolean alpha=false;
        int firstLight=positions!=null&&count>0?source.getInt(sourcePosition+24):0;
        int[] light=null;
        if(opaqueUv!=null){
            for(int vertex=0;vertex<count;vertex++){
                int offset=sourcePosition+vertex*28+16;
                int position=vertex*3;
                positions[position]=source.getFloat(offset-16);positions[position+1]=source.getFloat(offset-12);positions[position+2]=source.getFloat(offset-8);
                int packed=source.getInt(offset+8);
                if(light==null&&packed!=firstLight){
                    light=new int[count];Arrays.fill(light,0,vertex,firstLight);
                }
                if(light!=null)light[vertex]=packed;
                int color=source.getInt(offset-4);
                if(cutoutChannels)alpha|=(color>>>24)!=255;
                else color|=0xff000000;
                if(opaqueColors==null&&color!=0xffffffff){
                    opaqueColors=new int[count];
                    Arrays.fill(opaqueColors,0,vertex,0xffffffff);
                }
                if(opaqueColors!=null)opaqueColors[vertex]=color;
            }
        }
        var roughness=mesh instanceof TerrainRoughness.Mesh tagged?tagged.mcvulkanrt$takeRoughness():null;
        var opaqueRoughness=roughness!=null&&stride==16?roughness.finish(source,count):null;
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
        var ranges = positions != null && mesh.indexBuffer() == null && !layer.translucent()
                ? TerrainFaceRanges.capture(positions) : null;
        // Certificates and raster-facing ranges use the authored geometry. Only the
        // RT copy receives overlap, so separate opaque faces cannot leak along a shared edge.
        var sealed = stride == 16 && indices == null && (emissive == null || emissive.isEmpty())
                ? SealedSectionCells.fromOpaqueQuads(positions) : null;
        if (stride == 16 && indices == null) TerrainRayEdges.overlapUnitFaces(positions);
        var normals=mesh instanceof TerrainVertexFrames.Mesh normal?normal.mcvulkanrt$takeNormals():null;
        var captured=positions!=null?new TerrainMesh(positions,firstLight,light,indices,count,normals,layer)
                :new TerrainMesh(vertices,indices,count,layer,normals,stride);
        captured.opaqueAtlasUv=opaqueUv;
        captured.opaqueColors=opaqueColors;
        captured.cutoutHasAlpha=alpha;
        captured.emissiveVertices=emissive;
        captured.roughness=opaqueRoughness;
        captured.faceRanges = ranges;
        captured.sealedCells = sealed;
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
        var copy=ByteBuffer.allocate(vertexCount*vertexStride).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<vertexCount;vertex++){
            copy.putFloat(sharedPositions[vertex*3]).putFloat(sharedPositions[vertex*3+1]).putFloat(sharedPositions[vertex*3+2]);
            if(cutout)copy.putInt(opaqueColors==null?-1:opaqueColors[vertex]).putFloat(opaqueAtlasUv(vertex,0)).putFloat(opaqueAtlasUv(vertex,1));
            copy.putInt(opaqueLight(vertex));
        }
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
    public long ownedArrayBytes() { return (vertices!=null?vertices.length:(sharedPositions.length+(packedLight==null?0L:packedLight.length))*4L) + (opaqueAtlasUv==null?0:opaqueAtlasUv.bytes()) + (opaqueColors==null?0:opaqueColors.length*4L) + (indices == null ? 0L : indices.length * 4L) + frames.bytes() + (emissiveVertices == null ? 0L : emissiveVertices.size()/8L)+(roughness==null?0:roughness.ownedArrayBytes())+(sealedCells==null?0L:sealedCells.bytes()); }
}
