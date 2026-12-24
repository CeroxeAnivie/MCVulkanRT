package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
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
    private static final ShadowCasterVolume.Box[] NO_BOUNDS=new ShadowCasterVolume.Box[0];
    private static final ShadowCasterVolume.Certificate[] NO_PROOFS=new ShadowCasterVolume.Certificate[0];
    private static final ArrayList<Entry> compiled=new ArrayList<>();
    private static final ArrayList<Entry> nativeCasters=new ArrayList<>();
    private static final Long2ObjectOpenHashMap<CasterColumn> casterColumnsByNode=new Long2ObjectOpenHashMap<>();
    private static final ArrayList<CasterColumn> casterColumns=new ArrayList<>();
    private static final ArrayList<CasterColumn> casterIndexDirty=new ArrayList<>();
    private static final LongOpenHashSet casterIndexRemoved=new LongOpenHashSet();
    private static ShadowCasterVolume.CasterIndex casterIndex=new ShadowCasterVolume.CasterIndex();
    private static final ConcurrentLinkedQueue<RenderSection> dirty=new ConcurrentLinkedQueue<>();
    private static final IdentityHashMap<RenderSection,Boolean> updates=new IdentityHashMap<>();
    private static final LongOpenHashSet selected=new LongOpenHashSet();
    private static final LongOpenHashSet workingSelected=new LongOpenHashSet();
    private static final LongOpenHashSet selectedReceiverKeys=new LongOpenHashSet();
    private static long[] receiverKeys=new long[0];
    private static final Long2ObjectOpenHashMap<TerrainFrame.Section> receiverSelection=new Long2ObjectOpenHashMap<>();
    private static final ArrayList<TerrainFrame.Section> extras=new ArrayList<>();
    private static long[] previousIds=new long[0];
    private static int[] previousOrigins=new int[0];
    private static int previousSize=-1;
    private static long revision,casterRevision,cachedRevision=-1,rebuilds,drained,receiverRebuilds,casterColumnQueries,receiverLeavesChanged;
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
    private static int candidateMeshes;
    private static int incompleteSlots;
    private static long rebuildNanos;
    private static long reportedDirectionChanges;
    private static final boolean AUDIT=Boolean.getBoolean("mcvulkanrt.cacheAudit");
    private static ShadowCasterVolume.Direction sun=new ShadowCasterVolume.Direction(0,0,0,true);
    private static ShadowCasterVolume.Direction moon=new ShadowCasterVolume.Direction(0,0,0,true);
    private static ShadowCasterVolume.Direction cachedSun,cachedMoon;
    private static ShadowCasterVolume receiverVolume;
    private static boolean selectionReady;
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
    public static void lighting(double sunX,double sunY,double sunZ,boolean daylight,
            double moonX,double moonY,double moonZ,boolean moonlight) {
        selectionReady=false;
        sun=new ShadowCasterVolume.Direction(sunX,sunY,sunZ,daylight);
        moon=new ShadowCasterVolume.Direction(moonX,moonY,moonZ,moonlight);
    }
    private static void clear() {
        departures.clear();
        residentOwner=new Object();residentRevision=0;residentDelta=null;residentDirty.clear();residentNodes.clear();
        opticalNodes.clear();residentOptics=TerrainFrame.OpticalSections.EMPTY;
        residentVisibleSections=List.of();previousFades=java.util.Map.of();
        for(var entry:slots.values())expireLayerLifetimes(entry);
        dirty.clear();updates.clear();slots.clear();compiled.clear();nativeCasters.clear();selected.clear();extras.clear();
        workingSelected.clear();selectedReceiverKeys.clear();receiverSelection.clear();casterColumnsByNode.clear();casterColumns.clear();columnReadiness.clear();
        casterIndexDirty.clear();casterIndexRemoved.clear();casterIndex=new ShadowCasterVolume.CasterIndex();
        nodes.clear();columns.clear();changedColumns.clear();compilePending.clear();sourceChanges.clear();compileVisible.clear();
        ownerLevel=null;compileTracker=null;
        previousCompileVisible=new RenderSection[0];
        waitingLoaded=waitingNeighbors=waitingVisible=0;
        previousSize=-1;cachedRevision=-1;candidateMeshes=0;
        incompleteSlots=0;
        receiverVolume=null;selectionReady=false;
        reportedDirectionChanges=0;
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
        if(meshChanged)refreshNativeCaster(entry,mesh);
        if(meshChanged)entry.sealInvalidated=false;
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
        if(meshChanged||originChanged) {
            entry.bounds=entry.meshes.length==0?NO_BOUNDS:new ShadowCasterVolume.Box[entry.meshes.length];
            if(entry.meshProofs.length!=entry.meshes.length) {
                entry.meshProofs=entry.meshes.length==0?NO_PROOFS:new ShadowCasterVolume.Certificate[entry.meshes.length];
                for(int i=0;i<entry.meshProofs.length;i++)entry.meshProofs[i]=new ShadowCasterVolume.Certificate();
            }
            entry.combinedBounds=null;
            for(int i=0;i<entry.meshes.length;i++) {
                var bounds=box(entry.meshes[i],x,y,z);entry.bounds[i]=bounds;
                entry.combinedBounds=entry.combinedBounds==null?bounds:entry.combinedBounds.union(bounds);
            }
        }
        if(entry.meshes.length==0&&entry.index>=0) {
            int index=entry.index,last=compiled.size()-1;
            Entry moved=compiled.remove(last);
            if(index!=last){compiled.set(index,moved);moved.index=index;}
            entry.index=-1;
        }else if(entry.meshes.length!=0&&entry.index<0){entry.index=compiled.size();compiled.add(entry);}
        updateCasterColumn(entry);
        // Empty/reset slot lifecycle changes do not change any actual caster geometry.
        if((meshChanged||originChanged)&&(hadGeometry||entry.meshes.length!=0))casterRevision++;
        if((meshChanged||originChanged)&&(hadGeometry||entry.meshes.length!=0||hadOptics||!entry.optics.isEmpty()))
            residentDirty.put(entry,Boolean.TRUE);
        revision++;
    }
    private static void refreshNativeCaster(Entry entry,SectionMesh mesh){
        // Native raster layers may exist even when the CPU copy has no RT meshes.
        if(mesh instanceof CompiledSectionMesh nativeMesh&&nativeMesh.hasRenderableLayers()){
            if(entry.nativeCasterIndex<0){entry.nativeCasterIndex=nativeCasters.size();nativeCasters.add(entry);}
        }else if(entry.nativeCasterIndex>=0){
            int index=entry.nativeCasterIndex,last=nativeCasters.size()-1;
            var moved=nativeCasters.remove(last);
            if(index!=last){nativeCasters.set(index,moved);moved.nativeCasterIndex=index;}
            entry.nativeCasterIndex=-1;
        }
    }
    private static void updateCasterColumn(Entry entry) {
        CasterColumn previous=entry.casterColumn,next=null;
        if(entry.meshes.length!=0) {
            next=casterColumnsByNode.get(entry.column);
            if(next==null) {
                next=new CasterColumn(entry.column);next.index=casterColumns.size();
                casterColumns.add(next);casterColumnsByNode.put(entry.column,next);
            }
        }
        if(previous!=next) {
            if(previous!=null) {
                int last=previous.entries.size()-1;Entry moved=previous.entries.remove(last);
                if(entry.casterIndex!=last){previous.entries.set(entry.casterIndex,moved);moved.casterIndex=entry.casterIndex;}
                markCasterDirty(previous);
                if(previous.entries.isEmpty()) {
                    int lastColumn=casterColumns.size()-1;CasterColumn movedColumn=casterColumns.remove(lastColumn);
                    if(previous.index!=lastColumn){casterColumns.set(previous.index,movedColumn);movedColumn.index=previous.index;}
                    casterColumnsByNode.remove(previous.node);
                    previous.index=-1;casterIndexRemoved.add(previous.node);
                }
            }
            entry.casterColumn=next;entry.casterIndex=-1;
            if(next!=null){entry.casterIndex=next.entries.size();next.entries.add(entry);}
        }
        if(next!=null)markCasterDirty(next);
    }
    private static void markCasterDirty(CasterColumn column) {
        column.dirty=true;column.resultsDirty=true;
        if(!column.indexDirty){column.indexDirty=true;casterIndexDirty.add(column);}
    }
    private static long syncCasterIndex() {
        long operations=0;
        for(var iterator=casterIndexRemoved.iterator();iterator.hasNext();){casterIndex.remove(iterator.nextLong());operations++;}
        casterIndexRemoved.clear();
        for(var column:casterIndexDirty) {
            column.indexDirty=false;
            if(column.index>=0&&!column.entries.isEmpty()){column.scope=casterIndex.put(column.node,column.bounds());operations++;}
        }
        casterIndexDirty.clear();return operations;
    }
    private static void drain() {
        RenderSection section;while((section=dirty.poll())!=null)updates.put(section,Boolean.TRUE);
        for(var changed:updates.keySet()) {var entry=slots.get(changed);if(entry!=null){refresh(entry);drained++;}}
        updates.clear();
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
            if(entry!=null){entry.sealInvalidated=true;wake(entry);}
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
    /** Stable all-direction scene. Consume native slot events instead of rescanning compiled geometry. */
    public static TerrainFrame residentFrame(long sequence,boolean complete,List<TerrainFrame.Section> visible){
        return new TerrainFrame(sequence,complete,residentSections(visible),residentDelta,residentOptics);
    }
    public static List<TerrainFrame.Section> residentSections(List<TerrainFrame.Section> visible){
        long started=ComponentTiming.start();
        try{
            drain();
            var rotations=departures.advance(OffscreenTerrain::loadedChunk,OffscreenTerrain::slotState);
            if(residentDelta!=null&&residentDirty.isEmpty()&&visible.isEmpty()&&previousFades.isEmpty()){
                selectionReady=false;receiverVolume=null;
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
            selectionReady=false;receiverVolume=null;
            ComponentTiming.count("scene.residentNativeMeshes",residentVisibleSections.size());
            ComponentTiming.count("scene.residentPublishedChanges",changed.size()+removed.size());
            return residentVisibleSections;
        }finally{ComponentTiming.end("offscreen.residentPublication",started);}
    }

    @FunctionalInterface
    interface CasterVisitor {
        void accept(int x,int y,int z,ChunkSectionLayer layer,int vertexBuffer,int firstVertex,int indexCount,Object meshIdentity);
    }

    /** Render-thread only. Keep callbacks short and never cache borrowed GL handles across frames. */
    static void visitCasters(CasterVisitor visitor) {
        if(!RenderSystem.isOnRenderThread()||owner==null)return;
        var client=Minecraft.getInstance();
        if(client.level!=ownerLevel)return;
        var dispatcher=client.levelRenderer.sectionRenderDispatcher();
        if(dispatcher==null)return;
        drain();
        if(nativeCasters.isEmpty())return;
        var layers=ChunkSectionLayer.values();
        int blockQuadLayers=0;
        for(var layer:layers){
            if(layer!=ChunkSectionLayer.SOLID&&layer!=ChunkSectionLayer.CUTOUT&&layer!=ChunkSectionLayer.TRANSLUCENT)continue;
            var format=layer.vertexFormat();
            if(DefaultVertexFormat.BLOCK.equals(format)&&format.getVertexSize()==28
                    &&layer.pipeline().getPrimitiveTopology()==PrimitiveTopology.QUADS)blockQuadLayers|=1<<layer.ordinal();
        }
        dispatcher.lock();
        try{
            for(var entry:nativeCasters){
                var section=entry.nativeSection;
                if(!(entry.mesh instanceof CompiledSectionMesh mesh)||section.getSectionNode()!=entry.node
                        ||section.getSectionMesh()!=mesh)continue;
                for(var layer:layers){
                    if((blockQuadLayers&(1<<layer.ordinal()))==0)continue;
                    var draw=mesh.getSectionDraw(layer);
                    if(draw==null||draw.indexCount()<=0||draw.indexCount()%6!=0||!mesh.isVertexBufferUploaded(layer))continue;
                    var slice=dispatcher.getRenderSectionSlice(mesh,layer);
                    if(slice==null||!(slice.vertexBuffer() instanceof GlBuffer buffer)||buffer.isClosed())continue;
                    long offset=slice.vertexBufferOffset();
                    long vertexBytes=draw.indexCount()/6L*4*28;
                    if(offset<0||offset%28!=0||offset/28>Integer.MAX_VALUE||offset>buffer.size()-vertexBytes)continue;
                    if(section.getSectionNode()!=entry.node||section.getSectionMesh()!=mesh)break;
                    // The consumer generates sequential quad indices; no native IB is needed.
                    visitor.accept(entry.x,entry.y,entry.z,layer,buffer.handle(),(int)(offset/28),draw.indexCount(),mesh);
                }
            }
        }finally{dispatcher.unlock();}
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
    public static void append(List<TerrainFrame.Section> target) {
        long start=ComponentTiming.start();
        try{appendCasters(target);}
        finally{ComponentTiming.end("offscreen.select",start);}
    }
    private static void appendCasters(List<TerrainFrame.Section> target) {
        if(owner==null||target.isEmpty())return;
        long phase=ComponentTiming.start();drain();ComponentTiming.end("offscreen.nativeDrain",phase);
        phase=ComponentTiming.start();
        boolean selectionChanged=!sameSelection(target),lightingChanged=!sun.equals(cachedSun)||!moon.equals(cachedMoon);
        ComponentTiming.end("offscreen.receiverMatch",phase);
        boolean receiversChanged=selectionChanged||lightingChanged;
        phase=ComponentTiming.start();
        if(selectionChanged)rebuildReceivers(target);
        else if(lightingChanged) {
            receiverVolume.directions(sun,moon);cachedSun=sun;cachedMoon=moon;receiverRebuilds++;
            ComponentTiming.count("offscreen.receiverRebuilds",1);
            ComponentTiming.count("offscreen.receiverDirectionUpdates",1);
        }
        ComponentTiming.end("offscreen.receiverUpdate",phase);
        if(receiversChanged||casterRevision!=cachedRevision)rebuildExtras();
        phase=ComponentTiming.start();target.addAll(extras);ComponentTiming.end("offscreen.publish",phase);
        selectionReady=true;
    }
    private static boolean sameSelection(List<TerrainFrame.Section> target) {
        if(previousSize!=target.size())return false;
        boolean ordered=true;
        for(int i=0;i<target.size();i++) {
            var section=target.get(i);int p=i*3;
            if(previousIds[i]!=section.mesh().id||previousOrigins[p]!=section.x()
                    ||previousOrigins[p+1]!=section.y()||previousOrigins[p+2]!=section.z()){ordered=false;break;}
        }
        if(ordered)return true;
        // Native visible traversal order may change without changing a single receiver geometry.
        // Membership still follows current immutable meshes, while the spatial leaf follows its native lifetime.
        if(receiverSelection.size()!=target.size())return false;
        for(var section:target) {
            var previous=receiverSelection.get(receiverKey(section));
            if(previous==null||previous.mesh()!=section.mesh()||previous.x()!=section.x()||previous.y()!=section.y()||previous.z()!=section.z())return false;
        }
        rememberSelectionOrder(target);
        return true;
    }
    private static void rememberSelectionOrder(List<TerrainFrame.Section> target) {
        int size=target.size();
        if(previousIds.length<size){previousIds=new long[size];previousOrigins=new int[size*3];}
        for(int i=0;i<size;i++) {
            var section=target.get(i);int p=i*3;
            previousIds[i]=section.mesh().id;previousOrigins[p]=section.x();
            previousOrigins[p+1]=section.y();previousOrigins[p+2]=section.z();
        }
        previousSize=size;
    }
    private static ShadowCasterVolume.Box box(TerrainMesh mesh,int x,int y,int z) {
        return new ShadowCasterVolume.Box(x+(double)mesh.minX,y+(double)mesh.minY,z+(double)mesh.minZ,
                x+(double)mesh.maxX,y+(double)mesh.maxY,z+(double)mesh.maxZ);
    }
    /** Native layers own the spatial identity; a compile owns only its immutable content.
     * Non-native meshes retain their individual positive IDs, including meshes at the same origin. */
    private static long receiverKey(TerrainFrame.Section section) {
        var mesh=section.mesh();
        if(owner==null)return mesh.id;
        var entry=nodes.get(SectionPos.asLong(section.x()>>4,section.y()>>4,section.z()>>4));
        if(entry==null||entry.x!=section.x()||entry.y!=section.y()||entry.z!=section.z())return mesh.id;
        for(var current:entry.meshes)if(current==mesh)
            return entry.layerLifetimes.computeIfAbsent(mesh.layer,ignored->new LayerLifetime(true)).receiverKey;
        return mesh.id;
    }
    private static boolean sameReceiverBounds(TerrainFrame.Section a,TerrainFrame.Section b) {
        var first=a.mesh();var second=b.mesh();
        // Match Box.equals exactly, including signed zero and conservative non-finite bounds.
        return Double.compare(a.x()+(double)first.minX,b.x()+(double)second.minX)==0
                &&Double.compare(a.y()+(double)first.minY,b.y()+(double)second.minY)==0
                &&Double.compare(a.z()+(double)first.minZ,b.z()+(double)second.minZ)==0
                &&Double.compare(a.x()+(double)first.maxX,b.x()+(double)second.maxX)==0
                &&Double.compare(a.y()+(double)first.maxY,b.y()+(double)second.maxY)==0
                &&Double.compare(a.z()+(double)first.maxZ,b.z()+(double)second.maxZ)==0;
    }
    private static void rebuildReceivers(List<TerrainFrame.Section> target) {
        if(receiverVolume==null)receiverVolume=new ShadowCasterVolume(sun,moon);
        else receiverVolume.directions(sun,moon);
        selected.clear();selectedReceiverKeys.clear();rememberSelectionOrder(target);long changed=0;
        if(receiverKeys.length<target.size())receiverKeys=new long[target.size()];
        for(int i=0;i<target.size();i++) {
            var section=target.get(i);selected.add(section.mesh().id);
            long key=receiverKey(section);receiverKeys[i]=key;selectedReceiverKeys.add(key);
        }
        for(var iterator=receiverSelection.long2ObjectEntrySet().fastIterator();iterator.hasNext();) {
            var previous=iterator.next();
            if(!selectedReceiverKeys.contains(previous.getLongKey())) {
                receiverVolume.removeReceiver(previous.getLongKey());iterator.remove();changed++;
            }
        }
        for(int i=0;i<target.size();i++) {
            var section=target.get(i);long key=receiverKeys[i];var previous=receiverSelection.get(key);
            if(previous==null||!sameReceiverBounds(previous,section)) {
                receiverVolume.setReceiver(key,box(section.mesh(),section.x(),section.y(),section.z()));changed++;
            }
            // Always replace the old snapshot: source updates still reach rendering and no retired mesh is pinned.
            if(previous!=section)receiverSelection.put(key,section);
        }
        cachedSun=sun;cachedMoon=moon;receiverRebuilds++;receiverLeavesChanged+=changed;
        ComponentTiming.count("offscreen.receiverRebuilds",1);
        ComponentTiming.count("offscreen.receiverGeometryUpdates",1);
        ComponentTiming.count("offscreen.receiverLeavesChanged",changed);
    }
    private static void rebuildExtras() {
        long started=AUDIT?System.nanoTime():0;
        long phase=ComponentTiming.start();
        var volume=receiverVolume;workingSelected.clear();workingSelected.addAll(selected);
        extras.clear();candidateMeshes=0;long columnQueries=0,columnRejected=0,entryQueries=0,entryRejected=0,meshVisits=0,cacheHits=0,outputVisits=0;
        ComponentTiming.end("offscreen.casterScratch",phase);
        long scopeStarted=ComponentTiming.start(),indexOperations=syncCasterIndex(),beforeReverse=casterIndex.nodeVisits();
        var beforeProof=volume.proofStatistics();volume.beginQueries();
        try {
            casterIndex.prepare(volume);
            ComponentTiming.end("offscreen.changeScope",scopeStarted);
            phase=ComponentTiming.start();
            for(var column:casterColumns) {
                if(!column.resultsDirty&&column.resultOwner==volume&&column.scope.unchangedSince(volume,column.resultEpoch))cacheHits++;
                else {
                    column.results.clear();columnQueries++;
                    if(!volume.mayCast(column.bounds(),column.proof,column.scope))columnRejected++;
                    else for(var entry:column.entries) {
                        entryQueries++;
                        if(!volume.mayCast(entry.combinedBounds,entry.proof,column.scope)){entryRejected++;continue;}
                        // Cache the exact geometric answer, including current primary meshes.
                        // Primary membership is filtered only during current-frame publication.
                        for(int i=0;i<entry.meshes.length;i++) {
                            var mesh=entry.meshes[i];meshVisits++;candidateMeshes++;
                            boolean retained=entry.bounds[i].equals(entry.combinedBounds)
                                    ||volume.mayCast(entry.bounds[i],entry.meshProofs[i],column.scope);
                            if(retained)column.results.add(mesh.section(entry.x,entry.y,entry.z,-1));
                        }
                    }
                    column.resultsDirty=false;
                }
                column.resultOwner=volume;column.resultEpoch=volume.queryEpoch();
                for(var section:column.results){outputVisits++;if(workingSelected.add(section.mesh().id))extras.add(section);}
            }
            ComponentTiming.end("offscreen.casterWalk",phase);
        }finally{volume.endQueries();}
        var afterProof=volume.proofStatistics();
        ComponentTiming.count("offscreen.fastAccepted",afterProof.fastAccepted()-beforeProof.fastAccepted());
        ComponentTiming.count("offscreen.fastRejected",afterProof.fastRejected()-beforeProof.fastRejected());
        ComponentTiming.count("offscreen.fullQueries",afterProof.fullQueries()-beforeProof.fullQueries());
        ComponentTiming.count("offscreen.deltaQueries",afterProof.deltaQueries()-beforeProof.deltaQueries());
        ComponentTiming.count("offscreen.scopedRejected",afterProof.scopedRejected()-beforeProof.scopedRejected());
        ComponentTiming.count("offscreen.casterIndexSyncOps",indexOperations);
        ComponentTiming.count("offscreen.changeMarkedColumns",casterIndex.affectedColumns());
        ComponentTiming.count("offscreen.resultChangedColumns",casterIndex.changedColumns());
        ComponentTiming.count("offscreen.reverseNodeVisits",casterIndex.nodeVisits()-beforeReverse);
        ComponentTiming.count("offscreen.directionChanges",afterProof.directionChanges()-reportedDirectionChanges);
        reportedDirectionChanges=afterProof.directionChanges();
        cachedRevision=casterRevision;rebuilds++;casterColumnQueries+=columnQueries;
        ComponentTiming.count("offscreen.casterRebuilds",1);
        ComponentTiming.count("offscreen.casterColumnQueries",columnQueries);
        // Candidates now count fresh exact layer decisions; cached results need no predicates.
        ComponentTiming.count("offscreen.casterCandidates",candidateMeshes);
        ComponentTiming.count("offscreen.casterColumnRejected",columnRejected);
        ComponentTiming.count("offscreen.casterEntryQueries",entryQueries);
        ComponentTiming.count("offscreen.casterEntryRejected",entryRejected);
        ComponentTiming.count("offscreen.casterMeshVisits",meshVisits);
        ComponentTiming.count("offscreen.casterCacheHits",cacheHits);
        ComponentTiming.count("offscreen.casterOutputVisits",outputVisits);
        ComponentTiming.count("offscreen.retainedCasters",extras.size());
        if(AUDIT)rebuildNanos+=System.nanoTime()-started;
    }
    public record Statistics(long revision,int nativeSlots,int compiledSlots,int incompleteNativeSlots,int candidateMeshes,int requiredMeshes,long rebuilds,long nativeUpdates,long rebuildNanos,int compilePendingSlots,int waitingLoaded,int waitingNeighbors,long compileSubmissions,long compileSourceChecks,int waitingVisible,long receiverRebuilds,long casterColumnQueries,long compileColumnChecks,long compileNeighborChecks) {}
    /** Advances only when drained native meshes/origins change; camera yaw does not invalidate it. */
    public static long sourceRevision(){return revision;}

    /** Constant-time native-lifetime check after append drained slot events; never loads a chunk. */
    public static boolean retainsSource(TerrainMesh source,int x,int y,int z) {
        // Custom integrations without a native owner remain bounded by the asset budget.
        if(owner==null)return true;
        var entry=nodes.get(SectionPos.asLong(x>>4,y>>4,z>>4));
        if(entry==null||entry.x!=x||entry.y!=y||entry.z!=z)return false;
        for(var current:entry.meshes)if(current==source)return true;
        return false;
    }

    /** Resolve against the same native publication used to build this frame's RT terrain. */
    public static boolean hidesCaster(TerrainFrame terrain, CameraFrame camera, double[] bounds) {
        if (owner == null || terrain == null || !terrain.complete() || terrain.sceneDelta() != residentDelta
                || terrain.sections() != residentVisibleSections || camera == null) return false;
        long node = SectionPos.asLong(((int)Math.floor(bounds[0])) >> 4, ((int)Math.floor(bounds[1])) >> 4,
                ((int)Math.floor(bounds[2])) >> 4);
        var entry = nodes.get(node);
        if (entry == null || entry.sealInvalidated || entry.incomplete || !entry.optics.isEmpty()
                || entry.nativeSection.getSectionNode() != node || entry.nativeSection.getSectionMesh() != entry.mesh
                || !(entry.mesh instanceof CompiledTerrain compiled)) return false;
        var solid = compiled.mcvulkanrt$mesh(net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID);
        if (solid == null || solid.sealedCells() == null) return false;
        if (!previousFades.isEmpty() && previousFades.containsKey(solid.section(entry.x, entry.y, entry.z, 1).location())) return false;
        return solid.sealedCells().hides(entry.x, entry.y, entry.z, bounds, camera.x(), camera.y(), camera.z());
    }

    private static long receiverSequence;
    public static final class LayerLifetime {
        private boolean retained;
        // Negative keys cannot alias positive TerrainMesh IDs used by unmanaged integrations.
        private final long receiverKey;
        private LayerLifetime(boolean retained){
            if(receiverSequence==Long.MIN_VALUE)throw new IllegalStateException("Receiver identity space exhausted");
            this.retained=retained;receiverKey=--receiverSequence;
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

    public static Statistics statistics(){return new Statistics(revision,slots.size(),compiled.size(),incompleteSlots,candidateMeshes,extras.size(),rebuilds,drained,rebuildNanos,compilePending.size()+waitingLoaded+waitingNeighbors+waitingVisible,waitingLoaded,waitingNeighbors,compileSubmissions,compileSourceChecks,waitingVisible,receiverRebuilds,casterColumnQueries,compileColumnChecks,compileNeighborChecks);}
    /** World-space AABB broad phase for terrain or entity casters, after this frame's terrain selection. */
    public static boolean mayCast(ShadowCasterVolume.Box worldBounds) {
        // Capture can happen before prepareChunkRenders. Never cull it using last frame's receivers.
        return !selectionReady||receiverVolume==null||receiverVolume.mayCast(worldBounds);
    }
    public static boolean mayCast(double minX,double minY,double minZ,double maxX,double maxY,double maxZ) {
        return mayCast(new ShadowCasterVolume.Box(minX,minY,minZ,maxX,maxY,maxZ));
    }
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
        ShadowCasterVolume.Box[] bounds=NO_BOUNDS;
        ShadowCasterVolume.Box combinedBounds;
        final ShadowCasterVolume.Certificate proof=new ShadowCasterVolume.Certificate();
        ShadowCasterVolume.Certificate[] meshProofs=NO_PROOFS;
        CasterColumn casterColumn;int casterIndex=-1;
        CompileColumn compileColumn;
        int nativeCasterIndex=-1;
        int x,y,z,index=-1,pendingIndex=-1,columnIndex=-1,waitReason;
        long column;
        long node=Long.MIN_VALUE;
        boolean incomplete,sealInvalidated;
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
    private static final class CasterColumn {
        final long node;final ArrayList<Entry> entries=new ArrayList<>();
        int index;boolean dirty=true,indexDirty;ShadowCasterVolume.Box bounds;
        ShadowCasterVolume.ChangeScope scope;
        final ArrayList<TerrainFrame.Section> results=new ArrayList<>();
        boolean resultsDirty=true;ShadowCasterVolume resultOwner;long resultEpoch;
        final ShadowCasterVolume.Certificate proof=new ShadowCasterVolume.Certificate();
        CasterColumn(long node){this.node=node;}
        ShadowCasterVolume.Box bounds() {
            if(!dirty)return bounds;
            var initial=entries.getFirst().combinedBounds;
            double minX=initial.minX(),minY=initial.minY(),minZ=initial.minZ();
            double maxX=initial.maxX(),maxY=initial.maxY(),maxZ=initial.maxZ();
            for(int i=1;i<entries.size();i++) {
                var box=entries.get(i).combinedBounds;
                minX=Math.min(minX,box.minX());minY=Math.min(minY,box.minY());minZ=Math.min(minZ,box.minZ());
                maxX=Math.max(maxX,box.maxX());maxY=Math.max(maxY,box.maxY());maxZ=Math.max(maxZ,box.maxZ());
            }
            bounds=new ShadowCasterVolume.Box(minX,minY,minZ,maxX,maxY,maxZ);dirty=false;return bounds;
        }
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
