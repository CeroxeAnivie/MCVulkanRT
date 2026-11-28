package top.ceroxe.mcvulkanrt.renderer;

import java.lang.ref.WeakReference;
import java.util.*;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;

/** Native chunk/layer lifetime owns the scene; publications contain only changed slots. */
final class RetainedTerrainScene {
    private static final int RECEIVER = 1, SHADOW = 2, BOUNCE = 4, CULL_RECEIVER_BACKFACES = 8, DOUBLE_SIDED_SHADOW = 16;
    private static final class Node {
        final long id;AffineTransform transform;
        WeakReference<TerrainMesh> source;long sourceId;int fingerprint;float visibility;
        MeshConverter.Residency.Lease geometry;long seen;BlockLightIndex.SectionRange bounds;boolean recyclable;
        Node(long id,TerrainFrame.Location location){this.id=id;place(location);}
        void place(TerrainFrame.Location location){
            transform=new AffineTransform(new float[]{1,0,0,location.x(),0,1,0,location.y(),0,0,1,location.z()});
        }
    }
    /** Six small coordinate multisets update the conservative light range on edits only. */
    private static final class Bounds {
        final List<TreeMap<Integer,Integer>> axes=List.of(new TreeMap<>(),new TreeMap<>(),new TreeMap<>(),new TreeMap<>(),new TreeMap<>(),new TreeMap<>());
        void change(BlockLightIndex.SectionRange b,int delta){
            if(b==null)return;
            int[] values={b.minX(),b.minY(),b.minZ(),b.maxX(),b.maxY(),b.maxZ()};
            for(int i=0;i<values.length;i++){
                var axis=axes.get(i);int count=axis.getOrDefault(values[i],0)+delta;
                if(count==0)axis.remove(values[i]);else axis.put(values[i],count);
            }
        }
        BlockLightIndex.SectionRange range(){return axes.getFirst().isEmpty()?null:new BlockLightIndex.SectionRange(
            axes.get(0).firstKey(),axes.get(1).firstKey(),axes.get(2).firstKey(),axes.get(3).lastKey(),axes.get(4).lastKey(),axes.get(5).lastKey());}
        void clear(){for(var axis:axes)axis.clear();}
    }
    private final Map<TerrainFrame.Location,Node> nodes=new HashMap<>();
    private final MeshConverter.Residency meshes=new MeshConverter.Residency();
    private final RetainedTorchEmitters torchEmitters=new RetainedTorchEmitters();
    private final Bounds bounds=new Bounds();
    private final ArrayDeque<Node> vacated=new ArrayDeque<>();
    private List<TerrainFrame.Section> previous;
    private final ArrayList<NativeLightingPublication.Instance> attributes=new ArrayList<>();
    private long epoch,nextMesh=1L<<36,nextInstance=1L<<40,publicationRevision;
    private Object publicationOwner;
    private BlockLightIndex.SectionRange range;
    boolean synchronize(TerrainFrame frame,AtlasReader atlas,SceneTransaction.Builder transaction){
        attributes.clear();if(frame.sections()==previous){ComponentTiming.count("scene.residentStableFrames",1);return false;}
        long started=ComponentTiming.start();
        try(var phase=new RenderPhaseEvent("scene-sync")){
            var delta=frame.sceneDelta();boolean incremental=delta!=null&&delta.owner()==publicationOwner&&delta.previousRevision()==publicationRevision;
            phase.incrementalScene=incremental;
            phase.inputSections=incremental?delta.upserts().size():frame.sections().size();
            phase.removedSections=incremental?delta.removals().size():0;
            boolean changed=false;epoch++;
            if(incremental){
                // Reuse only within the same transaction; retire all unpaired slots.
                for(var key:delta.removals()){
                    var node=nodes.remove(key);if(node==null)continue;
                    torchEmitters.remove(key);
                    if(node.recyclable&&node.geometry.users()==1)vacated.addLast(node);
                    else {remove(node,transaction);changed=true;}
                }
                try {
                    for(var section:delta.upserts()){
                        var key=section.location();var node=nodes.get(key);boolean moved=false;
                        if(node==null&&recyclable(section.mesh())&&(node=vacated.pollFirst())!=null){
                            node.place(key);nodes.put(key,node);moved=true;
                            ComponentTiming.count("scene.residentRelocated",1);
                        }
                        changed|=update(section,atlas,transaction,phase,node,moved);
                    }
                } finally {
                    for(var node:vacated)remove(node,transaction);
                    changed|=!vacated.isEmpty();vacated.clear();
                }
                ComponentTiming.count("scene.residentDeltaNodes",delta.upserts().size()+delta.removals().size());
            }else{
                for(var section:frame.sections())changed|=update(section,atlas,transaction,phase,nodes.get(section.location()),false);
                for(var iterator=nodes.entrySet().iterator();iterator.hasNext();){var entry=iterator.next();var node=entry.getValue();if(node.seen==epoch)continue;
                    torchEmitters.remove(entry.getKey());
                    remove(node,transaction);iterator.remove();changed=true;
                }
                ComponentTiming.count("scene.residentSnapshotNodes",frame.sections().size());
            }
            var meshChanges=meshes.flush(transaction);changed|=meshChanges.changed();
            phase.meshUploads=meshChanges.uploads();phase.meshRemovals=meshChanges.removals();phase.sceneApplied=changed;
            range=bounds.range();previous=frame.sections();publicationOwner=delta==null?null:delta.owner();publicationRevision=delta==null?0:delta.revision();
            return changed;
        }finally{ComponentTiming.end("scene.residentDelta",started);}
    }
    private static boolean recyclable(TerrainMesh mesh){
        return mesh.layer==net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID&&!mesh.hasEmissiveVertices();
    }
    private boolean update(TerrainFrame.Section section,AtlasReader atlas,SceneTransaction.Builder transaction,RenderPhaseEvent phase,Node node,boolean moved){
        var source=section.mesh();boolean fresh=node==null,changed=false;
        if(fresh){var key=section.location();node=new Node(nextInstance++,key);nodes.put(key,node);}
        if(fresh||moved||node.sourceId!=source.id){
            var prior=node.source==null?null:node.source.get();
            boolean same=!fresh&&node.fingerprint==source.shadowFingerprint&&(prior!=null
                ?MeshConverter.sameShadowInputs(prior,source):MeshConverter.sameShadowAssetInputs(node.geometry.asset(),source,atlas));
            if(!same){
                long meshId=node.geometry!=null&&node.geometry.users()==1?node.geometry.asset().id():nextMesh++;
                node.geometry=meshes.replace(node.geometry,MeshConverter.convert(source,atlas,meshId));
                ComponentTiming.count("scene.residentGeometryChanges",1);if(fresh)phase.newInstances++;else phase.meshReplacements++;changed=true;
            }
            if(changed||moved){
                int rayMask=source.layer.translucent()?2:3;
                transaction.upsert(SceneInstance.builder(node.id,node.geometry.asset().id()).transform(node.transform).visibilityMask(rayMask).build());
                changed=true;
            }
            node.source=new WeakReference<>(source);node.sourceId=source.id;node.fingerprint=source.shadowFingerprint;
            torchEmitters.replace(section,atlas);
            node.recyclable=recyclable(source);
            bounds.change(node.bounds,-1);
            node.bounds=new BlockLightIndex.SectionRange(lightSection(section.x(),source.minX,-1),lightSection(section.y(),source.minY,-1),lightSection(section.z(),source.minZ,-1),
                lightSection(section.x(),source.maxX,1),lightSection(section.y(),source.maxY,1),lightSection(section.z(),source.maxZ,1));
            bounds.change(node.bounds,1);
        }
        if(fresh||moved||node.visibility!=section.visibility()){
            node.visibility=section.visibility();
            int roles=SHADOW|DOUBLE_SIDED_SHADOW;
            if(!source.layer.translucent()) {
                roles|=RECEIVER|BOUNCE;
                // The gain is composed onto the raster receiver. A backface that
                // the terrain pipeline discarded cannot supply its lighting.
                if(source.layer.pipeline().isCull())roles|=CULL_RECEIVER_BACKFACES;
            }
            attributes.add(new NativeLightingPublication.Instance(node.id,roles,
                Math.max(0,node.visibility),0,1,1,0,0));
        }
        node.seen=epoch;return changed;
    }
    private void remove(Node node,SceneTransaction.Builder transaction){
        transaction.removeInstance(node.id);meshes.release(node.geometry);bounds.change(node.bounds,-1);
        ComponentTiming.count("scene.residentRetired",1);
    }
    private static int lightSection(int origin,float local,int margin){
        if(!Float.isFinite(local))return margin<0?Integer.MIN_VALUE:Integer.MAX_VALUE;
        return (int)Math.clamp(Math.floor((origin+(double)local+margin*.01)/16.0)+margin,(double)Integer.MIN_VALUE,(double)Integer.MAX_VALUE);
    }
    List<NativeLightingPublication.Instance> attributes(){return attributes;}
    List<OpticalTriangleEmitter> opticalTriangleEmitters(AtlasReader atlas){return torchEmitters.snapshot(atlas);}
    BlockLightIndex.SectionRange lightRange(){return range;}
    int size(){return nodes.size();}
    void reset(){nodes.clear();meshes.reset();torchEmitters.reset();bounds.clear();attributes.clear();previous=null;range=null;epoch=publicationRevision=0;publicationOwner=null;}
}
