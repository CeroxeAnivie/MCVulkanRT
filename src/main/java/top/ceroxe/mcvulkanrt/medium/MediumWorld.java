package top.ceroxe.mcvulkanrt.medium;

import java.util.*;
import java.util.concurrent.*;
import it.unimi.dsi.fastutil.longs.*;
import net.minecraft.client.Minecraft;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.shapes.*;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;

/** Client-thread capture; unchanged sections never rescan. Work is queued and budgeted, including meshes. */
public final class MediumWorld {
    // V8 performance isolation only. Keep the complete transport implementation available for restoration.
    private static final boolean ENABLED = !Boolean.parseBoolean(System.getProperty(
            "mcvulkanrt.disableMedia", "true"));
    public static boolean enabled() { return ENABLED; }
    private static final Long2ObjectOpenHashMap<LevelChunk> chunks=new Long2ObjectOpenHashMap<>();
    private static final Long2ObjectOpenHashMap<Section> sections=new Long2ObjectOpenHashMap<>();
    private static final Long2ObjectOpenHashMap<MediumGeometry.Geometry> meshes=new Long2ObjectOpenHashMap<>();
    private static final LongLinkedOpenHashSet scans=new LongLinkedOpenHashSet(), captures=new LongLinkedOpenHashSet(), rebuilds=new LongLinkedOpenHashSet();
    private static boolean batch, batchChanged;
    private static final int BATCH_SECTIONS=32;
    private static final ExecutorService MESHER=Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(task,"MCVulkanRT-medium-mesher");thread.setDaemon(true);return thread;
    });
    private static Future<Long2ObjectOpenHashMap<MediumGeometry.Geometry>> meshing;
    private static final Map<CellKey,MediumGeometry.Cell> cells=new LinkedHashMap<>(256,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<CellKey,MediumGeometry.Cell> eldest) {return size()>4096;}
    };
    private static final LinkedHashMap<MediumProfile,Integer> profiles=new LinkedHashMap<>();
    private static ClientLevel world;
    private static long revision;
    private static Map<Long,MediumGeometry.Geometry> publishedMeshes=Map.of();
    private static List<MediumProfile> publishedProfiles=List.of(MediumProfile.AIR);
    private static boolean published;
    private record Heights(float nw,float ne,float sw,float se) {
        boolean flat() {return nw==ne&&nw==sw&&nw==se;}
    }
    private record CellKey(BlockState state,Heights heights,int waterColor) {}
    private record Section(short[] indices,MediumGeometry.Cell[] palette) {
        MediumGeometry.Cell at(int x,int y,int z) {return palette[indices==null?0:Short.toUnsignedInt(indices[(y&15)<<8|(z&15)<<4|x&15])];}
    }
    static {profiles.put(MediumProfile.AIR,0);}
    private MediumWorld() {}
    public static long revision() {return revision;}
    public static boolean ready() {return scans.isEmpty()&&captures.isEmpty()&&rebuilds.isEmpty()&&meshing==null;}
    public static int pending() {return scans.size()+captures.size()+rebuilds.size()+(meshing==null?0:1);}
    public static boolean hasSnapshot() {return !ENABLED || published;}
    public static Map<Long,MediumGeometry.Geometry> meshes() {return publishedMeshes;}
    public static List<MediumProfile> profiles() {return publishedProfiles;}
    public record Statistics(int sections,int interfaces,long triangles,int profiles,int cachedCells,int pending,long ownedArrayBytes) {}
    public static Statistics statistics() {
        long triangles=0,bytes=0;
        for(var section:sections.values()) if(section.indices!=null) bytes+=section.indices.length*2L;
        for(var mesh:meshes.values()) {triangles+=mesh.triangles();bytes+=(mesh.positions().length+mesh.labels().length+mesh.indices().length)*4L;}
        return new Statistics(sections.size(),publishedMeshes.size(),triangles,publishedProfiles.size(),cells.size(),pending(),bytes);
    }
    public static void register() {
        if (!ENABLED) return;
        ClientChunkEvents.CHUNK_LOAD.register((level,chunk)->{
            if(world!=level) {reset();world=level;}
            chunks.put(chunkKey(chunk.getPos().x(),chunk.getPos().z()),chunk);
            for(int i=0;i<chunk.getSections().length;i++) {
                int x=chunk.getPos().x(),y=chunk.getSectionYFromSectionIndex(i),z=chunk.getPos().z();
                if(chunk.getSection(i).maybeHas(MediumWorld::participates)||sections.containsKey(SectionPos.asLong(x,y,z))) enqueue(x,y,z);
                enqueueCapturedNeighbours(x,y,z);
            }
            if(!published&&scans.isEmpty()) publish();
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level,chunk)->{
            if(level!=world||!chunks.remove(chunkKey(chunk.getPos().x(),chunk.getPos().z()),chunk)) return;
            for(int i=0;i<chunk.getSections().length;i++) {
                int y=chunk.getSectionYFromSectionIndex(i);
                if(sections.containsKey(SectionPos.asLong(chunk.getPos().x(),y,chunk.getPos().z()))) enqueue(chunk.getPos().x(),y,chunk.getPos().z());
                enqueueCapturedNeighbours(chunk.getPos().x(),y,chunk.getPos().z());
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(client->advance(2_000_000));
        ClientPlayConnectionEvents.DISCONNECT.register((handler,client)->reset());
    }
    public static void changed(ClientLevel level,BlockPos pos) {
        if (!ENABLED) return;
        if(level!=world) return;
        for(int x=(pos.getX()-1)>>4;x<=(pos.getX()+1)>>4;x++)
            for(int y=(pos.getY()-1)>>4;y<=(pos.getY()+1)>>4;y++)
                for(int z=(pos.getZ()-1)>>4;z<=(pos.getZ()+1)>>4;z++) enqueue(x,y,z);
    }
    private static void enqueue(int x,int y,int z) {scans.add(SectionPos.asLong(x,y,z));}
    private static void enqueueCapturedNeighbours(int x,int y,int z) {
        // Fluid corners sample diagonal neighbours too. Loading/removing a chunk can change existing roofs.
        for(int dz=-1;dz<=1;dz++) for(int dx=-1;dx<=1;dx++) if(dx!=0||dz!=0) {
            long key=SectionPos.asLong(x+dx,y,z+dz);if(sections.containsKey(key)) scans.add(key);
        }
    }
    private static void dirtyMesh(int x,int y,int z) {
        rebuilds.add(SectionPos.asLong(x,y,z));
        rebuilds.add(SectionPos.asLong(x-1,y,z));rebuilds.add(SectionPos.asLong(x+1,y,z));
        rebuilds.add(SectionPos.asLong(x,y-1,z));rebuilds.add(SectionPos.asLong(x,y+1,z));
        rebuilds.add(SectionPos.asLong(x,y,z-1));rebuilds.add(SectionPos.asLong(x,y,z+1));
    }
    /** Render-thread capture only; immutable CPU geometry jobs never touch the live Minecraft world. */
    public static void prepareFrame() {if (ENABLED) advance(published?250_000:1_000_000);}
    private static void advance(long budget) {
        if(world==null||ready()) return;
        try(var phase=new RenderPhaseEvent("medium-capture")) {
            if(meshing!=null) {
                if(!meshing.isDone()) return;
                try {
                    for(var entry:meshing.get().long2ObjectEntrySet()) {
                        var geometry=entry.getValue();long key=entry.getLongKey();
                        if(geometry==null) meshes.remove(key);
                        else {
                            var previous=meshes.get(key);
                            // A neighbour's capture may change without changing this section's boundary.
                            // Preserve the immutable mesh identity so scene sync does not upload/rebuild
                            // an identical BLAS just because its halo was revisited.
                            if(previous==null||!Arrays.equals(previous.indices(),geometry.indices())
                                    ||!Arrays.equals(previous.positions(),geometry.positions())||!Arrays.equals(previous.labels(),geometry.labels())) meshes.put(key,geometry);
                        }
                    }
                } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException("Medium meshing interrupted",interrupted);}
                catch(ExecutionException failure) {throw new IllegalStateException("Medium meshing failed",failure.getCause());}
                meshing=null;publish();return;
            }
            if(!batch) {
                // Seal a finite generation. New chunk/fluid changes cannot starve its publication.
                long[] ordered=scans.toLongArray();
                var camera=Minecraft.getInstance().gameRenderer.mainCamera().position();
                final int cx=((int)Math.floor(camera.x))>>4,cy=((int)Math.floor(camera.y))>>4,cz=((int)Math.floor(camera.z))>>4;
                LongArrays.quickSort(ordered,(a,b)->Long.compare(priority(a,cx,cy,cz),priority(b,cx,cy,cz)));
                for(int i=0;i<Math.min(BATCH_SECTIONS,ordered.length);i++) {scans.remove(ordered[i]);captures.add(ordered[i]);}
                batch=true;batchChanged=false;
            }
            long deadline=System.nanoTime()+budget;
            // Finish capture before meshing its halo, avoiding transient double interfaces.
            do {
                if(!captures.isEmpty()) {
                    long key=captures.removeFirstLong();
                    if(scan(key)) {batchChanged=true;dirtyMesh(SectionPos.x(key),SectionPos.y(key),SectionPos.z(key));}
                }
            } while(!captures.isEmpty()&&System.nanoTime()<deadline);
            if(captures.isEmpty()) {
                if(rebuilds.isEmpty()) {publish();return;}
                var captured=new Long2ObjectOpenHashMap<>(sections);long[] dirty=rebuilds.toLongArray();rebuilds.clear();
                meshing=MESHER.submit(()->{
                    try(var diagnostic=new top.ceroxe.mcvulkanrt.diagnostics.MediumWorkerCost(dirty.length)) {
                    var result=new Long2ObjectOpenHashMap<MediumGeometry.Geometry>(dirty.length);
                    MediumGeometry.Field field=(x,y,z)->{
                        var section=captured.get(SectionPos.asLong(x>>4,y>>4,z>>4));
                        return section==null?MediumGeometry.Cell.AIR:section.at(x,y,z);
                    };
                    for(long key:dirty) {
                        if(Thread.currentThread().isInterrupted()) throw new CancellationException("Obsolete medium generation");
                        var geometry=captured.containsKey(key)?MediumGeometry.build(field,SectionPos.x(key)*16,SectionPos.y(key)*16,SectionPos.z(key)*16):null;
                        result.put(key,geometry==null||geometry.triangles()==0?null:geometry);
                    }
                    return result;
                    }
                });
            }
        }
    }
    private static long priority(long key,int x,int y,int z) {
        long dx=SectionPos.x(key)-(long)x,dy=SectionPos.y(key)-(long)y,dz=SectionPos.z(key)-(long)z;
        return dx*dx+dy*dy+dz*dz;
    }
    private static void publish() {
        if(batchChanged||!published) {
            compactProfiles();
            publishedMeshes=Map.copyOf(meshes);publishedProfiles=List.copyOf(profiles.keySet());published=true;revision++;
        }
        batch=false;
    }
    private static boolean scan(long key) {
        int sx=SectionPos.x(key),sy=SectionPos.y(key),sz=SectionPos.z(key);
        var chunk=chunks.get(chunkKey(sx,sz));
        if(chunk==null || sy<chunk.getMinSectionY() || sy>chunk.getMaxSectionY()) return sections.remove(key)!=null;
        var section=chunk.getSection(chunk.getSectionIndexFromSectionY(sy));
        if(!section.maybeHas(MediumWorld::participates)) return sections.remove(key)!=null;
        var palette=new ArrayList<MediumGeometry.Cell>();palette.add(MediumGeometry.Cell.AIR);
        var ids=new IdentityHashMap<MediumGeometry.Cell,Integer>();ids.put(MediumGeometry.Cell.AIR,0);
        short[] indices=new short[4096];var pos=new BlockPos.MutableBlockPos();
        for(int y=0;y<16;y++) for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
            var state=section.getBlockState(x,y,z);if(!participates(state)) continue;
            pos.set(sx*16+x,sy*16+y,sz*16+z);
            var fluid=state.getFluidState();
            Heights heights=fluid.isEmpty()?new Heights(0,0,0,0):heights(fluid.getType(),pos);
            int rgb=fluid.is(FluidTags.WATER)?BiomeColors.getAverageWaterColor(world,pos):0;
            var cell=cells.computeIfAbsent(new CellKey(state,heights,rgb),unused->capture(state,pos,heights,rgb));
            int id=ids.computeIfAbsent(cell,unused->{int result=palette.size();palette.add(cell);return result;});
            indices[y<<8|z<<4|x]=(short)id;
        }
        if(palette.size()==1) return sections.remove(key)!=null;
        boolean uniform=true;for(int i=1;i<4096;i++) if(indices[i]!=indices[0]) {uniform=false;break;}
        var captured=uniform?new Section(null,new MediumGeometry.Cell[]{palette.get(Short.toUnsignedInt(indices[0]))})
                :new Section(indices,palette.toArray(MediumGeometry.Cell[]::new));
        var previous=sections.get(key);
        if(previous!=null&&Arrays.equals(previous.indices,captured.indices)&&Arrays.equals(previous.palette,captured.palette)) return false;
        sections.put(key,captured);return true;
    }
    public static boolean participates(BlockState state) {
        var block=state.getBlock();var fluid=state.getFluidState();
        return fluid.is(FluidTags.WATER)||fluid.is(FluidTags.LAVA)||block instanceof TransparentBlock
                ||block instanceof StainedGlassPaneBlock||block==Blocks.GLASS_PANE||block==Blocks.TINTED_GLASS||block instanceof IceBlock||block==Blocks.POWDER_SNOW;
    }
    private static MediumGeometry.Cell capture(BlockState state,BlockPos pos,Heights heights,int rgb) {
        var result=new ArrayList<MediumGeometry.Box>();var block=state.getBlock();
        MediumProfile profile=null;
        if(block instanceof StainedGlassBlock glass) profile=MediumProfile.glass(glass.getColor().getTextureDiffuseColor(),false);
        else if(block instanceof StainedGlassPaneBlock glass) profile=MediumProfile.glass(glass.getColor().getTextureDiffuseColor(),false);
        else if(block==Blocks.TINTED_GLASS) profile=MediumProfile.glass(0x292531,true);
        else if(block instanceof IceBlock) profile=MediumProfile.ICE;
        else if(block instanceof TransparentBlock||block==Blocks.GLASS_PANE) profile=MediumProfile.GLASS;
        else if(block==Blocks.POWDER_SNOW) profile=MediumProfile.SNOW;
        if(profile!=null) append(result,state.getShape(world,pos),profile);
        var fluid=state.getFluidState();
        MediumGeometry.LiquidSurface surface=null;
        if(heights.nw>0&&(fluid.is(FluidTags.WATER)||fluid.is(FluidTags.LAVA))) {
            float height=heights.flat()?heights.nw:1;
            VoxelShape filled=Shapes.box(0,0,0,1,height,1);
            // Waterlogged solid volume stays solid; only its actual void contains liquid.
            VoxelShape occupied=state.getCollisionShape(world,pos);
            filled=Shapes.join(filled,occupied,BooleanOp.ONLY_FIRST);
            MediumProfile liquid=fluid.is(FluidTags.WATER)?MediumProfile.water(rgb):MediumProfile.LAVA;
            append(result,filled,liquid);
            if(!heights.flat()) surface=new MediumGeometry.LiquidSurface(profiles.get(liquid),heights.nw,heights.ne,heights.sw,heights.se);
        }
        return result.isEmpty()?MediumGeometry.Cell.AIR:new MediumGeometry.Cell(result,surface);
    }
    /** Same weighted corner heights and NW-SE diagonal as Minecraft 26.2 FluidRenderer. */
    private static Heights heights(net.minecraft.world.level.material.Fluid fluid,BlockPos pos) {
        float self=fluidHeight(fluid,pos);
        if(self>=1) return new Heights(1,1,1,1);
        float n=fluidHeight(fluid,pos.north()),s=fluidHeight(fluid,pos.south()),e=fluidHeight(fluid,pos.east()),w=fluidHeight(fluid,pos.west());
        return new Heights(average(fluid,self,n,w,pos.north().west()),average(fluid,self,n,e,pos.north().east()),
                average(fluid,self,s,w,pos.south().west()),average(fluid,self,s,e,pos.south().east()));
    }
    private static float fluidHeight(net.minecraft.world.level.material.Fluid fluid,BlockPos pos) {
        var state=world.getBlockState(pos);var liquid=state.getFluidState();
        if(fluid.isSame(liquid.getType())) return fluid.isSame(world.getFluidState(pos.above()).getType())?1:liquid.getOwnHeight();
        return state.isSolid()?-1:0;
    }
    private static float average(net.minecraft.world.level.material.Fluid fluid,float self,float a,float b,BlockPos corner) {
        if(a>=1||b>=1) return 1;
        float diagonal=a>0||b>0?fluidHeight(fluid,corner):-1;
        if(diagonal>=1) return 1;
        float sum=0,weight=0;
        for(float height:new float[]{self,a,b,diagonal}) if(height>=0) {float w=height>=.8f?10:1;sum+=height*w;weight+=w;}
        return sum/weight;
    }
    private static void append(List<MediumGeometry.Box> result,VoxelShape shape,MediumProfile profile) {
        int id=profiles.computeIfAbsent(profile,unused->profiles.size());
        for(var box:shape.toAabbs()) result.add(new MediumGeometry.Box(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ,id));
    }
    private static MediumGeometry.Cell cell(int x,int y,int z) {
        var section=sections.get(SectionPos.asLong(x>>4,y>>4,z>>4));
        return section==null?MediumGeometry.Cell.AIR:section.at(x,y,z);
    }
    /** Stable IDs during a batch; compact only when discarded biomes dominate the retained palette. */
    private static void compactProfiles() {
        if(profiles.size()<=256) return;
        var used=new BitSet();used.set(0);
        for(var section:sections.values()) for(var cell:section.palette) for(var box:cell.boxes()) used.set(box.medium());
        if(used.cardinality()*2>=profiles.size()) return;
        var old=List.copyOf(profiles.keySet());int[] remap=new int[old.size()];profiles.clear();
        for(int id=used.nextSetBit(0);id>=0;id=used.nextSetBit(id+1)) {remap[id]=profiles.size();profiles.put(old.get(id),profiles.size());}
        var mappedCells=new IdentityHashMap<MediumGeometry.Cell,MediumGeometry.Cell>();
        mappedCells.put(MediumGeometry.Cell.AIR,MediumGeometry.Cell.AIR);
        for(var entry:sections.long2ObjectEntrySet()) {
            var previous=entry.getValue();var palette=new MediumGeometry.Cell[previous.palette.length];
            for(int i=0;i<palette.length;i++) palette[i]=mappedCells.computeIfAbsent(previous.palette[i],cell->{
                var boxes=cell.boxes().stream().map(box->new MediumGeometry.Box(box.x0(),box.y0(),box.z0(),box.x1(),box.y1(),box.z1(),remap[box.medium()])).toList();
                var surface=cell.liquid();
                return new MediumGeometry.Cell(boxes,surface==null?null:new MediumGeometry.LiquidSurface(remap[surface.medium()],surface.nw(),surface.ne(),surface.sw(),surface.se()));
            });
            entry.setValue(new Section(previous.indices,palette));
        }
        for(var entry:meshes.long2ObjectEntrySet()) {
            var previous=entry.getValue();float[] labels=previous.labels().clone();
            for(int i=0;i<labels.length;i++) labels[i]=remap[(int)labels[i]];
            entry.setValue(new MediumGeometry.Geometry(previous.positions(),labels,previous.indices()));
        }
        cells.clear();
    }
    public static void reset() {
        if(meshing!=null) {meshing.cancel(true);meshing=null;}
        chunks.clear();sections.clear();meshes.clear();scans.clear();captures.clear();rebuilds.clear();cells.clear();profiles.clear();batch=false;batchChanged=false;
        profiles.put(MediumProfile.AIR,0);world=null;revision++;
        publishedMeshes=Map.of();publishedProfiles=List.of(MediumProfile.AIR);published=false;
    }
    private static long chunkKey(int x,int z) {return Integer.toUnsignedLong(x)|((long)z<<32);}
}
