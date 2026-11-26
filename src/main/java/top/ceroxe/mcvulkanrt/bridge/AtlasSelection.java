package top.ceroxe.mcvulkanrt.bridge;

import java.util.*;

/** Exact render-thread source membership; no frame, camera, or animation approximation. */
final class AtlasSelection<T> {
    private static final class Entry<T> {
        final Object source; final T[] tiles; long seen;
        Entry(Object source,T[] tiles){this.source=source;this.tiles=tiles;}
    }
    private final IdentityHashMap<Object,Entry<T>> sources=new IdentityHashMap<>();
    private final IdentityHashMap<T,Integer> users=new IdentityHashMap<>();
    private final Set<T> selected;
    private List<Entry<T>> order=List.of();
    private ArrayList<Entry<T>> next;
    private long frame;
    private int cursor,seen,added,removed;
    private boolean stableOrder;
    AtlasSelection(Set<T> selected){this.selected=selected;}
    void begin(){frame++;cursor=seen=added=removed=0;next=null;stableOrder=true;}
    /** True means the immutable source already owns its exact tile list. */
    boolean mark(Object source){
        if(next==null&&cursor<order.size()&&order.get(cursor).source==source){cursor++;return true;}
        changed();var entry=sources.get(source);
        if(entry==null)return false;
        append(entry);return true;
    }
    void add(Object source,T[] tiles){
        if(next==null||sources.containsKey(source))throw new IllegalStateException("Atlas source was not marked missing");
        var entry=new Entry<T>(source,tiles);sources.put(source,entry);added++;
        retain(tiles);
        append(entry);
    }
    private void changed(){
        if(next!=null)return;
        stableOrder=false;
        next=new ArrayList<>(Math.max(order.size(),cursor+1));
        int prefix=cursor;cursor=0;
        for(int i=0;i<prefix;i++)append(order.get(i));
    }
    private void append(Entry<T> entry){
        next.add(entry);cursor++;if(entry.seen!=frame){entry.seen=frame;seen++;}
    }
    void end(){
        if(next==null&&cursor==order.size())return;
        changed();
        if(seen!=sources.size())for(var iterator=sources.values().iterator();iterator.hasNext();){
            var entry=iterator.next();if(entry.seen==frame)continue;
            release(entry.tiles);
            iterator.remove();removed++;
        }
        order=next;next=null;
    }
    int added(){return added;}
    int removed(){return removed;}
    boolean stableOrder(){return stableOrder;}
    // Resident section ownership and per-frame feature ownership share the same tile counts.
    void retain(T[] tiles){for(var tile:tiles){var count=users.get(tile);users.put(tile,count==null?1:count+1);if(count==null)selected.add(tile);}}
    void release(T[] tiles){for(var tile:tiles){int count=users.get(tile)-1;if(count==0){users.remove(tile);selected.remove(tile);}else users.put(tile,count);}}
    void clear(){sources.clear();users.clear();selected.clear();order=List.of();next=null;cursor=seen=added=removed=0;}
}
