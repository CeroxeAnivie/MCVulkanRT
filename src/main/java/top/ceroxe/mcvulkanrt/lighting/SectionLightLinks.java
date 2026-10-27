package top.ceroxe.mcvulkanrt.lighting;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import it.unimi.dsi.fastutil.ints.IntArrayList;

/** Exact transpose of the +/-one-section query, retaining every source record. */
final class SectionLightLinks {
    private final Map<BlockLightIndex.Section,IntArrayList> receivers=new LinkedHashMap<>();
    private final int buckets,links;
    SectionLightLinks(Map<BlockLightIndex.Section,Integer> sources) {
        int count=0;
        for(var source:sources.entrySet()) {
            var s=source.getKey();
            for(int y=-1;y<=1;y++) for(int z=-1;z<=1;z++) for(int x=-1;x<=1;x++) {
                long rx=(long)s.x()+x,ry=(long)s.y()+y,rz=(long)s.z()+z;
                if(rx<Integer.MIN_VALUE || rx>Integer.MAX_VALUE || ry<Integer.MIN_VALUE || ry>Integer.MAX_VALUE || rz<Integer.MIN_VALUE || rz>Integer.MAX_VALUE) continue;
                receivers.computeIfAbsent(new BlockLightIndex.Section((int)rx,(int)ry,(int)rz),key->new IntArrayList())
                        .add(source.getValue().intValue());count++;
            }
        }
        links=count;int capacity=2;
        while(capacity<receivers.size()*2L) capacity=Math.multiplyExact(capacity,2);
        buckets=capacity;
    }
    int mask() {return buckets-1;}
    int words() {return Math.addExact(Math.multiplyExact(buckets,8),links);}
    void write(ByteBuffer target,int start) {
        int cursor=start+buckets*8;
        for(var entry:receivers.entrySet()) {
            var s=entry.getKey();int bucket=BlockLightIndex.hash(s.x(),s.y(),s.z())&(buckets-1);
            while(target.getInt((start+bucket*8+4)*4)!=0) bucket=(bucket+1)&(buckets-1);
            int record=(start+bucket*8)*4;
            target.putInt(record,s.x()).putInt(record+4,s.y()).putInt(record+8,s.z())
                    .putInt(record+12,cursor).putInt(record+16,entry.getValue().size());
            for(int i=0;i<entry.getValue().size();i++) target.putInt(cursor++*4,entry.getValue().getInt(i));
        }
    }
    static Map<BlockLightIndex.Section,Integer> sourceRecords(Iterable<BlockLightIndex.Section> sections,int start,int buckets) {
        var result=new LinkedHashMap<BlockLightIndex.Section,Integer>();var used=new boolean[buckets];
        for(var s:sections) {
            int bucket=BlockLightIndex.hash(s.x(),s.y(),s.z())&(buckets-1);
            while(used[bucket]) bucket=(bucket+1)&(buckets-1);
            used[bucket]=true;result.put(s,start+bucket*8);
        }
        return result;
    }
}
