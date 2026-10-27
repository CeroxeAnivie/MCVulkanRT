package top.ceroxe.mcvulkanrt.lighting;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.shorts.Short2IntMaps;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Stable application-data addresses and immutable page updates for a moving light envelope. */
public final class BlockLightTimeline {
    public record Snapshot(ResourceData data, int sources, int sections, int changedBytes) {}
    private Layout layout;

    public Snapshot capture(BlockLightIndex index, BlockLightIndex.SectionRange range, long now, boolean complete) {
        index.advance(now);
        var selected=index.select(range,true);
        ResourceData previous=layout==null ? null : layout.data;
        try {
            if(layout==null || layout.sources.size()>selected.size()*2L+32) throw new Capacity();
            layout.update(selected,complete);
        } catch(Capacity exhausted) {
            layout=new Layout(selected,complete);
        }
        int count=0;
        for(var section:selected) count=Math.addExact(count,section.count());
        int[] changed={0};
        layout.data.forEachChangedRange(previous,(offset,bytes)->changed[0]=Math.addExact(changed[0],bytes.remaining()));
        return new Snapshot(layout.data,count,selected.size(),changed[0]);
    }

    private static int capacity(long minimum) {
        int value=2;
        while(value<minimum) value=Math.multiplyExact(value,2);
        return value;
    }
    private static ByteBuffer buffer(int words) { return ByteBuffer.allocate(Math.multiplyExact(words,4)).order(ByteOrder.LITTLE_ENDIAN); }
    private static final class Capacity extends RuntimeException { Capacity() {super(null,null,false,false);} }
    private static final class Source {
        final BlockLightIndex.Section key;
        final int bucket;
        int offset,capacity;
        boolean active;
        Object contentVersion;
        Source(BlockLightIndex.Section key,int bucket) {this.key=key;this.bucket=bucket;}
        boolean matches(BlockLightIndex.UploadSection section) {
            return active && contentVersion == section.contentVersion();
        }
    }
    private static final class Receiver {
        final BlockLightIndex.Section key;
        final int bucket;
        final IntArrayList records=new IntArrayList();
        Receiver(BlockLightIndex.Section key,int bucket) {this.key=key;this.bucket=bucket;}
    }
    private static final class Layout {
        final Map<BlockLightIndex.Section,Source> sources=new HashMap<>();
        final Map<BlockLightIndex.Section,Receiver> receivers=new HashMap<>();
        final Source[] sourceBuckets;
        final Receiver[] receiverBuckets;
        final int receiverStart,linksStart,totalWords;
        int cursor;
        ResourceData data;
        ByteBuffer initial;
        byte[] lastHeader;
        List<ResourceData.Update> updates;
        final Set<Receiver> changedReceivers=new LinkedHashSet<>();

        Layout(List<BlockLightIndex.UploadSection> selected,boolean complete) {
            sourceBuckets=new Source[capacity(selected.size()*4L)];
            var receiverKeys=new HashSet<BlockLightIndex.Section>();
            long payload=0;
            for(var section:selected) {
                neighbours(section.key(),receiverKeys::add);
                payload=Math.addExact(payload,(long)capacity(section.count())*BlockLightIndex.TIMELINE_STRIDE);
            }
            receiverBuckets=new Receiver[capacity(receiverKeys.size()*4L)];
            receiverStart=Math.addExact(BlockLightIndex.HEADER_WORDS,Math.multiplyExact(sourceBuckets.length,8));
            linksStart=Math.addExact(receiverStart,Math.multiplyExact(receiverBuckets.length,8));
            cursor=Math.addExact(linksStart,Math.multiplyExact(receiverBuckets.length,27));
            totalWords=Math.toIntExact(Math.addExact(cursor,Math.max(256,payload*2)));
            initial=buffer(totalWords);
            update(selected,complete);
        }

        void update(List<BlockLightIndex.UploadSection> selected,boolean complete) {
            updates=new ArrayList<>(); changedReceivers.clear();
            var live=new HashSet<BlockLightIndex.Section>();
            for(var section:selected) {
                live.add(section.key());
                Source source=sources.get(section.key());
                if(source==null) {
                    if(sources.size()+1>sourceBuckets.length/2) throw new Capacity();
                    int bucket=BlockLightIndex.hash(section.key().x(),section.key().y(),section.key().z())&(sourceBuckets.length-1);
                    while(sourceBuckets[bucket]!=null) bucket=(bucket+1)&(sourceBuckets.length-1);
                    source=new Source(section.key(),bucket); sourceBuckets[bucket]=source; sources.put(section.key(),source);
                    int record=BlockLightIndex.HEADER_WORDS+bucket*8;
                    neighbours(section.key(),key->addReceiver(key,record));
                }
                if(!source.matches(section)) writeSource(source,section);
            }
            for(var source:sources.values()) if(source.active && !live.contains(source.key)) {
                source.active=false; source.contentVersion=null;
                writeRecord(source,0,0);
            }
            for(var receiver:changedReceivers) writeReceiver(receiver);
            writeHeader(selected,complete);
            if(initial!=null) { data=new ResourceData(initial); initial=null; }
            else if(!updates.isEmpty()) data=data.withUpdates(updates);
            updates=null;
        }

        void addReceiver(BlockLightIndex.Section key,int record) {
            var receiver=receivers.get(key);
            if(receiver==null) {
                if(receivers.size()+1>receiverBuckets.length/2) throw new Capacity();
                int bucket=BlockLightIndex.hash(key.x(),key.y(),key.z())&(receiverBuckets.length-1);
                while(receiverBuckets[bucket]!=null) bucket=(bucket+1)&(receiverBuckets.length-1);
                receiver=new Receiver(key,bucket); receiverBuckets[bucket]=receiver; receivers.put(key,receiver);
            }
            receiver.records.add(record); changedReceivers.add(receiver);
        }

