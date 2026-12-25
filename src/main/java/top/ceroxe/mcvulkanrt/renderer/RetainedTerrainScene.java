package top.ceroxe.mcvulkanrt.renderer;

import java.lang.ref.WeakReference;
import java.util.*;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;

/** Native chunk/layer lifetime owns the scene; publications contain only changed slots. */
final class RetainedTerrainScene {
    private static final net.minecraft.client.renderer.chunk.ChunkSectionLayer CUTOUT=net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT;
    private static final int RECEIVER = 1, SHADOW = 2, BOUNCE = 4, CULL_RECEIVER_BACKFACES = 8, DOUBLE_SIDED_SHADOW = 16;
    private static final class Node {
        final long id;AffineTransform transform;
        TerrainFrame.Location location;WindTerrainMesh wind;long boundCutout=-1;
        WeakReference<TerrainMesh> source;long sourceId;int fingerprint;float visibility;
        AtlasReader materialAtlas;long materialEpoch;
        TerrainMesh wakeSource;long wakeCharge;
        SlotTransfer transfer;
        boolean hidden,fullOpaqueCoverage;
        MeshConverter.Residency.Lease geometry;long seen;BlockLightIndex.SectionRange bounds;boolean recyclable,emissive;
        Node(long id,TerrainFrame.Location location){this.id=id;place(location);}
        void place(TerrainFrame.Location location){
            this.location=location;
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
    private final Set<Node> windOverhangs=new HashSet<>(),windNearby=new HashSet<>(),windDirty=new HashSet<>();
    private TerrainWind.Frame previousWind=TerrainWind.Frame.STILL;
    private final ParkedLeaves<TerrainFrame.Location,Node> parked=new ParkedLeaves<>(192,16L*1024*1024);
    private record SlotTransfer(TerrainFrame.Location origin,ViewAreaDepartures.Ticket ticket,Node donor) {}
    private final Long2ObjectOpenHashMap<SlotTransfer> slotTargets=new Long2ObjectOpenHashMap<>();
    private static final long MAX_WAKE_SOURCE_BYTES=16L*1024*1024;
    private long wakeSourceBytes,exactSourceWakes;
    private final MeshConverter.Residency meshes=new MeshConverter.Residency();
    private final RetainedTorchEmitters torchEmitters=new RetainedTorchEmitters();
    private final Bounds bounds=new Bounds();
    private final ArrayDeque<Node> vacated=new ArrayDeque<>();
    private final ArrayList<Node> newlyParked=new ArrayList<>();
    private List<TerrainFrame.Section> previous;
    private final ArrayList<NativeLightingPublication.Instance> attributes=new ArrayList<>();
    private long epoch,nextMesh=1L<<36,nextInstance=1L<<40,publicationRevision;
    private Object publicationOwner;
    private BlockLightIndex.SectionRange range;
    boolean synchronize(TerrainFrame frame,AtlasReader atlas,SceneTransaction.Builder transaction){
        return synchronize(frame,atlas,transaction,TerrainWind.Frame.STILL);
    }
    boolean synchronize(TerrainFrame frame,AtlasReader atlas,SceneTransaction.Builder transaction,TerrainWind.Frame wind){
        attributes.clear();
        var delta=frame.sceneDelta();
        if(frame.sections()==previous&&(delta==null?publicationOwner==null:delta.owner()==publicationOwner&&delta.revision()==publicationRevision)){
            ComponentTiming.count("scene.residentStableFrames",1);
            boolean changed=synchronizeWind(wind,transaction);
            if(!retireParked(false,transaction))return changed;
            meshes.flush(transaction);return true;
        }
        long started=ComponentTiming.start();
        try(var phase=RenderPhaseEvent.start("scene-sync")){
            boolean incremental=delta!=null&&delta.owner()==publicationOwner&&delta.previousRevision()==publicationRevision;
            if(phase!=null){
                phase.incrementalScene=incremental;
                phase.inputSections=incremental?delta.upserts().size():frame.sections().size();
                phase.removedSections=incremental?delta.removals().size():0;
            }
            boolean changed=false;epoch++;
            if(incremental){
                for(var key:delta.removals()){
                    var node=nodes.remove(key);if(node==null)continue;
                    boolean hadTorchFaces=torchEmitters.remove(key);
                    var ticket=delta.rotations().get(key.sectionKey());
                    if(ticket!=null&&!hadTorchFaces&&!node.emissive&&!usesTorchMaterial(node,atlas)
                            &&parked.park(key,node,ticket,node.geometry.payloadBytes())){
                        if(node.location.layer()==CUTOUT){
                            windDirty.remove(node);windNearby.remove(node);windOverhangs.remove(node);
                        }
                        retainWakeSource(node);
                        if(node.recyclable&&node.geometry.users()==1){
                            node.transfer=new SlotTransfer(key,ticket,node);
                            slotTargets.put(ticket.destination(),node.transfer);
                            if(phase!=null)phase.parkedSlotTargets++;
                        }
                        ComponentTiming.count("scene.viewAreaTerrainParks",1);
                        bounds.change(node.bounds,-1);node.bounds=null;
                        node.hidden=true;newlyParked.add(node);
                        continue;
                    }
                    if(node.recyclable&&node.geometry.users()==1)vacated.addLast(node);
                    else {remove(node,transaction);changed=true;}
                }
                try {
                    for(var section:delta.upserts()){
                        var key=section.location();var node=nodes.get(key);boolean moved=false;
                        boolean waking=false;
                        if(node==null&&(node=parked.wake(key,delta.rotations().get(key.sectionKey())))!=null){
                            forgetSlotTarget(node);
                            node.hidden=false;nodes.put(key,node);waking=true;
                        }
                        MeshConverter.Residency.Lease transferred=null;
                        if(node==null&&recyclable(section.mesh())){
                            node=vacated.pollFirst();
                            if(node!=null){
                                node.place(key);nodes.put(key,node);moved=true;
                                ComponentTiming.count("scene.residentRelocated",1);
                            }else if(!slotTargets.isEmpty()&&(node=takeSlotMesh(key,transaction))!=null){
                                nodes.put(key,node);moved=true;transferred=node.geometry;
                            }
                        }
                        changed|=update(section,atlas,transaction,phase,node,moved,waking);
                        if(phase!=null&&transferred!=null){
                            phase.movedSlotMeshes++;
                            if(node.geometry==transferred)phase.unchangedSlotMeshes++;else phase.replacedSlotMeshes++;
                        }
                        if(ComponentTiming.ENABLED&&transferred!=null)
                            ComponentTiming.count(node.geometry==transferred?"scene.slotMeshUnchanged":"scene.slotMeshReplaced",1);
                    }
                } finally {
                    for(var node:vacated)remove(node,transaction);
                    changed|=!vacated.isEmpty();vacated.clear();
                }
                ComponentTiming.count("scene.residentDeltaNodes",delta.upserts().size()+delta.removals().size());
            }else{
                for(var section:frame.sections())changed|=update(section,atlas,transaction,phase,nodes.get(section.location()),false,false);
                for(var iterator=nodes.entrySet().iterator();iterator.hasNext();){var entry=iterator.next();var node=entry.getValue();if(node.seen==epoch)continue;
                    torchEmitters.remove(entry.getKey());
                    remove(node,transaction);iterator.remove();changed=true;
                }
                ComponentTiming.count("scene.residentSnapshotNodes",frame.sections().size());
            }
            changed|=synchronizeWind(wind,transaction);
            changed|=retireParked(!incremental,transaction);
            for(var parkedNode:newlyParked)if(parkedNode.hidden){
                changed|=parkWind(parkedNode,transaction);
                attributes.add(new NativeLightingPublication.Instance(parkedNode.id,0,0,0,0,0,0,0));
            }
            var meshChanges=meshes.flush(transaction,phase!=null);changed|=meshChanges.changed();
            if(phase!=null){phase.meshUploads=meshChanges.uploads();phase.meshRemovals=meshChanges.removals();
                phase.payloadBytes=meshChanges.exportedBytes();phase.sceneApplied=changed;}
            range=bounds.range();previous=frame.sections();publicationOwner=delta==null?null:delta.owner();publicationRevision=delta==null?0:delta.revision();
            return changed;
        }finally{newlyParked.clear();ComponentTiming.end("scene.residentDelta",started);}
    }
    private static boolean recyclable(TerrainMesh mesh){
        return mesh.layer==net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID&&!mesh.hasEmissiveVertices();
    }
    private void forgetSlotTarget(Node node){
        if(node.transfer==null)return;
        slotTargets.remove(node.transfer.ticket.destination(),node.transfer);
        node.transfer=null;
    }
    /** Reuse the exclusive mesh definition. Each new world position starts its own motion history. */
    private Node takeSlotMesh(TerrainFrame.Location destination,SceneTransaction.Builder transaction){
        var slot=slotTargets.get(destination.sectionKey());
        if(slot==null||!slot.ticket.pending()||slot.donor.geometry.users()!=1)return null;
        var donor=parked.take(slot.origin,slot.ticket);
        if(donor==null)throw new IllegalStateException("Terrain slot target lost its parked mesh");
        forgetSlotTarget(donor);
        takeWakeSource(donor);
        donor.hidden=false;
        transaction.removeInstance(donor.id);
        var arriving=new Node(nextInstance++,destination);
        arriving.geometry=donor.geometry;arriving.fingerprint=donor.fingerprint;
        return arriving;
    }
    // Torch materials can emit independently of the explicit optical emitter list.
    private static boolean usesTorchMaterial(Node node,AtlasReader atlas){
        var tile=atlas==null?null:atlas.torchTile();if(tile==null)return false;
        var materials=node.geometry.asset().triangleMaterialIds();
        while(materials.hasRemaining()){
            long id=materials.get();
            if(id==tile.opaqueMaterialId()||id==tile.materialId(false)||id==tile.materialId(true))return true;
        }
        return false;
    }
    private boolean retireParked(boolean all,SceneTransaction.Builder transaction){
        return parked.retire(all,(key,node)->{
            forgetSlotTarget(node);
            takeWakeSource(node);
            node.hidden=false;
            if(node.wind!=null&&node.wind.published)transaction.removeMesh(node.wind.id);
            transaction.removeInstance(node.id);meshes.release(node.geometry);
        });
    }
    private static boolean parkWind(Node node,SceneTransaction.Builder transaction){
        var wind=node.wind;node.wind=null;
        if(wind==null||!wind.published)return false;
        // A dormant owner holds only the base lease, never a frame-dependent
        // mesh that could wake at an old pose. Don't rebind a same-frame wake.
        long base=node.geometry.asset().id();
        transaction.upsert(SceneInstance.builder(node.id,base).transform(node.transform).visibilityMask(rayMask(false)).build());
        transaction.removeMesh(wind.id);node.boundCutout=base;
        return true;
    }
    private void retainWakeSource(Node node){
        var source=node.source.get();
        if(source==null)return;
        // Pinning a source can also keep its two weak atlas-cache entries alive. Each
        // tile array has at most one reference per quad. Charge eight bytes per reference.
        long charge=source.ownedArrayBytes()+16L*(source.vertexCount/4)+256;
        if(charge>MAX_WAKE_SOURCE_BYTES-wakeSourceBytes)return;
        node.wakeCharge=charge;node.wakeSource=source;wakeSourceBytes+=charge;
    }
    private TerrainMesh takeWakeSource(Node node){
        var source=node.wakeSource;node.wakeSource=null;
        wakeSourceBytes-=node.wakeCharge;node.wakeCharge=0;return source;
    }
    private boolean update(TerrainFrame.Section section,AtlasReader atlas,SceneTransaction.Builder transaction,RenderPhaseEvent phase,Node node,boolean moved,boolean waking){
        var source=section.mesh();boolean fresh=node==null,changed=false;
        if(fresh){var key=section.location();node=new Node(nextInstance++,key);nodes.put(key,node);}
        if(fresh||moved||waking||node.sourceId!=source.id){
            var prior=node.source==null?null:node.source.get();
            // Sparse roughness-only UVs can depend on atlas texture readiness. Verify their export.
            var proof=waking?takeWakeSource(node):null;
            boolean exactWake=proof!=null&&(source.roughness()==null||source.hasAtlasCenters()&&atlas!=null)
                    &&source.sameCapturedInputs(proof);
            if(waking){
                if(exactWake)exactSourceWakes++;
                ComponentTiming.count(exactWake?"scene.viewAreaWakeProofHits":"scene.viewAreaWakeExportChecks",1);
            }
            boolean same=exactWake||!fresh&&node.fingerprint==source.shadowFingerprint&&(prior!=null&&!waking
                ?MeshConverter.sameShadowInputs(prior,source):MeshConverter.sameShadowAssetInputs(node.geometry.asset(),source,atlas));
            long boundMesh=node.geometry==null?-1:node.geometry.asset().id();
            long atlasEpoch=atlas==null?0:atlas.generation();
            boolean relit=!fresh&&!moved&&!waking&&source.relights(node.sourceId)&&node.materialAtlas==atlas
                    &&node.materialEpoch==atlasEpoch&&(source.roughness()==null||source.hasAtlasCenters()&&atlas!=null);
            if(!same){
                long meshId=node.geometry!=null&&node.geometry.users()==1?node.geometry.asset().id():nextMesh++;
                var asset=relit?node.geometry.asset().withAdoptedLightmap(meshId,source.exportedLightmap())
                        :MeshConverter.convert(source,atlas,meshId);
                node.geometry=meshes.replace(node.geometry,asset);
                ComponentTiming.count(relit?"scene.residentLightmapEdits":"scene.residentGeometryChanges",1);
                if(phase!=null){if(fresh)phase.newInstances++;else phase.meshReplacements++;}
                changed=true;
            }
            // Updating a definition affects its existing users. Only a new binding or
            // a different transform needs its own instance publication in the same transaction.
            if(source.layer==CUTOUT){
                if(source.minX< -16||source.minY< -16||source.minZ< -16||source.maxX>32||source.maxY>32||source.maxZ>32)
                    windOverhangs.add(node);
                else windOverhangs.remove(node);
                windDirty.add(node);
            }else if(fresh||moved||node.geometry.asset().id()!=boundMesh){
                int rayMask=rayMask(source.layer.translucent());
                transaction.upsert(SceneInstance.builder(node.id,node.geometry.asset().id()).transform(node.transform).visibilityMask(rayMask).build());
                changed=true;
            }
            node.source=new WeakReference<>(source);node.sourceId=source.id;node.fingerprint=source.shadowFingerprint;
            if(!exactWake&&!relit)torchEmitters.replace(section,atlas);
            node.materialAtlas=atlas;node.materialEpoch=atlasEpoch;
            node.recyclable=recyclable(source);
            node.emissive=source.hasEmissiveVertices();
            var nextBounds=new BlockLightIndex.SectionRange(lightSection(section.x(),source.minX,-1),lightSection(section.y(),source.minY,-1),lightSection(section.z(),source.minZ,-1),
                lightSection(section.x(),source.maxX,1),lightSection(section.y(),source.maxY,1),lightSection(section.z(),source.maxZ,1));
            if(!nextBounds.equals(node.bounds)){
                bounds.change(node.bounds,-1);
                node.bounds=nextBounds;
                bounds.change(nextBounds,1);
            }
        }
        boolean fullOpaqueCoverage=source.layer==net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID
                && !source.hasEmissiveVertices();
        if(fresh||moved||waking||node.visibility!=section.visibility()||node.fullOpaqueCoverage!=fullOpaqueCoverage){
            node.fullOpaqueCoverage=fullOpaqueCoverage;
            node.visibility=section.visibility();
            int roles=SHADOW|DOUBLE_SIDED_SHADOW;
            if(fullOpaqueCoverage)roles|=NativeLightingPublication.Instance.FULL_OPAQUE_COVERAGE;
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
    // The adapter intersects this traversal mask with the roles published
    // above. Mask 3 silently drops the already-declared one-bounce role 4.
    static int rayMask(boolean translucent){return translucent?SHADOW:RECEIVER|SHADOW|BOUNCE;}
    private void remove(Node node,SceneTransaction.Builder transaction){
        windDirty.remove(node);windNearby.remove(node);windOverhangs.remove(node);
        if(node.wind!=null&&node.wind.published)transaction.removeMesh(node.wind.id);
        transaction.removeInstance(node.id);meshes.releaseDeparted(node.geometry);bounds.change(node.bounds,-1);
        ComponentTiming.count("scene.residentRetired",1);
    }
    private static int lightSection(int origin,float local,int margin){
        if(!Float.isFinite(local))return margin<0?Integer.MIN_VALUE:Integer.MAX_VALUE;
        return (int)Math.clamp(Math.floor((origin+(double)local+margin*.01)/16.0)+margin,(double)Integer.MIN_VALUE,(double)Integer.MAX_VALUE);
    }
    private boolean synchronizeWind(TerrainWind.Frame frame,SceneTransaction.Builder transaction){
        if(!frame.equals(previousWind)){
            windDirty.addAll(windNearby);previousWind=frame;
            if(frame.enabled()){
                // With ordinary local bounds in [-16,32], owners outside
                // four section steps cannot meet the 28-block wind envelope.
                // Overhanging mod meshes are tracked separately, never culled
                // merely because their compile origin is outside the stencil.
                int cx=(int)Math.floor(frame.eyeX()/16)*16,cy=(int)Math.floor(frame.eyeY()/16)*16,cz=(int)Math.floor(frame.eyeZ()/16)*16;
                for(int z=-48;z<=48;z+=16)for(int x=-48;x<=48;x+=16)for(int y=-48;y<=48;y+=16){
                    var local=nodes.get(new TerrainFrame.Location(cx+x,cy+y,cz+z,CUTOUT));
                    if(local!=null)windDirty.add(local);
                }
                windDirty.addAll(windOverhangs);
            }
        }
        boolean changed=false;
        for(var node:windDirty){
            var source=node.source.get();var origin=node.location;var base=node.geometry.asset();
            var owned=node.wind;long selected=base.id();
            boolean nearby=frame.enabled()&&source!=null&&frame.mayDeform(origin.x()+(double)source.minX,origin.y()+(double)source.minY,origin.z()+(double)source.minZ,
                    origin.x()+(double)source.maxX,origin.y()+(double)source.maxY,origin.z()+(double)source.maxZ);
            if(nearby){
                windNearby.add(node);
                if(owned==null||owned.weights!=frame.weights()||owned.base!=base||owned.source!=source){
                    var next=new WindTerrainMesh(base,source,frame.weights());
                    if(owned!=null){next.id=owned.id;next.published=owned.published;}
                    node.wind=owned=next;
                }
                if(owned.id==0&&owned.moves())owned.id=nextMesh++;
                var upload=owned.update(frame,origin);
                if(owned.displaced())selected=owned.id;
                if(upload!=null){transaction.upsert(upload);owned.published=true;changed=true;}
            }
            if(owned!=null&&owned.published&&selected!=owned.id){
                transaction.removeMesh(owned.id);owned.published=false;changed=true;
            }
            if(!nearby){node.wind=null;windNearby.remove(node);}
            if(node.boundCutout!=selected){
                transaction.upsert(SceneInstance.builder(node.id,selected).transform(node.transform).visibilityMask(rayMask(false)).build());
                node.boundCutout=selected;changed=true;
            }
        }
        windDirty.clear();return changed;
    }
    List<NativeLightingPublication.Instance> attributes(){return attributes;}
    List<OpticalTriangleEmitter> opticalTriangleEmitters(AtlasReader atlas){return torchEmitters.snapshot(atlas);}
    BlockLightIndex.SectionRange lightRange(){return range;}
    int size(){return nodes.size();}
    int parkedCount(){return parked.size();}
    long parkedBytes(){return parked.bytes()+wakeSourceBytes;}
    long exactSourceWakes(){return exactSourceWakes;}
    void reset(){nodes.clear();windOverhangs.clear();windNearby.clear();windDirty.clear();previousWind=TerrainWind.Frame.STILL;parked.clear();slotTargets.clear();wakeSourceBytes=exactSourceWakes=0;meshes.reset();torchEmitters.reset();bounds.clear();attributes.clear();previous=null;range=null;epoch=publicationRevision=0;publicationOwner=null;}
}
