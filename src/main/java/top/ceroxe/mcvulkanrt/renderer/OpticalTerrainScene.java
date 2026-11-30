package top.ceroxe.mcvulkanrt.renderer;

import static top.ceroxe.rt.renderer.api.NativeLightingPublication.Instance.DIELECTRIC_BOUNDARY;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.rt.renderer.api.*;

/** Incrementally publishes closed block-volume boundaries into the resident scene. */
final class OpticalTerrainScene {
    private static final long WATER_CONTINUATION_MATERIAL=(1L<<59)+1;
    private static final long MESH_BASE=1L<<56,INSTANCE_BASE=1L<<57,MATERIAL_BASE=1L<<58;
    private static final int SECTION_SIZE=16;
    private static final String WATER_BOUNDARY_DUMP_DIR=System.getProperty("mcvulkanrt.waterBoundaryDumpDir");
    private static final Set<Long> WATER_BOUNDARY_DUMP_SECTIONS=parseDumpSections(
            System.getProperty("mcvulkanrt.waterBoundaryDumpSections"));
    private record Key(long section,String profile) {}
    private static final class Node {
        final long mesh,instance;
        OpticalMediumMesh source;
        Node(long mesh,long instance){this.mesh=mesh;this.instance=instance;}
    }
    private final Map<Key,Node> nodes=new HashMap<>();
    private final Long2ObjectOpenHashMap<Map<String,Node>> profilesBySection=new Long2ObjectOpenHashMap<>();
    private final Map<String,Long> materialIds=new HashMap<>();
    private final Map<String,Medium> materials=new HashMap<>();
    private final Map<String,Integer> materialReferences=new HashMap<>();
    private final ArrayList<NativeLightingPublication.Instance> attributes=new ArrayList<>();
    private long nextMesh,nextInstance,nextMaterial,generation;
    private TerrainFrame.OpticalSections publication;

    boolean synchronize(TerrainFrame.OpticalSections update,SceneTransaction.Builder transaction,boolean reset){
        attributes.clear();
        if(reset)resetState();
        if(update==publication)return false;
        boolean incremental=!reset&&publication!=null&&update.owner()==publication.owner()
                &&update.previousRevision()==publication.revision();
        boolean changed=false;
        if(incremental){
            for(long section:update.removals())changed|=removeSection(section,transaction);
            for(var section:update.upserts())changed|=replaceSection(section,transaction);
        }else{
            var keep=new HashSet<Key>();
            for(var section:update.resident())for(var mesh:section.media()){
                var key=new Key(section.key(),mesh.profileId());keep.add(key);changed|=put(section,mesh,transaction);
            }
            for(var iterator=nodes.entrySet().iterator();iterator.hasNext();){
                var entry=iterator.next();if(keep.contains(entry.getKey()))continue;
                iterator.remove();release(entry.getKey(),entry.getValue(),transaction);changed=true;
            }
        }
        publication=update;
        return changed;
    }

    private boolean replaceSection(TerrainFrame.OpticalSection section,SceneTransaction.Builder transaction){
        var keep=new HashSet<String>();boolean changed=false;
        for(var mesh:section.media()){
            keep.add(mesh.profileId());changed|=put(section,mesh,transaction);
        }
        var existing=profilesBySection.get(section.key());
        if(existing!=null)for(var profile:List.copyOf(existing.keySet()))if(!keep.contains(profile))
            changed|=remove(new Key(section.key(),profile),transaction);
        return changed;
    }

