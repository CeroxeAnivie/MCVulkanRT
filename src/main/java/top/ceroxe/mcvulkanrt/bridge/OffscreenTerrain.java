package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.block.entity.BlockEntity;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Native mesh update index; never scans the whole ViewArea on an ordinary frame. */
public final class OffscreenTerrain {
    private static volatile RotatingSectionStorage<RenderSection> owner;
    private static final IdentityHashMap<RenderSection,Entry> slots=new IdentityHashMap<>();
    private static final Long2ObjectOpenHashMap<Entry> nodes=new Long2ObjectOpenHashMap<>();
    private static final Long2ObjectOpenHashMap<CompileColumn> columns=new Long2ObjectOpenHashMap<>();
    private static final LongOpenHashSet changedColumns=new LongOpenHashSet();
    private static final ArrayList<Entry> compilePending=new ArrayList<>();
    private static final DirtySections<SectionUpdateTracker> sourceChanges=new DirtySections<>();
    private static final IdentityHashMap<RenderSection,Boolean> compileVisible=new IdentityHashMap<>();
    private static final Long2ObjectOpenHashMap<ColumnReadiness> columnReadiness=new Long2ObjectOpenHashMap<>();
    private static ClientLevel ownerLevel;
    private static SectionUpdateTracker compileTracker;
    private static long compileSubmissions,compileSourceChecks,compileColumnChecks,compileNeighborChecks;
    private static RenderSection[] previousCompileVisible=new RenderSection[0];
    private static int waitingLoaded,waitingNeighbors,waitingVisible;
    private static final TerrainMesh[] NO_MESHES=new TerrainMesh[0];
    private static final ArrayList<Entry> compiled=new ArrayList<>();
    private static final IdentityHashMap<Entry,List<BlockEntity>> renderableBlockEntities=new IdentityHashMap<>();
    private static final ConcurrentLinkedQueue<RenderSection> dirty=new ConcurrentLinkedQueue<>();
    private static final IdentityHashMap<RenderSection,Boolean> updates=new IdentityHashMap<>();
    private static long revision,drained;
    private static final boolean AUDIT=Boolean.getBoolean("mcvulkanrt.cacheAudit");
    private static Object residentOwner=new Object();
    private static long residentRevision;
    private static TerrainFrame.SceneDelta residentDelta;
    private static final IdentityHashMap<Entry,Boolean> residentDirty=new IdentityHashMap<>();
    private static final ResidentSections residentNodes=new ResidentSections();
    private static final ViewAreaDepartures departures=new ViewAreaDepartures();
    private static final Long2ObjectOpenHashMap<TerrainFrame.OpticalSection> opticalNodes=new Long2ObjectOpenHashMap<>();
    private static TerrainFrame.OpticalSections residentOptics=TerrainFrame.OpticalSections.EMPTY;
    private static java.util.Map<TerrainFrame.Location,TerrainFrame.Section> previousFades=java.util.Map.of();
    private static List<TerrainFrame.Section> residentVisibleSections=List.of();
    private static int incompleteSlots;
    private OffscreenTerrain() {}

