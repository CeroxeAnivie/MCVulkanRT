package top.ceroxe.mcvulkanrt.renderer;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.BiConsumer;

/** Opt-in diagnostics only: no assets, no native ownership, no cache policy changes. */
final class SceneChurnAudit<K,S> {
    private record Retired<S>(long sourceId,long apiId,long frame,String reason,String nativeState,WeakReference<S> source){}
    private final LinkedHashMap<K,Retired<S>> retired=new LinkedHashMap<>();
    private final Map<Long,Long> wanted=new HashMap<>();
    private final BiConsumer<String,Long> recorder;
    private final int capacity;
    private long frame;
    SceneChurnAudit(int capacity,BiConsumer<String,Long> recorder){if(capacity<1)throw new IllegalArgumentException();this.capacity=capacity;this.recorder=recorder;}
    void begin(){frame++;}
    private void count(String metric,long value){recorder.accept("scene.churn."+metric,value);}
    void wanted(long sourceId){
        var previous=wanted.put(sourceId,frame);
        if(previous!=null&&previous!=frame&&previous<frame-1){count("residentReactivations",1);gap("residentReactivateGap",frame-previous);}
    }
    void replaced(long oldSource,boolean exact){wanted.remove(oldSource);count(exact?"residentReplacement.exact":"residentReplacement.changedShadowInputs",1);}
    void retire(K key,long sourceId,long apiId,S source,String nativeState,boolean budget,long bytes){
        String reason=budget?"budget":"age";
        wanted.remove(sourceId);
        count("retired."+reason+"."+nativeState,1);count("retiredBytes."+reason+"."+nativeState,bytes);
        if(retired.remove(key)!=null)count("historyOverwritten",1);
        retired.put(key,new Retired<>(sourceId,apiId,frame,reason,nativeState,new WeakReference<>(source)));
        if(retired.size()>capacity){var iterator=retired.entrySet().iterator();iterator.next();iterator.remove();count("historyCapacityEvictions",1);}
    }
    void cold(K key,long sourceId,long apiId,S source,String nativeState,BiPredicate<S,S> exact){
        count("coldNativeState."+nativeState,1);
        var previous=retired.remove(key);if(previous==null){count("cold.noHistory",1);return;}
        String prefix="coldAfter."+previous.reason+"."+previous.nativeState;
        gap(prefix+".gap",frame-previous.frame);
        if(previous.sourceId==sourceId){
            count(prefix+".sameNativeSource",1);
            count(prefix+(previous.apiId==apiId?".sameApiIdentity":".changedApiIdentity"),1);
            return;
        }
        count(prefix+".newNativeSource",1);
        var old=previous.source.get();
        count(prefix+(old==null?".shadowContentUnknownCollected":exact.test(old,source)?".exactShadowContent":".changedShadowContent"),1);
    }
    private void gap(String prefix,long gap){
        count(prefix+".frames",gap);
        count(prefix+(gap<=1?".one":gap<=4?".twoToFour":gap<=16?".fiveToSixteen":gap<=64?".seventeenToSixtyFour":".overSixtyFour"),1);
    }
    void clear(){retired.clear();wanted.clear();frame=0;}
    int historySize(){return retired.size();}
}