    private boolean put(TerrainFrame.OpticalSection section,OpticalMediumMesh source,SceneTransaction.Builder transaction){
        var key=new Key(section.key(),source.profileId());var node=nodes.get(key);
        long material=material(source,transaction);boolean fresh=node==null;
        if(fresh)node=new Node(MESH_BASE+nextMesh++,INSTANCE_BASE+nextInstance++);
        node.source=source;
        var medium=source.medium();
        var positions=source.positions();
        dumpWaterBoundaryMesh(section,source,positions);
        var indices=source.indices();
        long[] faceMaterials=materialIdsForTriangles(material,source.triangleCount());
        if(source.profileId().equals("water"))source.assignContinuationMaterial(faceMaterials,WATER_CONTINUATION_MATERIAL);
        var meshBuilder=MeshAsset.builder(node.mesh,positions,indices,faceMaterials);
        if(source.profileId().equals("water"))
            WaterSurfaceNormals.attach(meshBuilder,positions,indices,source.rasterIndexCount(),section.x(),section.z());
        var mesh=meshBuilder.build();
        if(!mesh.isClosedManifold()){
            String dumpPath=System.getProperty("mcvulkanrt.invalidMediumDump");
            if(dumpPath!=null&&!dumpPath.isBlank())try{
                var dump=new StringBuilder(mesh.vertexCount()*48+mesh.triangleCount()*24);
                dump.append("o ").append(source.profileId()).append('_').append(section.x()).append('_')
                        .append(section.y()).append('_').append(section.z()).append('\n');
                for(int vertex=0;vertex<positions.length;vertex+=3)dump.append("v ").append(positions[vertex]).append(' ')
                        .append(positions[vertex+1]).append(' ').append(positions[vertex+2]).append('\n');
                for(int index=0;index<indices.length;index+=3)dump.append("f ").append(indices[index]+1).append(' ')
                        .append(indices[index+1]+1).append(' ').append(indices[index+2]+1).append('\n');
                Files.writeString(Path.of(dumpPath),dump,StandardCharsets.UTF_8);
            }catch(java.io.IOException failure){
                throw new IllegalStateException("Could not dump invalid optical medium mesh to "+dumpPath,failure);
            }
            throw new IllegalArgumentException("Optical medium mesh is not a closed outward-wound manifold: profile="
                    +source.profileId()+", section=("+section.x()+","+section.y()+","+section.z()+"), vertices="
                    +mesh.vertexCount()+", triangles="+mesh.triangleCount()+", dump="+dumpPath);
        }
        transaction.upsert(mesh);
        var transform=new AffineTransform(new float[]{1,0,0,section.x(),0,1,0,section.y(),0,0,1,section.z()});
        // Retained raster surfaces already own straight-line colored shadows. The closed
        // volume is for optical transport only, even when both meshes cover the same surface.
        transaction.upsert(SceneInstance.builder(node.instance,node.mesh).transform(transform)
                .visibilityMask(DIELECTRIC_BOUNDARY).castsShadow(false)
                .mediumBoundary(MediumBoundary.surface(medium)).build());
        if(fresh){
            nodes.put(key,node);
            profilesBySection.computeIfAbsent(section.key(),ignored->new HashMap<>()).put(source.profileId(),node);
            materialReferences.merge(source.profileId(),1,Integer::sum);
        }
        var lighting=new NativeLightingPublication.Instance(node.instance,DIELECTRIC_BOUNDARY,1,0,0,0,0,0);
        if(material==WaterSurfaceNormals.MATERIAL_ID)lighting=lighting.withNormalScroll(WaterSurfaceNormals.SCROLL_U,WaterSurfaceNormals.SCROLL_V);
        attributes.add(lighting);
        generation++;
        return true;
    }

    private static void dumpWaterBoundaryMesh(TerrainFrame.OpticalSection section,OpticalMediumMesh source,float[] positions){
        if(WATER_BOUNDARY_DUMP_DIR==null||!source.profileId().equals("water"))return;
        if(!WATER_BOUNDARY_DUMP_SECTIONS.isEmpty()&&!WATER_BOUNDARY_DUMP_SECTIONS.contains(section.key()))return;
        var output=new StringBuilder(positions.length*24+source.triangleCount()*32);
        output.append("# section-local water mesh, exported in world coordinates\n");
        output.append("# section ").append(section.x()).append(' ').append(section.y()).append(' ').append(section.z()).append('\n');
        for(int i=0;i<positions.length;i+=3)output.append("v ")
                .append(positions[i]+section.x()).append(' ')
                .append(positions[i+1]+section.y()).append(' ')
                .append(positions[i+2]+section.z()).append('\n');
        var indices=source.indices();
        for(int i=0;i<indices.length;i+=3)output.append("f ")
                .append(indices[i]+1).append(' ').append(indices[i+1]+1).append(' ').append(indices[i+2]+1).append('\n');
        var path=Path.of(WATER_BOUNDARY_DUMP_DIR).resolve("water_"+section.x()+"_"+section.y()+"_"+section.z()+".obj");
        try{
            Files.createDirectories(path.getParent());
            Files.writeString(path,output,StandardCharsets.UTF_8);
        }catch(java.io.IOException failure){
            throw new IllegalStateException("Could not dump water medium mesh to "+path,failure);
        }
    }

    private static Set<Long> parseDumpSections(String value){
        if(value==null||value.isBlank())return Set.of();
        var sections=new HashSet<Long>();
        for(String entry:value.split(";")){
            String[] coordinates=entry.split("/",-1);
            if(coordinates.length!=3)throw new IllegalArgumentException("Invalid water mesh dump section: "+entry);
            int x=Integer.parseInt(coordinates[0]),y=Integer.parseInt(coordinates[1]),z=Integer.parseInt(coordinates[2]);
            sections.add(SectionPos.asLong(Math.floorDiv(x,SECTION_SIZE),Math.floorDiv(y,SECTION_SIZE),Math.floorDiv(z,SECTION_SIZE)));
        }
        return Set.copyOf(sections);
    }

