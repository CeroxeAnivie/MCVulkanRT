package top.ceroxe.mcvulkanrt.renderer;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.rt.renderer.api.*;

/** Diff independent immutable source snapshots; dynamic movement never scans the static source map. */
final class SparseLightingPublisher {
    private static final LongBuffer NO_REMOVALS=LongBuffer.allocate(0).asReadOnlyBuffer();
    private List<SparseLightSource> previousBlocks,previousDynamic;
    private List<SparseLightSource> previousWorld;
    private BlockLightIndex.SectionRange previousRange;
    private int previousBudget=-1;
    private Long2ObjectOpenHashMap<SparseLightSource> blocks=new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<SparseLightSource> dynamic=new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<SparseLightSource> blockScratch=new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<SparseLightSource> dynamicScratch=new Long2ObjectOpenHashMap<>();

    SceneTransaction apply(SparseLightingControl control,SceneTransaction transaction,long revision,
            List<SparseLightSource> blockSnapshot,List<SparseLightSource> dynamicSnapshot) {
        return apply(control,transaction,revision,blockSnapshot,dynamicSnapshot,null);
    }
    SceneTransaction apply(SparseLightingControl control,SceneTransaction transaction,long revision,
            List<SparseLightSource> blockSnapshot,List<SparseLightSource> dynamicSnapshot,
            BlockLightIndex.SectionRange receiverRange) {
        int maximum=control.sparseLightingCapacity().maximumSources();
        int budget=maximum-dynamicSnapshot.size();
        var selected=select(blockSnapshot,receiverRange,budget,maximum,dynamicSnapshot.size());
        var accepted=applySnapshots(control,transaction,revision,selected,dynamicSnapshot);
        // A rejected API transaction must not change the residency selection used on retry.
        previousWorld=blockSnapshot;previousRange=receiverRange;previousBudget=budget;
        return accepted;
    }
    private List<SparseLightSource> select(List<SparseLightSource> world,BlockLightIndex.SectionRange range,
            int budget,int maximum,int dynamicCount) {
        if(budget<0)throw capacityExceeded(maximum,0,dynamicCount);
        if(world.size()<=budget)return world;
        if(world==previousWorld&&Objects.equals(range,previousRange)&&budget==previousBudget)return previousBlocks;
        var selected=new ArrayList<SparseLightSource>(budget);
        int required=0;
        for(var source:world)if(required(source,range)) {
            required++;
            if(required<=budget)selected.add(source);
        }
        if(required>budget)throw capacityExceeded(maximum,required,dynamicCount);
        // Keep loaded residents before admitting optional sources. Receiver movement only
        // evicts sources when required to fit the public API capacity, never just for culling.
        for(var source:world) {
            if(selected.size()==budget)break;
            if(!required(source,range)&&blocks.containsKey(source.id()))selected.add(source);
        }
        for(var source:world) {
            if(selected.size()==budget)break;
            if(!required(source,range)&&!blocks.containsKey(source.id()))selected.add(source);
        }
        return List.copyOf(selected);
    }
    private static boolean required(SparseLightSource source,BlockLightIndex.SectionRange range) {
        if(range==null)return true;
        int x=((int)Math.floor(source.x()))>>4,y=((int)Math.floor(source.y()))>>4,z=((int)Math.floor(source.z()))>>4;
        return x>=range.minX()&&x<=range.maxX()&&y>=range.minY()&&y<=range.maxY()&&z>=range.minZ()&&z<=range.maxZ();
    }
    private static IllegalArgumentException capacityExceeded(int maximum,int required,int dynamic) {
        return new IllegalArgumentException("Sparse source capacity exceeded: required static="+required
                +", dynamic="+dynamic+", maximumSources="+maximum);
    }
    private SceneTransaction applySnapshots(SparseLightingControl control,SceneTransaction transaction,long revision,
            List<SparseLightSource> blockSnapshot,List<SparseLightSource> dynamicSnapshot) {
        boolean reset=transaction!=null&&transaction.reset();
        if(transaction==null && blockSnapshot==previousBlocks && dynamicSnapshot==previousDynamic)return null;
        var upserts=new ArrayList<SparseLightSource>();
        var removals=new LongArrayList();
        var nextBlocks=reset||blockSnapshot!=previousBlocks?diff(blocks,blockScratch,blockSnapshot,reset,upserts,removals):blocks;
        var nextDynamic=reset||dynamicSnapshot!=previousDynamic?diff(dynamic,dynamicScratch,dynamicSnapshot,reset,upserts,removals):dynamic;
        if(transaction==null && upserts.isEmpty() && removals.isEmpty()) {
            accepted(blockSnapshot,dynamicSnapshot,nextBlocks,nextDynamic);
            return null;
        }
        if(transaction==null) transaction=SceneTransaction.builder(revision+1).build();
        long accepted=control.apply(transaction,upserts,removals.isEmpty()?NO_REMOVALS.duplicate():LongBuffer.wrap(removals.toLongArray()))
                .acceptedSceneRevision();
        if(accepted!=transaction.revision()) throw new IllegalStateException("Sparse lighting transaction revision mismatch");
        accepted(blockSnapshot,dynamicSnapshot,nextBlocks,nextDynamic);
        return transaction;
    }
    private void accepted(List<SparseLightSource> blockSnapshot,List<SparseLightSource> dynamicSnapshot,
            Long2ObjectOpenHashMap<SparseLightSource> nextBlocks,Long2ObjectOpenHashMap<SparseLightSource> nextDynamic) {
        if(nextBlocks!=blocks){blockScratch=blocks;blocks=nextBlocks;}
        if(nextDynamic!=dynamic){dynamicScratch=dynamic;dynamic=nextDynamic;}
        previousBlocks=blockSnapshot;previousDynamic=dynamicSnapshot;
    }
    private static Long2ObjectOpenHashMap<SparseLightSource> diff(Long2ObjectOpenHashMap<SparseLightSource> old,
            Long2ObjectOpenHashMap<SparseLightSource> next,
            List<SparseLightSource> snapshot,boolean reset,List<SparseLightSource> upserts,LongArrayList removals) {
        // Keep the last accepted map intact until API admission succeeds. Reuse the other map's
        // primitive backing arrays instead of allocating the entire light population every frame.
        next.clear();next.ensureCapacity(snapshot.size());
        for(var source:snapshot) {
            if(next.put(source.id(),source)!=null) throw new IllegalArgumentException("Duplicate source identity");
            if(reset || !source.equals(old.get(source.id()))) upserts.add(source);
        }
        if(!reset) for(long id:old.keySet()) if(!next.containsKey(id)) removals.add(id);
        return next;
    }
    void reset() {blocks.clear();dynamic.clear();blockScratch.clear();dynamicScratch.clear();
        previousBlocks=previousDynamic=previousWorld=null;previousRange=null;previousBudget=-1;}
}
