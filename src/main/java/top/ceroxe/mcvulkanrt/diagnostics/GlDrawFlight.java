package top.ceroxe.mcvulkanrt.diagnostics;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.opengl.GlRenderPipeline;

/** Single render-thread producer. Observer copies only a stable active draw; no GL queries. */
public final class GlDrawFlight {
    private static volatile long stamp,entered;
    private static Object pipeline,topology;
    private static int program,baseVertex,firstIndex,count,instances,firstInstance,indexBytes,indexHandle;
    private static long indexSize;
    private static final long[] vertices=new long[16*4];
    private GlDrawFlight() {}
    public static void begin(GlRenderPipeline p,GpuBuffer index,GpuBufferSlice[] buffers,IndexType type,
            int base,int first,int draws,int copies,int firstCopy) {
        ++stamp;
        pipeline=p.info().getLocation();topology=p.info().getPrimitiveTopology();program=p.program().getProgramId();
        baseVertex=base;firstIndex=first;count=draws;instances=copies;firstInstance=firstCopy;
        indexBytes=type==null?0:type.bytes;indexHandle=index instanceof GlBuffer g?g.handle():0;indexSize=index==null?0:index.size();
        for(int i=0;i<16;i++) {
            var b=buffers[i];int o=i*4;
            vertices[o]=b!=null&&b.buffer() instanceof GlBuffer g?g.handle():0;
            vertices[o+1]=b==null?0:b.offset();vertices[o+2]=b==null?0:b.length();vertices[o+3]=b==null?0:b.buffer().size();
        }
        entered=System.nanoTime();++stamp;
    }
    public static void end(){entered=0;}
    static String snapshot() {
        long before=stamp,start=entered;if(start==0||(before&1)!=0)return "no stable active direct GL draw";
        var s=new StringBuilder().append("pipeline=").append(pipeline).append(", topology=").append(topology)
                .append(", program=").append(program).append(", baseVertex=").append(baseVertex)
                .append(", firstIndex=").append(firstIndex).append(", count=").append(count)
                .append(", instances=").append(instances).append(", firstInstance=").append(firstInstance)
                .append(", indexBytes=").append(indexBytes).append(", indexByteOffset=").append((long)firstIndex*indexBytes)
                .append(", indexHandle=").append(indexHandle).append(", indexSize=").append(indexSize);
        for(int i=0;i<16;i++)if(vertices[i*4]!=0)s.append("; v").append(i).append(" handle/offset/length/size=")
                .append(vertices[i*4]).append('/').append(vertices[i*4+1]).append('/').append(vertices[i*4+2]).append('/').append(vertices[i*4+3]);
        return before==stamp&&start==entered?s.toString():"draw changed during observation";
    }
}
