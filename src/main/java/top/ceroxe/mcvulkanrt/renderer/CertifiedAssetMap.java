package top.ceroxe.mcvulkanrt.renderer;

import java.util.HashMap;
import java.util.Map;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Owner-monitor confined. API5 only writes these private asset maps with clear/putAll. */
public final class CertifiedAssetMap<K,V> extends HashMap<K,V> {
    private Map<K,V> snapshot;
    public CertifiedAssetMap(Map<K,V> initial){super(initial);}
    public Map<K,V> snapshot(){
        if(snapshot==null){snapshot=Map.copyOf(this);ComponentTiming.count("api.assets.snapshotCopyEntries",size());}
        else ComponentTiming.count("api.assets.snapshotReuseEntries",size());
        return snapshot;
    }
    public void replaceFrom(Map<? extends K,? extends V> source){
        if(source==this||source==snapshot){ComponentTiming.count("api.assets.replaceAvoidedEntries",size());return;}
        // Freeze before mutating the active owner; pending generations never borrow mutable maps.
        Map<K,V> next=Map.copyOf(source);
        super.clear();super.putAll(next);snapshot=next;
        ComponentTiming.count("api.assets.replaceCopiedEntries",size());
    }
    @Override public void clear(){snapshot=null;super.clear();}
    @Override public void putAll(Map<? extends K,? extends V> source){snapshot=null;super.putAll(source);}
}