    public static void own(RotatingSectionStorage<RenderSection> sections) {
        own(sections,Minecraft.getInstance().level);
    }
    static void own(RotatingSectionStorage<RenderSection> sections,ClientLevel level) {
        owner=null;clear();
        ownerLevel=level;
        // One initial enumeration per native ViewArea, not once per frame.
        sections.forEach(section->{var entry=new Entry(section);slots.put(section,entry);refresh(entry);});
        owner=sections;revision++;
    }
    public static void release(RotatingSectionStorage<RenderSection> sections) {
        if(owner==sections){
            if(AUDIT)top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("OFFSCREEN_INDEX: {}",statistics());
            owner=null;clear();
        }
    }
    /** Can be called by native upload workers; all indexing still happens on the render thread. */
    public static void changed(RenderSection section) { if(owner!=null)dirty.add(section); }
    // ViewArea repositions on the render thread. Inspect the old mesh BEFORE vanilla resets it.
    public static void moving(RenderSection section,long next){
        if(owner==null)return;
        var entry=slots.get(section);
        if(entry==null||entry.publishedChunk==null||residentDirty.containsKey(entry)||entry.node==next
                ||entry.node!=section.getSectionNode()||entry.mesh!=section.getSectionMesh())return;
        departures.moving(entry.node,next,entry.publishedChunk.get(),loadedChunk(entry.node));
    }
    private static ChunkAccess loadedChunk(long node){
        return ownerLevel==null?null:ownerLevel.getChunk(SectionPos.x(node),SectionPos.z(node),ChunkStatus.FULL,false);
    }
    private static ViewAreaDepartures.Slot slotState(long node){
        var entry=nodes.get(node);
        return entry==null?ViewAreaDepartures.Slot.ABSENT:entry.incomplete?ViewAreaDepartures.Slot.INCOMPLETE:ViewAreaDepartures.Slot.COMPLETE;
    }
    /** Native dirty events wake only their slot; no separate compile task or dirty-state ownership. */
    public static void sourceChanged(SectionUpdateTracker tracker,int x,int y,int z) {
        if(owner!=null){long node=SectionPos.asLong(x,y,z);departures.invalidate(node);sourceChanges.add(tracker,node);}
    }
    private static void clear() {
        departures.clear();
        residentOwner=new Object();residentRevision=0;residentDelta=null;residentDirty.clear();residentNodes.clear();
        opticalNodes.clear();residentOptics=TerrainFrame.OpticalSections.EMPTY;
        residentVisibleSections=List.of();previousFades=java.util.Map.of();
        for(var entry:slots.values())expireLayerLifetimes(entry);
        dirty.clear();updates.clear();slots.clear();compiled.clear();renderableBlockEntities.clear();columnReadiness.clear();
        nodes.clear();columns.clear();changedColumns.clear();compilePending.clear();sourceChanges.clear();compileVisible.clear();
        ownerLevel=null;compileTracker=null;
        previousCompileVisible=new RenderSection[0];
        waitingLoaded=waitingNeighbors=waitingVisible=0;
        incompleteSlots=0;
    }
    private static void refresh(Entry entry) {
        SectionMesh mesh=entry.nativeSection.getSectionMesh();
        long node=entry.nativeSection.getSectionNode();
        var origin=entry.nativeSection.getRenderOrigin();int x=origin.getX(),y=origin.getY(),z=origin.getZ();
        if(entry.mesh==mesh&&entry.node==node&&entry.x==x&&entry.y==y&&entry.z==z)return;
        boolean meshChanged=entry.mesh!=mesh,originChanged=entry.x!=x||entry.y!=y||entry.z!=z;
        boolean hadGeometry=entry.meshes.length!=0;
        boolean hadOptics=!entry.optics.isEmpty();
        if(originChanged||entry.node!=node)expireLayerLifetimes(entry);
        wake(entry);
        if(entry.node!=node) {
            if(nodes.get(entry.node)==entry)nodes.remove(entry.node);
            moveColumn(entry,column(node));entry.node=node;nodes.put(node,entry);
        }
        entry.mesh=mesh;entry.x=x;entry.y=y;entry.z=z;
        if(meshChanged||originChanged){
            var blockEntities=mesh.getRenderableBlockEntities();
            if(blockEntities.isEmpty())renderableBlockEntities.remove(entry);
            else renderableBlockEntities.put(entry,blockEntities);
        }
        boolean complete=mesh==CompiledSectionMesh.EMPTY||mesh instanceof CompiledTerrain terrain&&terrain.mcvulkanrt$complete();
        if(!complete&&!entry.incomplete)incompleteSlots++;
        else if(complete&&entry.incomplete)incompleteSlots--;
        entry.incomplete=!complete;
        if(meshChanged){
            if(mesh instanceof CompiledTerrain terrain&&terrain.mcvulkanrt$complete()){
                entry.meshes=terrain.mcvulkanrt$meshes().values().toArray(TerrainMesh[]::new);
                entry.optics=terrain.mcvulkanrt$opticalMedia();
            }else{entry.meshes=NO_MESHES;entry.optics=List.of();}
        }
        refreshLayerLifetimes(entry);
        if(entry.meshes.length==0&&entry.index>=0) {
            int index=entry.index,last=compiled.size()-1;
            Entry moved=compiled.remove(last);
            if(index!=last){compiled.set(index,moved);moved.index=index;}
            entry.index=-1;
        }else if(entry.meshes.length!=0&&entry.index<0){entry.index=compiled.size();compiled.add(entry);}
        if((meshChanged||originChanged)&&(hadGeometry||entry.meshes.length!=0||hadOptics||!entry.optics.isEmpty()))
            residentDirty.put(entry,Boolean.TRUE);
        revision++;
    }
    private static void drain() {
        RenderSection section;while((section=dirty.poll())!=null)updates.put(section,Boolean.TRUE);
        for(var changed:updates.keySet()) {var entry=slots.get(changed);if(entry!=null){refresh(entry);drained++;}}
        updates.clear();
    }
    static void forEachRenderableBlockEntity(ClientLevel level,Consumer<BlockEntity> visitor){
        if(owner==null||ownerLevel!=level)return;
        drain();
        for(var entry:renderableBlockEntities.entrySet()){
            var section=entry.getKey();
            if(section.node!=section.nativeSection.getSectionNode()||section.mesh!=section.nativeSection.getSectionMesh())continue;
            for(var blockEntity:entry.getValue())if(SectionPos.asLong(blockEntity.getBlockPos())==section.node)visitor.accept(blockEntity);
        }
    }
    private static void wake(Entry entry) {
        if(entry.waitReason==1||entry.waitReason==2)entry.compileColumn.waiting.clear(entry.columnIndex);
        if(entry.waitReason==1)waitingLoaded--;else if(entry.waitReason==2)waitingNeighbors--;else if(entry.waitReason==3)waitingVisible--;
        entry.waitReason=0;
        if(entry.pendingIndex<0){entry.pendingIndex=compilePending.size();compilePending.add(entry);}
    }
    private static void sleep(Entry entry) {
        int index=entry.pendingIndex,last=compilePending.size()-1;
        Entry moved=compilePending.remove(last);
        if(index!=last){compilePending.set(index,moved);moved.pendingIndex=index;}
        entry.pendingIndex=-1;
    }
    private static void waitFor(Entry entry,int reason) {
        sleep(entry);entry.waitReason=reason;
        if(reason==1||reason==2)entry.compileColumn.waiting.set(entry.columnIndex);
        if(reason==1)waitingLoaded++;else if(reason==2)waitingNeighbors++;else if(reason==3)waitingVisible++;
    }
    private static long column(long node) {return SectionPos.asLong(SectionPos.x(node),0,SectionPos.z(node));}
    private static void moveColumn(Entry entry,long nextColumn) {
        var previous=entry.compileColumn;
        if(previous!=null) {
            previous.remove(entry);
            if(previous.entries.isEmpty())columns.remove(entry.column);
        }
        var next=columns.get(nextColumn);
        if(next==null){next=new CompileColumn();columns.put(nextColumn,next);}
        entry.column=nextColumn;next.add(entry);
    }
    /**
     * Only augments the native extraction candidate list. MC still owns region snapshots, native
     * neighbor checks, setNotDirty, scheduling, cancellation and mesh publication. Unknown new
     * geometry has no sound finite AABB: it is conservatively a possible caster until compiled.
     */
    public static ObjectArrayList<RenderSection> compilationCandidates(ObjectArrayList<RenderSection> visible,
            ClientLevel level,SectionUpdateTracker tracker) {
        long start=ComponentTiming.start(),beforeChecks=compileSourceChecks,beforeSubmissions=compileSubmissions;
        long beforeColumns=compileColumnChecks,beforeNeighbors=compileNeighborChecks;
        try{return collectCompilationCandidates(visible,level,tracker);}
        finally {
            // Include the per-extraction scratch cleanup in the same module timing boundary.
            columnReadiness.clear();
            ComponentTiming.end("offscreen.schedule",start);
            ComponentTiming.count("offscreen.sourceChecks",compileSourceChecks-beforeChecks);
            ComponentTiming.count("offscreen.compileCandidates",compileSubmissions-beforeSubmissions);
            ComponentTiming.count("offscreen.sourceColumns",compileColumnChecks-beforeColumns);
            ComponentTiming.count("offscreen.neighborColumns",compileNeighborChecks-beforeNeighbors);
        }
    }
    private static ObjectArrayList<RenderSection> collectCompilationCandidates(ObjectArrayList<RenderSection> visible,
            ClientLevel level,SectionUpdateTracker tracker) {
        if(owner==null||level==null||level!=ownerLevel||tracker==null)return visible;
        long phase=ComponentTiming.start();drain();ComponentTiming.end("offscreen.scheduleDrain",phase);
        phase=ComponentTiming.start();
        if(compileTracker!=tracker) {
            compileTracker=tracker;
            for(var entry:slots.values())wake(entry);
        }
        var sourceNodes=sourceChanges.take(tracker);
        if(sourceNodes!=null)for(var iterator=sourceNodes.iterator();iterator.hasNext();){
            long changedNode=iterator.nextLong();
            var entry=nodes.get(changedNode);
            if(entry!=null){wake(entry);}
            changedColumns.add(column(changedNode));
        }
        // Native readiness is column-wide. Only a changed column's eight neighbors can unlock;
        // many per-y native dirty notices collapse to one column event in this extraction.
        long wakeColumns=0,wakeSlots=0;
        for(var iterator=changedColumns.iterator();iterator.hasNext()&&(waitingLoaded!=0||waitingNeighbors!=0);) {
            long changedColumn=iterator.nextLong();int x=SectionPos.x(changedColumn),z=SectionPos.z(changedColumn);
            for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++) {
                long key=SectionPos.asLong(x+dx,0,z+dz);var nearby=columns.get(key);
                if(nearby==null)continue;
                // No new waiters are added until candidate selection below. Once drained,
                // another notification for this column doesn't need a per-frame visited entry.
                int woken=nearby.wakeWaiting(OffscreenTerrain::wake);
                if(woken!=0){wakeColumns++;wakeSlots+=woken;}
            }
        }
        changedColumns.clear();
        ComponentTiming.end("offscreen.scheduleEvents",phase);
        ComponentTiming.count("offscreen.wokenColumns",wakeColumns);ComponentTiming.count("offscreen.wokenSlots",wakeSlots);
        phase=ComponentTiming.start();
        if(!sameCompileVisible(visible)) {
            compileVisible.clear();for(var section:visible)compileVisible.put(section,Boolean.TRUE);
            for(var section:previousCompileVisible)if(!compileVisible.containsKey(section)) {
                var entry=slots.get(section);if(entry!=null&&entry.waitReason==3)wake(entry);
            }
            previousCompileVisible=visible.toArray(RenderSection[]::new);
        }
        ComponentTiming.end("offscreen.scheduleVisible",phase);
        if(compilePending.isEmpty())return visible;
        phase=ComponentTiming.start();
        ObjectArrayList<RenderSection> result=null;
        for(int i=compilePending.size()-1;i>=0;i--) {
            var entry=compilePending.get(i);var section=entry.nativeSection;
            if(section.getSectionNode()!=entry.node){changed(section);sleep(entry);continue;}
            var state=tracker.getDirtyState(entry.node);
            if(state==null||!state.isDirty()){sleep(entry);continue;}
            // Native extraction may still defer a visible UNCOMPILED slot for missing neighbors.
            // Keep it pending so leaving the visible set cannot lose its future offscreen work.
            if(compileVisible.containsKey(section)){waitFor(entry,3);continue;}
            compileSourceChecks++;
            ColumnReadiness ready=columnReadiness.get(entry.column);
            if(ready==null){ready=new ColumnReadiness();columnReadiness.put(entry.column,ready);}
            if(!ready.sourceResolved) {
                ready.chunk=level.getChunk(SectionPos.x(entry.node),SectionPos.z(entry.node),ChunkStatus.FULL,false);
                ready.sourceResolved=true;compileColumnChecks++;
            }
            var chunk=ready.chunk;
            if(chunk==null){waitFor(entry,1);continue;}
            int index=chunk.getSectionIndexFromSectionY(SectionPos.y(entry.node));
            // Match SectionCopy's native empty path. Debug worlds synthesize blocks from air.
            if(!level.isDebug()&&(index<0||index>=chunk.getSections().length||chunk.getSection(index).hasOnlyAir())) {
                sleep(entry);continue;
            }
            // MC hasAllNeighbors depends only on x/z FULL chunks and zero-node column lighting.
            if(ready.neighbors==0){ready.neighbors=(byte)(tracker.hasAllNeighbors(level,entry.node)?2:1);compileNeighborChecks++;}
            if(ready.neighbors==1){waitFor(entry,2);continue;}
            if(result==null){result=new ObjectArrayList<>(visible.size()+compilePending.size());result.addAll(visible);}
            result.add(section);compileSubmissions++;sleep(entry);
        }
        ComponentTiming.end("offscreen.scheduleCandidates",phase);
        return result==null?visible:result;
    }
    private static boolean sameCompileVisible(ObjectArrayList<RenderSection> visible) {
        if(previousCompileVisible.length!=visible.size())return false;
        for(int i=0;i<visible.size();i++)if(previousCompileVisible[i]!=visible.get(i))return false;
        return true;
    }
    /** Stable all-direction scene. A directional shadow footprint cannot
     * reject secondary terminals or their blockers; publish every live layer.
     * Raster selection contributes fade overrides, never membership. */
    public static TerrainFrame residentFrame(long sequence,boolean complete,List<TerrainFrame.Section> visible){
        return new TerrainFrame(sequence,complete,residentSections(visible),residentDelta,residentOptics);
    }
    public static List<TerrainFrame.Section> residentSections(List<TerrainFrame.Section> visible){
        long started=ComponentTiming.start();
        try{
            drain();
            var rotations=departures.advance(OffscreenTerrain::loadedChunk,OffscreenTerrain::slotState);
            if(residentDelta!=null&&residentDirty.isEmpty()&&visible.isEmpty()&&previousFades.isEmpty()){
                ComponentTiming.count("scene.residentNativeMeshes",residentVisibleSections.size());
                return residentVisibleSections;
            }
            publishOpticalSections(rotations);
            var changed=new java.util.LinkedHashMap<TerrainFrame.Location,TerrainFrame.Section>();
            var removed=new java.util.LinkedHashSet<TerrainFrame.Location>();
            // Resolve all slot owners before deleting anything: two slots can exchange coordinates in one frame.
            for(var entry:residentDirty.keySet())removed.addAll(entry.residentPublished);
            for(var entry:residentDirty.keySet()){
                var current=new ArrayList<TerrainFrame.Location>();
                for(var mesh:entry.meshes){
                    var section=mesh.section(entry.x,entry.y,entry.z,1);var key=section.location();
                    current.add(key);removed.remove(key);
                    var previous=residentNodes.get(key);
                    if(previous==null||previous.mesh()!=mesh){residentNodes.put(key,section);changed.put(key,section);}
                }
                entry.residentPublished=List.copyOf(current);
                var chunk=current.isEmpty()&&entry.optics.isEmpty()?null:loadedChunk(entry.node);
                entry.publishedChunk=chunk==null?null:new java.lang.ref.WeakReference<>(chunk);
            }
            residentDirty.clear();
            for(var key:removed)residentNodes.remove(key);
            java.util.Map<TerrainFrame.Location,TerrainFrame.Section> fades=null;
            for(var section:visible)if(section.visibility()!=1){
                if(fades==null)fades=new java.util.HashMap<>();fades.put(section.location(),section);
            }
            if(fades==null)fades=java.util.Map.of();
            for(var old:previousFades.keySet())if(!fades.containsKey(old)){
                var current=residentNodes.get(old);
                if(current!=null&&current.visibility()!=1){current=current.mesh().section(current.x(),current.y(),current.z(),1);residentNodes.put(old,current);changed.put(old,current);}
            }
            for(var fade:fades.entrySet()){
                var current=residentNodes.get(fade.getKey());var next=fade.getValue();
                if(current!=null&&current.mesh()==next.mesh()&&!current.equals(next)){
                    residentNodes.put(fade.getKey(),next);changed.put(fade.getKey(),next);
                }
            }
            previousFades=fades;
            if(!changed.isEmpty()||!removed.isEmpty()||residentDelta==null){
                long before=residentRevision++;
                residentDelta=new TerrainFrame.SceneDelta(residentOwner,residentRevision,before,List.copyOf(changed.values()),List.copyOf(removed),rotations);
                residentVisibleSections=residentNodes.snapshot();
            }
            ComponentTiming.count("scene.residentNativeMeshes",residentVisibleSections.size());
            ComponentTiming.count("scene.residentPublishedChanges",changed.size()+removed.size());
            return residentVisibleSections;
        }finally{ComponentTiming.end("offscreen.residentPublication",started);}
    }

    private static void publishOpticalSections(java.util.Map<Long,ViewAreaDepartures.Ticket> rotations){
        LongOpenHashSet removals=null;
        ArrayList<TerrainFrame.OpticalSection> upserts=null;
        for(var entry:residentDirty.keySet()){
            var previous=entry.publishedOptics;
            if(previous==null)continue;
            if(!entry.optics.isEmpty()&&previous.x()==entry.x&&previous.y()==entry.y&&previous.z()==entry.z
                    &&previous.media()==entry.optics)continue;
            opticalNodes.remove(previous.key(),previous);
            if(removals==null)removals=new LongOpenHashSet();
            removals.add(previous.key());entry.publishedOptics=null;
        }
        for(var entry:residentDirty.keySet())if(entry.publishedOptics==null&&!entry.optics.isEmpty()){
            var next=new TerrainFrame.OpticalSection(entry.x,entry.y,entry.z,entry.optics);
            opticalNodes.put(next.key(),next);entry.publishedOptics=next;
            if(removals!=null)removals.remove(next.key());
            if(upserts==null)upserts=new ArrayList<>();
            upserts.add(next);
        }
        if(removals==null&&upserts==null)return;
        long previous=residentOptics.revision();
        residentOptics=new TerrainFrame.OpticalSections(residentOwner,previous+1,previous,List.copyOf(opticalNodes.values()),
            upserts==null?List.of():upserts,removals==null?List.of():List.copyOf(removals),rotations);
    }
    public record Statistics(long revision,int nativeSlots,int compiledSlots,int incompleteNativeSlots,int residentMeshes,long nativeUpdates,int compilePendingSlots,int waitingLoaded,int waitingNeighbors,long compileSubmissions,long compileSourceChecks,int waitingVisible,long compileColumnChecks,long compileNeighborChecks) {}
    /** Advances only when drained native meshes/origins change; camera yaw does not invalidate it. */
    public static long sourceRevision(){return revision;}

    /** Constant-time native-lifetime check after publication drained slot events; never loads a chunk. */
    public static boolean retainsSource(TerrainMesh source,int x,int y,int z) {
        // Custom integrations without a native owner remain bounded by the asset budget.
        if(owner==null)return true;
        var entry=nodes.get(SectionPos.asLong(x>>4,y>>4,z>>4));
        if(entry==null||entry.x!=x||entry.y!=y||entry.z!=z)return false;
        for(var current:entry.meshes)if(current==source)return true;
        return false;
    }

    public static final class LayerLifetime {
        private boolean retained;
        private LayerLifetime(boolean retained){
            this.retained=retained;
        }
        public boolean retained(){return retained;}
    }
    private static final LayerLifetime UNMANAGED_LAYER=new LayerLifetime(true),EXPIRED_LAYER=new LayerLifetime(false);
    private static void expireLayerLifetimes(Entry entry){
        for(var lifetime:entry.layerLifetimes.values())lifetime.retained=false;
        entry.layerLifetimes.clear();
    }
    private static boolean hasLayer(Entry entry,net.minecraft.client.renderer.chunk.ChunkSectionLayer layer){
        if(entry.incomplete)return true;
        for(var mesh:entry.meshes)if(mesh.layer==layer)return true;
        return false;
    }
    private static void refreshLayerLifetimes(Entry entry){
        if(entry.incomplete)return;
        for(var iterator=entry.layerLifetimes.entrySet().iterator();iterator.hasNext();){
            var item=iterator.next();if(!hasLayer(entry,item.getKey())){item.getValue().retained=false;iterator.remove();}
        }
    }
    /** Acquired once on selection. Native slot refresh directly expires it. */
    public static LayerLifetime layerLifetime(net.minecraft.client.renderer.chunk.ChunkSectionLayer layer,int x,int y,int z){
        if(owner==null)return UNMANAGED_LAYER;
        var entry=nodes.get(SectionPos.asLong(x>>4,y>>4,z>>4));
        if(entry==null||entry.x!=x||entry.y!=y||entry.z!=z||!hasLayer(entry,layer))return EXPIRED_LAYER;
        return entry.layerLifetimes.computeIfAbsent(layer,ignored->new LayerLifetime(true));
    }
    /** An unselected identity may survive recompilation inside the same native slot.
     * Its old geometry has zero ray roles; selection publishes current content before enabling it.
     * Empty completed layers and departed slots still release the bounded resident cache. */
    public static boolean retainsLayer(net.minecraft.client.renderer.chunk.ChunkSectionLayer layer,int x,int y,int z) {
        if(owner==null)return true;
        var entry=nodes.get(SectionPos.asLong(x>>4,y>>4,z>>4));
        if(entry==null||entry.x!=x||entry.y!=y||entry.z!=z)return false;
        if(entry.incomplete)return true;
        for(var current:entry.meshes)if(current.layer==layer)return true;
        return false;
    }

    public static Statistics statistics(){return new Statistics(revision,slots.size(),compiled.size(),incompleteSlots,residentVisibleSections.size(),drained,compilePending.size()+waitingLoaded+waitingNeighbors+waitingVisible,waitingLoaded,waitingNeighbors,compileSubmissions,compileSourceChecks,waitingVisible,compileColumnChecks,compileNeighborChecks);}
    static final class Entry {
        final RenderSection nativeSection;
        final java.util.EnumMap<net.minecraft.client.renderer.chunk.ChunkSectionLayer,LayerLifetime> layerLifetimes=
                new java.util.EnumMap<>(net.minecraft.client.renderer.chunk.ChunkSectionLayer.class);
        SectionMesh mesh;
        java.lang.ref.WeakReference<ChunkAccess> publishedChunk;
        TerrainMesh[] meshes=NO_MESHES;
        List<OpticalMediumMesh> optics=List.of();
        TerrainFrame.OpticalSection publishedOptics;
        List<TerrainFrame.Location> residentPublished=List.of();
        CompileColumn compileColumn;
        int x,y,z,index=-1,pendingIndex=-1,columnIndex=-1,waitReason;
        long column;
        long node=Long.MIN_VALUE;
        boolean incomplete;
        Entry(RenderSection section){nativeSection=section;}
    }
    /** Only load/light waiters, indexed in the existing slot traversal order. */
    static final class CompileColumn {
        final ArrayList<Entry> entries=new ArrayList<>();
        final BitSet waiting=new BitSet(0);

        void add(Entry entry){
            entry.compileColumn=this;entry.columnIndex=entries.size();entries.add(entry);
        }

        void remove(Entry entry){
            int index=entry.columnIndex,last=entries.size()-1;
            var moved=entries.remove(last);
            if(index!=last){entries.set(index,moved);moved.columnIndex=index;waiting.set(index,waiting.get(last));}
            waiting.clear(last);
            entry.compileColumn=null;entry.columnIndex=-1;
        }

        // The visitor clears the current waiting bit without changing the slot list.
        int wakeWaiting(Consumer<Entry> wake){
            int woken=0;
            for(int i=waiting.nextSetBit(0);i>=0;i=waiting.nextSetBit(i+1)){
                wake.accept(entries.get(i));woken++;
            }
            return woken;
        }
    }
    private static final class ColumnReadiness {
        ChunkAccess chunk;byte neighbors;boolean sourceResolved;
    }
    /** Exact native node notices are idempotent until the next extraction.
     * Detaching under the same lock prevents a concurrent offer from being lost. */
    static final class DirtySections<T> {
        private final IdentityHashMap<T,LongOpenHashSet> pending=new IdentityHashMap<>();
        synchronized void add(T tracker,long node){
            pending.computeIfAbsent(tracker,key->new LongOpenHashSet()).add(node);
        }
        synchronized LongOpenHashSet take(T tracker){
            var result=pending.remove(tracker);
            // Old level/tracker notices were ignored by the former queue too.
            pending.clear();return result;
        }
        synchronized void clear(){pending.clear();}
    }
}