        void writeSource(Source source,BlockLightIndex.UploadSection section) {
            if(source.capacity<section.count()) {
                int needed=capacity(section.count());
                long end=(long)cursor+needed*BlockLightIndex.TIMELINE_STRIDE;
                if(end>totalWords) throw new Capacity();
                source.offset=cursor; source.capacity=needed; cursor=(int)end;
            }
            var bytes=buffer(Math.multiplyExact(section.count(),BlockLightIndex.TIMELINE_STRIDE));
            int maximum=0;
            if(section.values()!=null) for(var entries=Short2IntMaps.fastIterator(section.values());entries.hasNext();) {
                var entry=entries.next(); short local=entry.getShortKey(); int value=entry.getIntValue();
                var change=section.changes()==null ? null : section.changes().get(local);
                maximum=Math.max(maximum,writeLight(bytes,local,value,change));
            }
            if(section.changes()!=null) for(var entry:section.changes().entrySet()) {
                if(section.values()!=null && section.values().containsKey(entry.getKey().shortValue())) continue;
                maximum=Math.max(maximum,writeLight(bytes,entry.getKey(),0,entry.getValue()));
            }
            bytes.flip(); write(source.offset,bytes); writeRecord(source,section.count(),maximum);
            source.contentVersion=section.contentVersion(); source.active=true;
        }

        int writeLight(ByteBuffer bytes,short local,int value,LightTransition change) {
            int rgb=value>>>4;
            bytes.putInt(Short.toUnsignedInt(local)|((value&15)<<12)).putInt(rgb);
            int maximum;
            if(change==null) {
                maximum=value&15;
                bytes.putFloat(maximum).putFloat(((rgb>>>16)&255)/255f).putFloat(((rgb>>>8)&255)/255f).putFloat((rgb&255)/255f).putLong(0);
            } else {
                var from=change.from();
                maximum=(int)Math.ceil(Math.max(from.level(),change.to().level()));
                bytes.putFloat(from.level()).putFloat(from.red()).putFloat(from.green()).putFloat(from.blue()).putLong(change.started());
            }
            return maximum;
        }

        void writeRecord(Source source,int count,int maximum) {
            var bytes=buffer(8);
            bytes.putInt(source.key.x()).putInt(source.key.y()).putInt(source.key.z()).putInt(source.offset)
                    .putInt(count).putInt(maximum).putInt(0).putInt(1).flip();
            // A zero-count retained key keeps collision chains intact and contributes no light.
            write(BlockLightIndex.HEADER_WORDS+source.bucket*8,bytes);
        }

        void writeReceiver(Receiver receiver) {
            int offset=linksStart+receiver.bucket*27;
            var record=buffer(8);
            record.putInt(receiver.key.x()).putInt(receiver.key.y()).putInt(receiver.key.z()).putInt(offset)
                    .putInt(receiver.records.size()).putInt(0).putInt(0).putInt(0).flip();
            write(receiverStart+receiver.bucket*8,record);
            var links=buffer(receiver.records.size());
            for(int i=0;i<receiver.records.size();i++) links.putInt(receiver.records.getInt(i));
            links.flip(); write(offset,links);
        }

        void writeHeader(List<BlockLightIndex.UploadSection> selected,boolean complete) {
            var header=buffer(BlockLightIndex.HEADER_WORDS);
            int count=0,minX=Integer.MAX_VALUE,minY=minX,minZ=minX,maxX=Integer.MIN_VALUE,maxY=maxX,maxZ=maxX;
            for(var section:selected) {
                count=Math.addExact(count,section.count()); var key=section.key();
                minX=Math.min(minX,key.x());minY=Math.min(minY,key.y());minZ=Math.min(minZ,key.z());
                maxX=Math.max(maxX,key.x());maxY=Math.max(maxY,key.y());maxZ=Math.max(maxZ,key.z());
            }
            header.putInt(BlockLightIndex.TIMELINE_MAGIC).putInt(sourceBuckets.length-1).putInt(count).putInt(selected.size())
                    .putInt(complete?1:0).putInt(receiverStart).putInt(receiverBuckets.length-1).putInt(0)
                    .putInt(minX).putInt(minY).putInt(minZ).putInt(maxX).putInt(maxY).putInt(maxZ).putInt(0).putInt(0);
            if(!Arrays.equals(lastHeader,header.array())) {lastHeader=header.array();header.flip();write(0,header);}
        }

        void write(int wordOffset,ByteBuffer bytes) {
            if(initial!=null) initial.put(Math.multiplyExact(wordOffset,4),bytes,bytes.position(),bytes.remaining());
            else updates.add(new ResourceData.Update(Math.multiplyExact(wordOffset,4),new ResourceData(bytes)));
        }
    }

    private static void neighbours(BlockLightIndex.Section source,java.util.function.Consumer<BlockLightIndex.Section> consumer) {
        for(int y=-1;y<=1;y++) for(int z=-1;z<=1;z++) for(int x=-1;x<=1;x++) {
            long rx=(long)source.x()+x,ry=(long)source.y()+y,rz=(long)source.z()+z;
            if(rx<Integer.MIN_VALUE||rx>Integer.MAX_VALUE||ry<Integer.MIN_VALUE||ry>Integer.MAX_VALUE||rz<Integer.MIN_VALUE||rz>Integer.MAX_VALUE) continue;
            consumer.accept(new BlockLightIndex.Section((int)rx,(int)ry,(int)rz));
        }
    }
}
