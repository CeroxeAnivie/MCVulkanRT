package top.ceroxe.mcvulkanrt.renderer;

import it.unimi.dsi.fastutil.longs.Long2ObjectRBTreeMap;
import top.ceroxe.rt.renderer.api.*;

/** Persistent assets, but exactly one stable ordered set of this frame's live instances. */
final class FrameScene {
    private static final class Entry {
        SceneInstance source;PrimitiveInstance primitive;int mask;long seen;
        Entry(SceneInstance source,PrimitiveInstance primitive,int mask){this.source=source;this.primitive=primitive;this.mask=mask;}
    }
    private final Long2ObjectRBTreeMap<Entry> terrain=new Long2ObjectRBTreeMap<>();
    private long epoch;private boolean changed;
    private FramePrimitiveBatch features,last=FramePrimitiveBatch.empty();
    void begin(){epoch++;}
    void select(SceneInstance source,boolean receiver){
        int mask=receiver?source.visibilityMask():source.visibilityMask()&~1;
        var entry=terrain.get(source.id());
        if(entry==null||entry.source!=source||entry.mask!=mask){
            var primitive=PrimitiveInstance.from(source).toBuilder().visibilityMask(mask)
                    .previousTransform(source.transform()).build();
            if(entry==null){entry=new Entry(source,primitive,mask);terrain.put(source.id(),entry);changed=true;}
            else{if(!entry.primitive.equals(primitive)){entry.primitive=primitive;changed=true;}entry.source=source;entry.mask=mask;}
        }
        entry.seen=epoch;
    }
    FramePrimitiveBatch finish(FramePrimitiveBatch featureBatch){
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try{
            for(var iterator=terrain.values().iterator();iterator.hasNext();)if(iterator.next().seen!=epoch){iterator.remove();changed=true;}
            if(changed||features!=featureBatch){
                var batch=FramePrimitiveBatch.builder();
                for(var entry:terrain.values())batch.add(entry.primitive);
                batch.addAll(featureBatch.primitives());
                last=batch.build();features=featureBatch;changed=false;
            }
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.frameTerrainPrimitives",terrain.size());
            return last;
        }finally{top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.frameBatchBuild",started);}
    }
    FramePrimitiveBatch primitives(){return last;}
    void reset(){terrain.clear();epoch=0;changed=false;features=null;last=FramePrimitiveBatch.empty();}
}
