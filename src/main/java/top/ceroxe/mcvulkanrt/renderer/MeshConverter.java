package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.rt.renderer.api.MeshAsset;

public final class MeshConverter {
    private MeshConverter() {}
    // Rendering-thread cache of immutable canonical arrays only. No terrain,
    // scene or chunk owner is retained; total array storage stays below 4 MiB.
    private static final class QuadChannels {
        final int[] indices;
        final long[] materials;
        long packedLight;
        float[] uniformLightmap;

        QuadChannels(int[] indices, long[] materials) {
            this.indices = indices;
            this.materials = materials;
        }

        long bytes() {
            return indices.length * 4L + materials.length * 8L + (uniformLightmap == null ? 0 : uniformLightmap.length * 4L);
        }

        float[] uniformLightmap(int vertices, long packed) {
            if (packed < 0) return null;
            if (uniformLightmap != null && packedLight == packed) return uniformLightmap;
            long addedBytes = uniformLightmap == null ? vertices * 2L * Float.BYTES : 0;
            if (bytes() + addedBytes > QUAD_BYTES_LIMIT) return null;
            float block = Math.min((packed & 0xffff) / 240f, 1f);
            float sky = Math.min((packed >>> 16) / 240f, 1f);
            // Published assets can outlive this cache entry, so never refill an existing array.
            float[] lightmap = new float[vertices * 2];
            for (int i = 0; i < lightmap.length; i += 2) {
                lightmap[i] = block;
                lightmap[i + 1] = sky;
            }
            makeQuadRoom(addedBytes);
            quadBytes += addedBytes;
            packedLight = packed;
            uniformLightmap = lightmap;
            return lightmap;
        }
    }
    private static final java.util.LinkedHashMap<Integer,QuadChannels> QUADS=new java.util.LinkedHashMap<>(64,.75f,true);
    private static final long QUAD_BYTES_LIMIT=4L*1024*1024;
    private static long quadBytes;
    private static void makeQuadRoom(long bytes) {
        if (quadBytes + bytes <= QUAD_BYTES_LIMIT) return;
        var oldest = QUADS.entrySet().iterator();
        while (quadBytes + bytes > QUAD_BYTES_LIMIT && oldest.hasNext()) {
            quadBytes -= oldest.next().getValue().bytes();
            oldest.remove();
        }
    }
    private static QuadChannels quads(int vertices){
        var existing=QUADS.get(vertices);if(existing!=null)return existing;
        int[] indices=new int[vertices/4*6];long[] materials=new long[indices.length/3];
        for(int quad=0;quad<vertices/4;quad++){
            int first=quad*4,offset=quad*6;
            indices[offset]=first;indices[offset+1]=first+1;indices[offset+2]=first+2;
            indices[offset+3]=first+2;indices[offset+4]=first+3;indices[offset+5]=first;
        }
        Arrays.fill(materials,1L);var result=new QuadChannels(indices,materials);
        long bytes=indices.length*4L+materials.length*8L;
        if(bytes<=QUAD_BYTES_LIMIT){
            makeQuadRoom(bytes);
            QUADS.put(vertices,result);quadBytes+=bytes;
        }
        return result;
    }
    /** Compare only channels consumed by this shadow conversion, with no rounding. */
    static boolean sameShadowInputs(TerrainMesh previous, TerrainMesh next) {
        if (previous == next) return true;
        if (previous == null || next == null || previous.layer != next.layer
                || previous.vertexCount != next.vertexCount || previous.indexCount() != next.indexCount()
                || previous.shadowFingerprint != next.shadowFingerprint) return false;
        if(!previous.sameSurfaceFlags(next))return false;
        if(previous.roughness()==null?next.roughness()!=null:!previous.roughness().same(next.roughness()))return false;
        boolean shared=previous.sharesOpaquePositions()&&next.sharesOpaquePositions();
        if(shared&&!previous.sameOpaqueVertices(next))return false;
        var a=shared?null:previous.vertices();var b=shared?null:next.vertices();
        // Compare only exported values when the source bytes differ.
        if (!shared&&(previous.vertexStride() != next.vertexStride() || !a.equals(b))) for (int vertex = 0; vertex < next.vertexCount; vertex++) {
            int ao = vertex * previous.vertexStride(), bo = vertex * next.vertexStride();
            for (int axis = 0; axis < 3; axis++)
                if (a.getInt(ao + axis * 4) != b.getInt(bo + axis * 4)) return false;
            if (a.getInt(ao + previous.lightOffset()) != b.getInt(bo + next.lightOffset())) return false;
            if(next.cutout&&a.get(ao+15)!=b.get(bo+15))return false;
            if(next.layer.translucent()&&a.getInt(ao+12)!=b.getInt(bo+12))return false;
            if ((next.cutout||next.layer.translucent()) && (a.getInt(ao + 16) != b.getInt(bo + 16)
                    || a.getInt(ao + 20) != b.getInt(bo + 20))) return false;
        }
        if(!previous.sequentialQuads()||!next.sequentialQuads())for (int index = 0; index < next.indexCount(); index++)
            if (previous.index(index) != next.index(index)) return false;
        var oldFrames = previous.frames(); var newFrames = next.frames();
        if (oldFrames.hasAuthoredNormals() != newFrames.hasAuthoredNormals()) return false;
        if (newFrames.hasAuthoredNormals()) for (int vertex = 0; vertex < next.vertexCount; vertex++)
            for (int axis = 0; axis < 3; axis++)
                if (Float.floatToRawIntBits(oldFrames.normal(vertex, axis))
                        != Float.floatToRawIntBits(newFrames.normal(vertex, axis))) return false;
        return true;
    }
    /** The API-owned export remains authoritative after the weak native source is collected. */
    static boolean sameShadowAssetInputs(MeshAsset previous,TerrainMesh next,AtlasReader atlas) {
        if(previous==null||next==null||previous.vertexCount()!=next.vertexCount
                ||previous.triangleCount()*3!=next.indexCount())return false;
        var positions=previous.positions();var light=previous.lightmapCoordinates();
        var uv=previous.textureCoordinates();var normals=previous.normals();
        var indices=previous.triangleIndices();var materials=previous.triangleMaterialIds();
        var colors=previous.vertexColorsRgba8();var frames=next.frames();
        boolean shared=next.sharesOpaquePositions();
        var tiles=next.textured()||atlas!=null&&shared&&next.hasAtlasCenters()?atlas.mapping(next):null;
        boolean opaqueAppearance=tiles!=null&&next.hasOpaqueAppearance();
        var roughness=tiles==null&&atlas!=null?next.roughness():null;
        var roughnessUv=roughness==null?null:FloatBuffer.wrap(roughness.textureCoordinates(next.vertexCount,atlas));
        int expectedColors=next.layer.translucent()||next.hasOpaqueColors()
                ||next.cutout&&hasShadowAlpha(next.vertices(),next.vertexCount)?next.vertexCount:0;
        if(previous.tangents().hasRemaining()||colors.remaining()!=expectedColors
                ||light.remaining()!=next.vertexCount*2
                ||(opaqueAppearance||next.textured()?uv.remaining()!=next.vertexCount*2
                        :roughnessUv!=null?!uv.equals(roughnessUv):uv.hasRemaining())
                ||normals.remaining()!=(frames.hasAuthoredNormals()?next.vertexCount*3:0))return false;
        if(shared&&MemorySegment.ofBuffer(positions).mismatch(MemorySegment.ofBuffer(next.shadowPositions()))!=-1)return false;
        var vertices=shared?null:next.vertices();
        for(int vertex=0;vertex<next.vertexCount;vertex++){
            int offset=vertex*next.vertexStride();
            if(!shared)for(int axis=0;axis<3;axis++)
                if(Float.floatToRawIntBits(positions.get(vertex*3+axis))!=vertices.getInt(offset+axis*4))return false;
            for(int axis=0;axis<2;axis++){
                float value=shared?next.shadowLight(vertex,axis):Math.clamp(Short.toUnsignedInt(vertices.getShort(offset+next.lightOffset()+axis*2))/240f,0f,1f);
                if(Float.floatToRawIntBits(light.get(vertex*2+axis))!=Float.floatToRawIntBits(value))return false;
            }
            if(colors.hasRemaining()){
                int packedColor=shared?next.opaqueColor(vertex):vertices.getInt(offset+12);
                int expectedColor=shared||next.layer.translucent()?packedColor:packedColor|0x00ffffff;
                if(colors.get(vertex)!=expectedColor)return false;
            }
            if(next.textured()){
                var tile=tiles[vertex/4];
                float u=(vertices.getFloat(offset+16)-tile.u0)/(tile.u1-tile.u0);
                float v=(vertices.getFloat(offset+20)-tile.v0)/(tile.v1-tile.v0);
                if(Float.floatToRawIntBits(uv.get(vertex*2))!=Float.floatToRawIntBits(u)
                        ||Float.floatToRawIntBits(uv.get(vertex*2+1))!=Float.floatToRawIntBits(v))return false;
            }
            if(opaqueAppearance){
                var tile=tiles[vertex/4];
                for(int axis=0;axis<2;axis++)if(Float.floatToRawIntBits(uv.get(vertex*2+axis))
                        !=Float.floatToRawIntBits(opaqueTileUv(next,tile,vertex,axis)))return false;
            }
            if(frames.hasAuthoredNormals())for(int axis=0;axis<3;axis++)
                if(Float.floatToRawIntBits(normals.get(vertex*3+axis))
                        !=Float.floatToRawIntBits(frames.normal(vertex,axis)))return false;
        }
        for(int index=0;index<next.indexCount();index++)if(indices.get(index)!=next.index(index))return false;
        for(int triangle=0;triangle<previous.triangleCount();triangle++){
            int vertex=next.index(triangle*3);
            long material=tiles==null?(roughness==null?1:roughness.materialId(vertex,atlas))
                :terrainMaterial(next,tiles[vertex/4]);
            if(materials.get(triangle)!=(next.emissiveVertex(vertex)?0:material))return false;
        }
        return true;
    }
    /** Shares exact immutable exports while retaining a separate owner for every native location. */
    static final class Residency {
        static final class Lease {
            private final Residency owner;private final long generation;
            private final MeshKey key;private int users=1;private boolean dirty=true,published,departed;
            private Lease(Residency owner,MeshKey key,boolean published){
                this.owner=owner;this.generation=owner.generation;this.key=key;this.published=published;
            }
            MeshAsset asset(){return key.asset;}
            long payloadBytes(){return key.payloadBytes();}
            int users(){return users;}
        }
        record Changes(int uploads,int removals){boolean changed(){return uploads!=0||removals!=0;}}
        private final Map<MeshKey,Lease> contents=new HashMap<>();
        private final Map<Long,Lease> identities=new HashMap<>();
        private final LinkedHashSet<Long> pending=new LinkedHashSet<>();
        // Scene instances are removed immediately. Only unreferenced definitions can survive re-entry.
        private final LinkedHashSet<Lease> dormant=new LinkedHashSet<>();
        private final int maxDormantMeshes;
        private final long maxDormantBytes;
        private long dormantBytes;
        private long generation;
        Residency(){this(128,12L*1024*1024);}
        Residency(int maxDormantMeshes,long maxDormantBytes){
            this.maxDormantMeshes=maxDormantMeshes;this.maxDormantBytes=maxDormantBytes;
        }
        Lease replace(Lease previous,MeshAsset candidate){
            if(previous!=null)require(previous);
            var key=new MeshKey(candidate);var existing=contents.get(key);
            if(existing==previous&&previous!=null)return previous;
            if(existing!=null){
                if(existing.departed){
                    if(dormant.remove(existing)){
                        dormantBytes-=existing.key.payloadBytes();
                        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.terrainDormantReuses",1);
                    }
                    existing.departed=false;
                }
                existing.users++;release(previous);
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.terrainSharedAcquires",1);
                return existing;
            }
            var occupied=identities.get(candidate.id());
            if(occupied!=null&&(occupied!=previous||occupied.users!=1))
                throw new IllegalStateException("Cannot overwrite shared terrain mesh "+candidate.id());
            if(occupied!=null)contents.remove(occupied.key,occupied);
            var created=new Lease(this,key,occupied!=null&&occupied.published);
            contents.put(key,created);identities.put(candidate.id(),created);pending.add(candidate.id());
            release(previous);return created;
        }
        void release(Lease lease){
            if(lease==null)return;require(lease);lease.users--;pending.add(lease.asset().id());
        }
        void releaseDeparted(Lease lease){
            release(lease);
            if(lease.users==0)lease.departed=true;
        }
        private void require(Lease lease){
            if(lease.owner!=this||lease.generation!=generation||lease.users<=0)
                throw new IllegalStateException("Terrain mesh lease is not live");
        }
        Changes flush(top.ceroxe.rt.renderer.api.SceneTransaction.Builder transaction){
            int uploads=0,removals=0;
            for(long id:pending){
                var lease=identities.get(id);
                if(lease==null)throw new IllegalStateException("Missing terrain mesh identity "+id);
                if(lease.users==0){
                    if(lease.departed&&lease.published&&!lease.dirty&&maxDormantMeshes>0&&lease.key.payloadBytes()<=maxDormantBytes){
                        dormant.add(lease);dormantBytes+=lease.key.payloadBytes();
                    }else removals+=retire(lease,transaction);
                }else if(lease.dirty){
                    transaction.upsert(lease.asset());lease.dirty=false;lease.published=true;uploads++;
                }
            }
            pending.clear();
            while(dormant.size()>maxDormantMeshes||dormantBytes>maxDormantBytes){
                var evicted=dormant.removeFirst();dormantBytes-=evicted.key.payloadBytes();
                removals+=retire(evicted,transaction);
            }
            return new Changes(uploads,removals);
        }
        private int retire(Lease lease,top.ceroxe.rt.renderer.api.SceneTransaction.Builder transaction){
            identities.remove(lease.asset().id());contents.remove(lease.key,lease);
            if(!lease.published)return 0;
            transaction.removeMesh(lease.asset().id());return 1;
        }
        void reset(){contents.clear();identities.clear();pending.clear();dormant.clear();dormantBytes=0;generation++;}
    }
    /** Hashes select a bucket only; every exported channel is compared exactly before reuse. */
    private static final class MeshKey {
        final MeshAsset asset;final FloatBuffer[] floats;final IntBuffer[] ints;final LongBuffer materials;final int hash;
        MeshKey(MeshAsset asset){
            this.asset=java.util.Objects.requireNonNull(asset);
            floats=new FloatBuffer[]{asset.positions(),asset.normals(),asset.tangents(),asset.textureCoordinates(),asset.lightmapCoordinates()};
            ints=new IntBuffer[]{asset.vertexColorsRgba8(),asset.triangleIndices()};materials=asset.triangleMaterialIds();
            int h=1;
            // A hash only chooses the bucket; don't scan the entire export on the render thread.
            // Include the ends and interior of long channels. Equality still compares every byte.
            for(var values:floats){int n=values.remaining();h=31*h+n;for(int i=0;i<Math.min(n,16);i++)h=31*h+Float.floatToRawIntBits(values.get(values.position()+sample(i,n)));}
            for(var values:ints){int n=values.remaining();h=31*h+n;for(int i=0;i<Math.min(n,16);i++)h=31*h+values.get(values.position()+sample(i,n));}
            int n=materials.remaining();h=31*h+n;for(int i=0;i<Math.min(n,16);i++)h=31*h+Long.hashCode(materials.get(materials.position()+sample(i,n)));hash=h;
        }
        private static int sample(int i,int length){return length<=16?i:(int)((long)i*(length-1)/15);}
        long payloadBytes(){
            long bytes=(long)materials.remaining()*Long.BYTES;
            for(var channel:floats)bytes+=(long)channel.remaining()*Float.BYTES;
            for(var channel:ints)bytes+=(long)channel.remaining()*Integer.BYTES;
            return bytes;
        }
        @Override public int hashCode(){return hash;}
        @Override public boolean equals(Object other){
            if(this==other)return true;if(!(other instanceof MeshKey key)||hash!=key.hash)return false;
            for(int channel=0;channel<floats.length;channel++){
                var a=floats[channel];var b=key.floats[channel];if(a.remaining()!=b.remaining()
                    ||MemorySegment.ofBuffer(a).mismatch(MemorySegment.ofBuffer(b))!=-1)return false;
            }
            for(int channel=0;channel<ints.length;channel++)if(!ints[channel].equals(key.ints[channel]))return false;
            return materials.equals(key.materials);
        }
    }
    private static boolean hasShadowAlpha(ByteBuffer vertices,int count){
        for(int vertex=0;vertex<count;vertex++)if(vertices.get(vertex*28+15)!=(byte)255)return true;
        return false;
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas) {
        return convert(mesh, atlas, mesh.id);
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas, long residentId) {
        var shared=mesh.sequentialQuads()?quads(mesh.vertexCount):null;
        if(mesh.sharesOpaquePositions()){
            int[] indices=shared==null?new int[mesh.indexCount()]:shared.indices;
            long[] materials=shared==null?new long[mesh.indexCount()/3]:shared.materials;
            if(shared==null){for(int i=0;i<indices.length;i++)indices[i]=mesh.index(i);Arrays.fill(materials,1L);}
            var tiles=atlas!=null&&mesh.hasAtlasCenters()?atlas.mapping(mesh):null;
            var roughness=tiles==null&&atlas!=null?mesh.roughness():null;
            if(tiles!=null||roughness!=null||mesh.hasEmissiveVertices()){
                if(shared!=null)materials=materials.clone();
                for(int triangle=0;triangle<materials.length;triangle++){
                    int vertex=indices[triangle*3];
                    materials[triangle]=mesh.emissiveVertex(vertex)?0:tiles!=null?terrainMaterial(mesh,tiles[vertex/4])
                            :roughness==null?1:roughness.materialId(vertex,atlas);
                }
            }
            float[] uv;
            if(tiles!=null&&mesh.hasOpaqueAppearance()){
                uv=new float[mesh.vertexCount*2];
                for(int vertex=0;vertex<mesh.vertexCount;vertex++){
                    var tile=tiles[vertex/4];
                    uv[vertex*2]=opaqueTileUv(mesh,tile,vertex,0);
                    uv[vertex*2+1]=opaqueTileUv(mesh,tile,vertex,1);
                }
            }else uv=roughness==null?new float[0]:roughness.textureCoordinates(mesh.vertexCount,atlas);
            float[] uniformLight=shared==null?null:shared.uniformLightmap(mesh.vertexCount,mesh.uniformPackedLight());
            return mesh.shadowAsset(residentId,indices,materials,uv,uniformLight);
        }
        var tiles=mesh.textured()?atlas.mapping(mesh):null;
        return decode(residentId,mesh.vertices(),mesh.vertexCount,mesh.indexCount(),mesh::index,1,
            tiles,mesh.layer.translucent(),mesh.frames(),mesh.vertexStride(),shared,mesh);
    }
    private static float opaqueTileUv(TerrainMesh mesh,AtlasReader.Tile tile,int vertex,int axis){
        float lower=axis==0?tile.u0:tile.v0,upper=axis==0?tile.u1:tile.v1;
        return (mesh.opaqueAtlasUv(vertex,axis)-lower)/(upper-lower);
    }
    private static long terrainMaterial(TerrainMesh mesh,AtlasReader.Tile tile){
        return tile.terrainMaterial(mesh.cutout,mesh.layer.translucent());
    }
    static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material) {
        return decode(id, v, count, indexCount, index, material, null, true);
    }
    static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material, AtlasReader.Tile[] tiles, boolean fullAttributes) {
        return decode(id, v, count, indexCount, index, material, tiles, fullAttributes, TerrainVertexFrames.EMPTY);
    }
    static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material, AtlasReader.Tile[] tiles, boolean fullAttributes,
            TerrainVertexFrames frames) {
        return decode(id, v, count, indexCount, index, material, tiles, fullAttributes, frames, 28);
    }
    private static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material, AtlasReader.Tile[] tiles, boolean fullAttributes,
            TerrainVertexFrames frames, int stride) {
        return decode(id,v,count,indexCount,index,material,tiles,fullAttributes,frames,stride,null,null);
    }
    private static MeshAsset decode(long id, ByteBuffer v, int count, int indexCount,
            java.util.function.IntUnaryOperator index, long material, AtlasReader.Tile[] tiles, boolean fullAttributes,
            TerrainVertexFrames frames, int stride,QuadChannels shared,TerrainMesh terrain) {
        // Cutouts only need alpha; transmissive geometry also consumes RGB tint.
        float[] positions = new float[count * 3], uv = new float[fullAttributes || tiles != null ? count * 2 : 0];
        float[] uniformLight = shared == null || terrain == null ? null : shared.uniformLightmap(count, terrain.uniformPackedLight());
        float[] light = uniformLight == null ? new float[count * 2] : uniformLight;
        int[] colors = new int[fullAttributes || tiles!=null&&hasShadowAlpha(v,count) ? count : 0];
        int[] indices=shared==null?new int[indexCount]:shared.indices;
        boolean sharedMaterials=shared!=null&&tiles==null&&material==1&&(terrain==null||!terrain.hasEmissiveVertices());
        long[] materials=sharedMaterials?shared.materials:new long[indexCount/3];
        if(!sharedMaterials)Arrays.fill(materials, material);
        for (int i = 0; i < count; i++) {
            int p = i * stride;
            for (int axis = 0; axis < 3; axis++) positions[i * 3 + axis] = v.getFloat(p + axis * 4);
            // API packed RGBA8 has red in the low byte, matching BLOCK's byte order.
            if (colors.length != 0) colors[i] = fullAttributes?v.getInt(p + 12):v.getInt(p+12)|0x00ffffff;
            if (uv.length != 0) { uv[i * 2] = v.getFloat(p + 16); uv[i * 2 + 1] = v.getFloat(p + 20); }
            if (tiles != null) {
                var tile = tiles[i / 4];
                uv[i * 2] = (uv[i * 2] - tile.u0) / (tile.u1 - tile.u0);
                uv[i * 2 + 1] = (uv[i * 2 + 1] - tile.v0) / (tile.v1 - tile.v0);
            }
            if (uniformLight == null) {
                light[i * 2] = Math.clamp(Short.toUnsignedInt(v.getShort(p + stride - 4)) / 240f, 0f, 1f);
                light[i * 2 + 1] = Math.clamp(Short.toUnsignedInt(v.getShort(p + stride - 2)) / 240f, 0f, 1f);
            }
        }
        if(shared==null)for (int i = 0; i < indexCount; i++) indices[i] = index.applyAsInt(i);
        if (tiles != null) for (int t = 0; t < materials.length; t++) {
            int quad = indices[t * 3] / 4;
            if (indices[t * 3 + 1] / 4 != quad || indices[t * 3 + 2] / 4 != quad) {
                throw new IllegalArgumentException("Cutout triangle crosses native sprite quads");
            }
            materials[t]=terrain==null?tiles[quad].id:terrainMaterial(terrain,tiles[quad]);
        }
        if(terrain!=null&&terrain.hasEmissiveVertices())for(int t=0;t<materials.length;t++)
            if(terrain.emissiveVertex(indices[t*3]))materials[t]=0;
        // All decoded channels were created here; the shared normal snapshot is immutable.
        return frames.adoptMesh(id,positions,uv,light,colors,indices,materials);
    }
}
