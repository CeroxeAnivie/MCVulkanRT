package top.ceroxe.mcvulkanrt.renderer;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import top.ceroxe.mcvulkanrt.bridge.ViewAreaDepartures.Ticket;

/** Hidden native instances. Excess departures retire normally, without evicting other leaves. */
final class ParkedLeaves<K,V> {
    private record Held<V>(Ticket ticket,V leaf,long bytes) {}
    private final Map<K,Held<V>> held=new HashMap<>();
    private final int limit;
    private final long byteLimit;
    private long bytes;

    ParkedLeaves(int limit,long byteLimit){this.limit=limit;this.byteLimit=byteLimit;}
    boolean park(K key,V leaf,Ticket ticket,long charge){
        if(ticket==null||!ticket.pending()||held.size()>=limit||charge>byteLimit-bytes)return false;
        if(held.putIfAbsent(key,new Held<>(ticket,leaf,charge))!=null)return false;
        bytes+=charge;return true;
    }
    V wake(K key,Ticket ticket){
        if(ticket==null||!ticket.returned())return null;
        return take(key,ticket);
    }
    V take(K key,Ticket ticket){
        var old=held.get(key);
        if(old==null||old.ticket!=ticket)return null;
        held.remove(key);bytes-=old.bytes;return old.leaf;
    }
    boolean retire(boolean all,BiConsumer<K,V> remove){
        boolean changed=false;
        for(var it=held.entrySet().iterator();it.hasNext();){
            var entry=it.next();var old=entry.getValue();
            if(!all&&old.ticket.pending())continue;
            remove.accept(entry.getKey(),old.leaf);bytes-=old.bytes;it.remove();changed=true;
        }
        return changed;
    }
    int size(){return held.size();}
    long bytes(){return bytes;}
    void clear(){held.clear();bytes=0;}
}