    private long material(OpticalMediumMesh source,SceneTransaction.Builder transaction){
        String profile=source.profileId();var id=materialIds.get(profile);
        if(id==null){id=MATERIAL_BASE+nextMaterial++;materialIds.put(profile,id);}
        if(!source.medium().equals(materials.get(profile))){
            var medium=source.medium();
            var builder=MaterialAsset.builder(id).baseColorRgba8(0xffffffff).transmission(1)
                    .indexOfRefraction(medium.indexOfRefraction()).roughness(0).doubleSided(true);
            transaction.upsert(builder.build());
            if(profile.equals("water")) {
                transaction.upsert(MaterialAsset.builder(WATER_CONTINUATION_MATERIAL).transmission(1)
                    .indexOfRefraction(medium.indexOfRefraction()).roughness(0).doubleSided(true).mediumContinuation(true).build());
                transaction.upsert(WaterSurfaceNormals.texture());
                transaction.upsert(MaterialAsset.builder(WaterSurfaceNormals.MATERIAL_ID)
                    .baseColorRgba8(0xffffffff).transmission(1).indexOfRefraction(medium.indexOfRefraction())
                    .roughness(0).doubleSided(true).normalTextureId(WaterSurfaceNormals.TEXTURE_ID).build());
            }
            materials.put(profile,medium);
        }
        return profile.equals("water") && source.rasterIndexCount()>0 ? WaterSurfaceNormals.MATERIAL_ID : id;
    }

    private static long[] materialIdsForTriangles(long material,int triangles){
        var result=new long[triangles];java.util.Arrays.fill(result,material);return result;
    }

    private boolean removeSection(long section,SceneTransaction.Builder transaction){
        var profiles=profilesBySection.get(section);
        if(profiles==null)return false;
        boolean changed=false;
        for(var profile:List.copyOf(profiles.keySet()))changed|=remove(new Key(section,profile),transaction);
        return changed;
    }

    private boolean remove(Key key,SceneTransaction.Builder transaction){
        var node=nodes.remove(key);if(node==null)return false;
        release(key,node,transaction);return true;
    }

    private void release(Key key,Node node,SceneTransaction.Builder transaction){
        transaction.removeInstance(node.instance).removeMesh(node.mesh);
        var sectionProfiles=profilesBySection.get(key.section());
        if(sectionProfiles!=null){
            sectionProfiles.remove(key.profile());
            if(sectionProfiles.isEmpty())profilesBySection.remove(key.section());
        }
        int references=materialReferences.getOrDefault(key.profile(),0)-1;
        if(references<=0){
            materialReferences.remove(key.profile());
            var material=materialIds.remove(key.profile());
            materials.remove(key.profile());
            if(material!=null)transaction.removeMaterial(material);
            if(key.profile().equals("water"))transaction.removeMaterial(WaterSurfaceNormals.MATERIAL_ID)
                    .removeMaterial(WATER_CONTINUATION_MATERIAL)
                    .removeTexture(WaterSurfaceNormals.TEXTURE_ID);
        }else materialReferences.put(key.profile(),references);
        generation++;
    }

    List<NativeLightingPublication.Instance> attributes(){return List.copyOf(attributes);}
    long generation(){return generation;}

    List<Long> containingInstances(double x,double y,double z){
        int sx=(int)Math.floor(x/SECTION_SIZE),sy=(int)Math.floor(y/SECTION_SIZE),sz=(int)Math.floor(z/SECTION_SIZE);
        var section=profilesBySection.get(SectionPos.asLong(sx,sy,sz));
        if(section==null)return List.of();
        float localX=sectionLocal(x,sx),localY=sectionLocal(y,sy),localZ=sectionLocal(z,sz);
        ArrayList<Long> containing=null;
        for(var node:section.values())if(node.source.contains(localX,localY,localZ)){
            if(containing==null)containing=new ArrayList<>(1);
            containing.add(node.instance);
        }
        return containing==null?List.of():containing;
    }

    private static float sectionLocal(double coordinate,int section){
        // Section ownership is already assigned in double precision. Do not round the local point into the next section.
        return Math.min(Math.nextDown((float)SECTION_SIZE),(float)(coordinate-section*(double)SECTION_SIZE));
    }

    void reset(){resetState();generation=0;}

    private void resetState(){
        nodes.clear();profilesBySection.clear();materialIds.clear();materials.clear();materialReferences.clear();
        attributes.clear();nextMesh=nextInstance=nextMaterial=0;publication=null;
    }
}
