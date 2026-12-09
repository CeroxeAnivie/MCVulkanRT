package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.HashMap;
import java.util.List;
import top.ceroxe.rt.renderer.api.AffineTransform;

/** Render-thread snapshots, grouped by source and stream rather than the combined native vertex buffer. */
final class RetainedFeatureCapture {
    record Span(Object owner,int first,int end) {}
    @FunctionalInterface interface RangeConsumer {void accept(Object owner,int first,int end);}

    /** Intersect ownership boundaries with already retained ModelPart spans, including unmarked gaps. */
    static void visitRanges(Object fallback,int count,int corners,List<Span> sources,List<RigidFeatureCapture.Span> copied,
            RangeConsumer consumer){
        int previous=0;
        boolean aligned=true;
        for(var source:sources){
            if(source.first()<previous||source.end()<source.first()||source.end()>count)
                throw new IllegalStateException("Invalid feature capture source span");
            aligned&=source.first()%corners==0&&source.end()%corners==0;
            previous=source.end();
        }
        // A custom renderer can complete a primitive across submit boundaries. Keep its original combined range.
        if(!aligned)sources=List.of();
        int cursor=0,rigid=0;
        for(var source:sources){
            rigid=visitUncopied(fallback,cursor,source.first(),copied,rigid,consumer);
            rigid=visitUncopied(source.owner(),source.first(),source.end(),copied,rigid,consumer);
            cursor=source.end();
        }
        visitUncopied(fallback,cursor,count,copied,rigid,consumer);
    }
    private static int visitUncopied(Object owner,int first,int end,List<RigidFeatureCapture.Span> copied,int rigid,
            RangeConsumer consumer){
        int cursor=first;
        while(rigid<copied.size()&&copied.get(rigid).end()<=cursor)rigid++;
        while(rigid<copied.size()&&copied.get(rigid).first()<end){
            var span=copied.get(rigid);
            int before=Math.max(cursor,Math.min(end,span.first()));
            if(before>cursor)consumer.accept(owner,cursor,before);
            int after=Math.min(end,span.end());
            if(!span.copied()&&after>before)consumer.accept(owner,before,after);
            cursor=after;
            if(span.end()>end)break;
            rigid++;
        }
        if(cursor<end)consumer.accept(owner,cursor,end);
        return rigid;
    }
    private static final int MAX_RANGES=4096;
    private record GeometryKey(FeatureVertices vertices) {
        @Override public int hashCode(){return vertices.captureHash();}
        @Override public boolean equals(Object other){
            return other instanceof GeometryKey key&&(vertices==key.vertices||vertices.same(key.vertices));
        }
    }
    private static final class Owner {
        final IdentityHashMap<Object,Stream> streams=new IdentityHashMap<>();
    }
    private static final class Stream {
        final ArrayList<Range> ranges=new ArrayList<>();
        long epoch;
        long saturated;
        int next;
    }
    private static final class Range {
        // The published identity deliberately has no reference back to an entity or a native buffer.
        final Object identity=new Object();
        FeatureGeometry.Part part;

        FeatureGeometry.Part decode(FeatureGeometry.Material material,ByteBuffer source,VertexFormat format,
                PrimitiveTopology topology,int first,int count,double dx,double dy,double dz,int x,int y,int z,int mask,
                FeatureVertices streamExample){
            var translation=new FeatureVertices.Translation(x,y,z);
            var vertices=FeatureVertices.decodeRange(source,format,topology,first,count,dx,dy,dz,
                    part==null?streamExample:part.vertices(),translation);
            float tx=x+translation.x,ty=y+translation.y,tz=z+translation.z;
            var transform=part==null?null:part.transform();
            var rebased=part!=null&&vertices.positions()!=part.vertices().positions()
                    ?rebaseOwnedVertices(vertices,tx,ty,tz,part,mask==FeatureGeometry.SHADOW_CASTER
                            &&part.visibilityMask()==mask&&part.material().equals(material)):null;
            if(rebased!=null)vertices=rebased;
            else if(transform==null||Float.floatToRawIntBits(transform.element(3))!=Float.floatToRawIntBits(tx)
                    ||Float.floatToRawIntBits(transform.element(7))!=Float.floatToRawIntBits(ty)
                    ||Float.floatToRawIntBits(transform.element(11))!=Float.floatToRawIntBits(tz))
                transform=new AffineTransform(1,0,0,tx,0,1,0,ty,0,0,1,tz);
            if(part==null||part.vertices()!=vertices||part.transform()!=transform||part.visibilityMask()!=mask
                    ||!part.material().equals(material))
                part=new FeatureGeometry.Part(material,vertices,mask,transform,identity);
            return part;
        }
        private static FeatureVertices rebaseOwnedVertices(FeatureVertices vertices,float x,float y,float z,
                FeatureGeometry.Part previous,boolean shadowOnlyMatch){
            var positions=vertices.positions();var transform=previous.transform();var old=previous.vertices();
            boolean identical=shadowOnlyMatch&&vertices.sharesDecodedSurface(old);
            // A capture is not a submission receipt. Compare against the tuple the ordinary
            // rebase would emit now, not a moving tolerance around the last observation.
            for(int i=0;i<positions.length;i++){
                float world=positions[i]+(i%3==0?x:i%3==1?y:z),base=transform.element(i%3*4+3),local=world-base;
                if(Float.floatToRawIntBits(local+base)!=Float.floatToRawIntBits(world))return null;
                if(identical&&Float.floatToRawIntBits(local)!=Float.floatToRawIntBits(old.positions()[i]))identical=false;
            }
            if(identical)return old;
            // Only the fresh decoder-owned position array may be rewritten; never mutate the prior frame.
            for(int i=0;i<positions.length;i++)
                positions[i]=(positions[i]+(i%3==0?x:i%3==1?y:z))-transform.element(i%3*4+3);
            return vertices;
        }
    }

