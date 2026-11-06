package top.ceroxe.mcvulkanrt.renderer;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import top.ceroxe.rt.renderer.api.*;

/** Diff independent immutable source snapshots; dynamic movement never scans the static source map. */
final class SparseLightingPublisher {
    private static final LongBuffer NO_REMOVALS=LongBuffer.allocate(0).asReadOnlyBuffer();
    private List<SparseLightSource> previousBlocks,previousDynamic;
    private Long2ObjectOpenHashMap<SparseLightSource> blocks=new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<SparseLightSource> dynamic=new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<SparseLightSource> blockScratch=new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<SparseLightSource> dynamicScratch=new Long2ObjectOpenHashMap<>();

    SceneTransaction apply(SparseLightingControl control,SceneTransaction transaction,long revision,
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
    void reset() {blocks.clear();dynamic.clear();blockScratch.clear();dynamicScratch.clear();previousBlocks=previousDynamic=null;}
}
