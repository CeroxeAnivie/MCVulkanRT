package top.ceroxe.mcvulkanrt.renderer;

import java.util.*;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.bridge.FeatureVertices;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/** The published mesh set, independent of this frame's shadow-only primitive batch. */
final class ResidentFeatureGeometry {
    private static final long MESH_BASE=1L<<48;

    /** Active casters are mandatory. These limits bound extra idle retention after charging active assets. */
    record Limits(int meshes,long bytes,int idleFrames) {
        Limits {
            if(meshes<0||bytes<0||idleFrames<0)throw new IllegalArgumentException("Negative feature residency limit");
        }
        static Limits configured(){
            // Render-thread configuration, read when the scene is created. Idle age is in publication frames.
            return new Limits(Math.clamp(Integer.getInteger("mcvulkanrt.featureResidentMeshes",4096),1,16384),
                    Math.clamp(Long.getLong("mcvulkanrt.featureResidentMiB",64L),1,512)*1048576,
                    Math.clamp(Integer.getInteger("mcvulkanrt.featureResidentIdleFrames",300),0,36000));
        }
    }
    static final class Mesh {
        final long id,material,bytes;
        final boolean usesAtlas;
        final FeatureGeometry.Material source;
        final FeatureVertices vertices;
        final ContentKey key;
        Object idleOwner;
        long used,idleSince;
        int users;
        boolean retained=true,published;
        Mesh(long id,long material,FeatureGeometry.Material source,FeatureVertices vertices,ContentKey key,boolean usesAtlas){
            this.id=id;this.material=material;this.source=source;this.vertices=vertices;this.key=key;
            this.usesAtlas=usesAtlas;bytes=vertices.residentBytes(usesAtlas);
        }
    }
    private record ContentKey(FeatureVertices vertices) {
        @Override public int hashCode(){return vertices.captureHash();}
        @Override public boolean equals(Object other){
            return other instanceof ContentKey key&&(vertices==key.vertices||vertices.same(key.vertices));
        }
    }
    private static final class MaterialMeshes {
        // Two indices of the same residents, never an additional geometry or owner cache.
        final IdentityHashMap<FeatureVertices,Mesh> identities=new IdentityHashMap<>();
        final Map<ContentKey,Mesh> contents=new HashMap<>();
        long imageBytes;
    }
    private final Limits limits;
    private final Map<Long,MaterialMeshes> materials=new HashMap<>();
    private final Map<Object,Mesh> idleOwners=new HashMap<>();
    private final LinkedHashSet<Mesh> idle=new LinkedHashSet<>(),superseded=new LinkedHashSet<>(),uploads=new LinkedHashSet<>();
    private final Set<Long> removals=new LinkedHashSet<>();
    private long nextMesh,epoch,bytes,uploaded;
    private int count;

    ResidentFeatureGeometry(Limits limits){this.limits=limits;}
    void begin(long epoch){this.epoch=epoch;}
    Mesh idleMesh(Object owner){return owner==null?null:idleOwners.get(owner);}
    Mesh resolve(long material,FeatureGeometry.Material source,FeatureVertices vertices,Mesh previous,boolean usesAtlas){
        if(previous!=null&&previous.retained&&previous.material==material
                &&(previous.vertices==vertices||vertices.same(previous.vertices)))return previous;
        var index=materials.get(material);
        Mesh mesh=index==null?null:index.identities.get(vertices);
        if(mesh!=null)return mesh;
        var key=new ContentKey(vertices);
        if(index!=null){mesh=index.contents.get(key);if(mesh!=null)return mesh;}
        boolean replacing=previous!=null&&previous.retained&&previous.material==material&&previous.users<=1&&previous.used!=epoch;
        long id=replacing?previous.id:MESH_BASE+nextMesh++;
        if(replacing){
            // Only an exclusive, not-yet-selected owner may replace its published content in place.
            detach(previous,false);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.featureMeshIdentitiesRetained",1);
        }
        mesh=new Mesh(id,material,source,vertices,key,usesAtlas);
        mesh.published=replacing&&previous.published;
        index=materials.computeIfAbsent(material,ignored->new MaterialMeshes());
        index.identities.put(vertices,mesh);index.contents.put(key,mesh);
        bytes+=mesh.bytes;count++;uploads.add(mesh);
        return mesh;
    }
    void touch(Mesh mesh){mesh.used=epoch;}
    void retain(Mesh mesh){mesh.users++;leaveIdle(mesh);touch(mesh);}
    void release(Mesh mesh,Object idleOwner){
        if(--mesh.users<0)throw new IllegalStateException("Unbalanced feature mesh release");
        if(!mesh.retained||mesh.users!=0)return;
        mesh.idleSince=epoch;idle.add(mesh);
        // At most one owner hint per idle mesh. Captures without an owner use the content index.
        if(idleOwner!=null){mesh.idleOwner=idleOwner;idleOwners.put(idleOwner,mesh);}
    }
    void supersede(Mesh mesh){if(mesh.retained&&mesh.users==0)superseded.add(mesh);}
    boolean hasMaterial(long material){return materials.containsKey(material);}
    void imageBytes(long material,long charge){
        var index=materials.get(material);
        if(index==null)return;
        bytes+=charge-index.imageBytes;index.imageBytes=charge;
    }
    boolean overBudget(){return count>limits.meshes()||bytes>limits.bytes();}
    /** Drop obsolete variants, then expired/LRU idle meshes. A large active set leaves no idle allowance. */
    void trim(){
        for(var mesh:superseded)if(mesh.retained&&mesh.users==0)detach(mesh,true);
        superseded.clear();
        while(!idle.isEmpty()){
            var mesh=idle.iterator().next();
            if(!overBudget()&&epoch-mesh.idleSince<limits.idleFrames())break;
            detach(mesh,true);
        }
    }
    private void leaveIdle(Mesh mesh){
        idle.remove(mesh);
        if(mesh.idleOwner!=null){idleOwners.remove(mesh.idleOwner,mesh);mesh.idleOwner=null;}
    }
    private void detach(Mesh mesh,boolean removePublished){
        var index=materials.get(mesh.material);
        index.identities.remove(mesh.vertices);index.contents.remove(mesh.key);
        bytes-=mesh.bytes;count--;
        if(index.identities.isEmpty()){materials.remove(mesh.material);bytes-=index.imageBytes;}
        leaveIdle(mesh);uploads.remove(mesh);mesh.retained=false;
        if(removePublished&&mesh.published)removals.add(mesh.id);
    }
    boolean publish(SceneTransaction.Builder transaction,AtlasReader atlas){
        boolean changed=!removals.isEmpty()||!uploads.isEmpty();
        for(long id:removals)transaction.removeMesh(id);
        for(var mesh:uploads){
            transaction.upsert(mesh.usesAtlas?atlas.feature(mesh.vertices,mesh.source).asset(mesh.id):mesh.vertices.asset(mesh.id,mesh.material,mesh.source.surface()));
            mesh.published=true;uploaded++;
        }
        removals.clear();uploads.clear();return changed;
    }
    int size(){return count;}
    long bytes(){return bytes;}
    long takeUploadCount(){long result=uploaded;uploaded=0;return result;}
    void clear(){materials.clear();idle.clear();idleOwners.clear();superseded.clear();uploads.clear();removals.clear();count=0;bytes=nextMesh=epoch=0;}
}