    private final IdentityHashMap<Object,Owner> owners=new IdentityHashMap<>();
    // Rebuilt from the admitted ranges each frame: no independent lifetime or uncharged geometry cache.
    private final HashMap<GeometryKey,FeatureVertices> geometries=new HashMap<>();
    // Let new owners compare against an already admitted mesh before allocating
    // any channels. The decoder verifies every element and copies on change.
    private final IdentityHashMap<Object,FeatureVertices> streamExamples=new IdentityHashMap<>();
    private final long budget;
    private final int maxRanges;
    private long epoch,bytes;
    private int ranges;

    RetainedFeatureCapture(long budget){this(budget,MAX_RANGES);}
    RetainedFeatureCapture(long budget,int maxRanges){
        if(budget<0||maxRanges<0)throw new IllegalArgumentException("Negative feature retention limit");
        this.budget=budget;this.maxRanges=maxRanges;
    }
    void begin(){epoch++;bytes=0;ranges=0;geometries.clear();streamExamples.clear();}

    FeatureGeometry.Part capture(Object ownerKey,Object streamKey,FeatureGeometry.Material material,ByteBuffer source,
            VertexFormat format,PrimitiveTopology topology,int first,int count,double dx,double dy,double dz,
            int x,int y,int z,int mask){
        var owner=owners.get(ownerKey);
        var stream=owner==null?null:owner.streams.get(streamKey);
        if(stream!=null&&stream.epoch!=epoch){stream.epoch=epoch;stream.next=0;}
        int index=stream==null?0:stream.next;
        boolean saturated=stream!=null&&stream.saturated==epoch;
        var range=stream!=null&&!saturated&&index<stream.ranges.size()?stream.ranges.get(index):new Range();
        var part=range.decode(material,source,format,topology,first,count,dx,dy,dz,x,y,z,mask,
                range.part==null?streamExamples.get(streamKey):null);
        var vertices=part.vertices();
        // Also reserve room for a private public-accessor view of each packed channel.
        long charge=vertices.bytes()+4L*(vertices.lightLength()+vertices.normalLength());
        if(saturated||ranges>=maxRanges||charge>budget-bytes){
            // End-of-frame trimming drops this and all later unused slots. The published arrays stay owned.
            if(stream!=null)stream.saturated=epoch;
            return part;
        }
        var shared=geometries.putIfAbsent(new GeometryKey(vertices),vertices);
        if(shared!=null&&shared!=vertices){
            part=new FeatureGeometry.Part(material,shared,mask,part.transform(),part.identity());
            range.part=part;
        }
        streamExamples.put(streamKey,part.vertices());
        if(owner==null){owner=new Owner();owners.put(ownerKey,owner);}
        if(stream==null){stream=new Stream();stream.epoch=epoch;owner.streams.put(streamKey,stream);}
        if(index==stream.ranges.size())stream.ranges.add(range);
        stream.next++;ranges++;bytes+=charge;
        return part;
    }

    void end(){
        geometries.clear();
        streamExamples.clear();
        for(var iterator=owners.values().iterator();iterator.hasNext();){
            var owner=iterator.next();
            for(var streams=owner.streams.values().iterator();streams.hasNext();){
                var stream=streams.next();
                if(stream.epoch!=epoch||stream.next==0){streams.remove();continue;}
                stream.ranges.subList(stream.next,stream.ranges.size()).clear();
            }
            if(owner.streams.isEmpty())iterator.remove();
        }
    }
    long retainedBytes(){return bytes;}
    int rangeCount(){return ranges;}
}
