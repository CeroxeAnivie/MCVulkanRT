package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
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
    /** Compare only channels consumed by this shadow conversion, with no rounding. */
    static boolean sameShadowInputs(TerrainMesh previous, TerrainMesh next) {
        if (previous == next) return true;
        if (previous == null || next == null || previous.layer != next.layer
                || previous.vertexCount != next.vertexCount || previous.indexCount() != next.indexCount()) return false;
        var a = previous.vertices(); var b = next.vertices();
        // Most native recompiles have byte-identical BLOCK data. The fallback
        // also admits changes to native color and opaque UVs that we never export.
        if (!a.equals(b)) for (int vertex = 0; vertex < next.vertexCount; vertex++) {
            int offset = vertex * 28;
            for (int axis = 0; axis < 3; axis++)
                if (a.getInt(offset + axis * 4) != b.getInt(offset + axis * 4)) return false;
            if (a.getInt(offset + 24) != b.getInt(offset + 24)) return false;
            if(next.cutout&&a.get(offset+15)!=b.get(offset+15))return false;
            if (next.cutout && (a.getInt(offset + 16) != b.getInt(offset + 16)
                    || a.getInt(offset + 20) != b.getInt(offset + 20))) return false;
        }
        for (int index = 0; index < next.indexCount(); index++)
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
        var frames=next.frames();
        if(previous.tangents().hasRemaining()||previous.vertexColorsRgba8().remaining()!=(next.cutout&&hasShadowAlpha(next.vertices(),next.vertexCount)?next.vertexCount:0)
                ||light.remaining()!=next.vertexCount*2
                ||uv.remaining()!=(next.cutout?next.vertexCount*2:0)
                ||normals.remaining()!=(frames.hasAuthoredNormals()?next.vertexCount*3:0))return false;
        var vertices=next.vertices();var tiles=next.cutout?atlas.mapping(next):null;
        for(int vertex=0;vertex<next.vertexCount;vertex++){
            int offset=vertex*28;
            for(int axis=0;axis<3;axis++)
                if(Float.floatToRawIntBits(positions.get(vertex*3+axis))!=vertices.getInt(offset+axis*4))return false;
            for(int axis=0;axis<2;axis++){
                float value=Math.clamp(Short.toUnsignedInt(vertices.getShort(offset+24+axis*2))/240f,0f,1f);
                if(Float.floatToRawIntBits(light.get(vertex*2+axis))!=Float.floatToRawIntBits(value))return false;
            }
            if(previous.vertexColorsRgba8().hasRemaining()&&previous.vertexColorsRgba8().get(vertex)!=(vertices.getInt(offset+12)|0x00ffffff))return false;
            if(tiles!=null){
                var tile=tiles[vertex/4];
                float u=(vertices.getFloat(offset+16)-tile.u0)/(tile.u1-tile.u0);
                float v=(vertices.getFloat(offset+20)-tile.v0)/(tile.v1-tile.v0);
                if(Float.floatToRawIntBits(uv.get(vertex*2))!=Float.floatToRawIntBits(u)
                        ||Float.floatToRawIntBits(uv.get(vertex*2+1))!=Float.floatToRawIntBits(v))return false;
            }
            if(frames.hasAuthoredNormals())for(int axis=0;axis<3;axis++)
                if(Float.floatToRawIntBits(normals.get(vertex*3+axis))
                        !=Float.floatToRawIntBits(frames.normal(vertex,axis)))return false;
        }
        for(int index=0;index<next.indexCount();index++)if(indices.get(index)!=next.index(index))return false;
        for(int triangle=0;triangle<previous.triangleCount();triangle++)
            if(materials.get(triangle)!=(tiles==null?1:tiles[next.index(triangle*3)/4].id))return false;
        return true;
    }
    /** Shares exact immutable exports while retaining a separate owner for every native location. */
    static final class Residency {
        static final class Lease {
            private final Residency owner;private final long generation;
            private final MeshKey key;private int users=1;private boolean dirty=true,published;
            private Lease(Residency owner,MeshKey key,boolean published){
                this.owner=owner;this.generation=owner.generation;this.key=key;this.published=published;
            }
            MeshAsset asset(){return key.asset;}
            int users(){return users;}
        }
        record Changes(int uploads,int removals){boolean changed(){return uploads!=0||removals!=0;}}
        private final Map<MeshKey,Lease> contents=new HashMap<>();
        private final Map<Long,Lease> identities=new HashMap<>();
        private final LinkedHashSet<Long> pending=new LinkedHashSet<>();
        private long generation;
        Lease replace(Lease previous,MeshAsset candidate){
            if(previous!=null)require(previous);
            var key=new MeshKey(candidate);var existing=contents.get(key);
            if(existing==previous&&previous!=null)return previous;
            if(existing!=null){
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
                    identities.remove(id);contents.remove(lease.key,lease);
                    if(lease.published){transaction.removeMesh(id);removals++;}
                }else if(lease.dirty){
                    transaction.upsert(lease.asset());lease.dirty=false;lease.published=true;uploads++;
                }
            }
            pending.clear();return new Changes(uploads,removals);
        }
        void reset(){contents.clear();identities.clear();pending.clear();generation++;}
    }
    /** Hashes select a bucket only; every exported channel is compared exactly before reuse. */
    private static final class MeshKey {
        final MeshAsset asset;final FloatBuffer[] floats;final IntBuffer[] ints;final LongBuffer materials;final int hash;
        MeshKey(MeshAsset asset){
            this.asset=java.util.Objects.requireNonNull(asset);
            floats=new FloatBuffer[]{asset.positions(),asset.normals(),asset.tangents(),asset.textureCoordinates(),asset.lightmapCoordinates()};
            ints=new IntBuffer[]{asset.vertexColorsRgba8(),asset.triangleIndices()};materials=asset.triangleMaterialIds();
            int h=1;
            for(var values:floats){h=31*h+values.remaining();for(int i=values.position();i<values.limit();i++)h=31*h+Float.floatToRawIntBits(values.get(i));}
            for(var values:ints){h=31*h+values.remaining();for(int i=values.position();i<values.limit();i++)h=31*h+values.get(i);}
            h=31*h+materials.remaining();for(int i=materials.position();i<materials.limit();i++)h=31*h+Long.hashCode(materials.get(i));hash=h;
        }
        @Override public int hashCode(){return hash;}
        @Override public boolean equals(Object other){
            if(this==other)return true;if(!(other instanceof MeshKey key)||hash!=key.hash)return false;
            for(int channel=0;channel<floats.length;channel++){
                var a=floats[channel];var b=key.floats[channel];if(a.remaining()!=b.remaining())return false;
                for(int i=0;i<a.remaining();i++)if(Float.floatToRawIntBits(a.get(a.position()+i))!=Float.floatToRawIntBits(b.get(b.position()+i)))return false;
            }
            for(int channel=0;channel<ints.length;channel++)if(!ints[channel].equals(key.ints[channel]))return false;
            return materials.equals(key.materials);
        }
    }
    private static boolean hasShadowAlpha(ByteBuffer vertices,int count){
        for(int vertex=0;vertex<count;vertex++)if(vertices.get(vertex*28+15)!=(byte)255)return true;
        return false;
    }
    public static MeshAsset convert(TerrainMesh mesh) {
        return decode(mesh.id, mesh.vertices(), mesh.vertexCount, mesh.indexCount(), mesh::index, mesh.cutout ? 2 : 1,
                null, true, mesh.frames());
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas) {
        return convert(mesh, atlas, mesh.id);
    }
    public static MeshAsset convert(TerrainMesh mesh, AtlasReader atlas, long residentId) {
        return decode(residentId, mesh.vertices(), mesh.vertexCount, mesh.indexCount(), mesh::index, 1,
                mesh.cutout ? atlas.mapping(mesh) : null, false, mesh.frames());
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
        // Native Minecraft owns color. Shadow geometry needs UVs only for alpha-tested sprites.
        float[] positions = new float[count * 3], uv = new float[fullAttributes || tiles != null ? count * 2 : 0], light = new float[count * 2];
        int[] colors = new int[fullAttributes || tiles!=null&&hasShadowAlpha(v,count) ? count : 0], indices = new int[indexCount];
        long[] materials = new long[indexCount / 3];
        Arrays.fill(materials, material);
        for (int i = 0; i < count; i++) {
            int p = i * 28;
            for (int axis = 0; axis < 3; axis++) positions[i * 3 + axis] = v.getFloat(p + axis * 4);
            // API packed RGBA8 has red in the low byte, matching BLOCK's byte order.
            if (colors.length != 0) colors[i] = fullAttributes?v.getInt(p + 12):v.getInt(p+12)|0x00ffffff;
            if (uv.length != 0) { uv[i * 2] = v.getFloat(p + 16); uv[i * 2 + 1] = v.getFloat(p + 20); }
            if (tiles != null) {
                var tile = tiles[i / 4];
                uv[i * 2] = (uv[i * 2] - tile.u0) / (tile.u1 - tile.u0);
                uv[i * 2 + 1] = (uv[i * 2 + 1] - tile.v0) / (tile.v1 - tile.v0);
            }
            light[i * 2] = Math.clamp(Short.toUnsignedInt(v.getShort(p + 24)) / 240f, 0f, 1f);
            light[i * 2 + 1] = Math.clamp(Short.toUnsignedInt(v.getShort(p + 26)) / 240f, 0f, 1f);
        }
        for (int i = 0; i < indexCount; i++) indices[i] = index.applyAsInt(i);
        if (tiles != null) for (int t = 0; t < materials.length; t++) {
            int quad = indices[t * 3] / 4;
            if (indices[t * 3 + 1] / 4 != quad || indices[t * 3 + 2] / 4 != quad) {
                throw new IllegalArgumentException("Cutout triangle crosses native sprite quads");
            }
            materials[t] = tiles[quad].id;
        }
        return frames.applyTo(MeshAsset.builder(id, positions, indices, materials)
                .textureCoordinates(uv).lightmapCoordinates(light).vertexColorsRgba8(colors)).build();
    }
}
