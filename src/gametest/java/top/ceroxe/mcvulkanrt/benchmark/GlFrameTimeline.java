package top.ceroxe.mcvulkanrt.benchmark;

import java.util.Arrays;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import static org.lwjgl.opengl.GL33C.*;

/** Render-thread-only GPU and host clocks. Published records retain the original RT sequence. */
public final class GlFrameTimeline {
    public enum Point { START, BEFORE_READY, AFTER_READY, AFTER_COPY, AFTER_DRAW, BEFORE_SUBMIT, AFTER_SUBMIT, END }
    private static final boolean ENABLED=ComponentTiming.ENABLED&&Boolean.getBoolean("mcvulkanrt.glFrameTimeline");
    private static final Point[] POINTS=Point.values();
    private static final Slot[] pending=new Slot[8];
    private static Slot current;
    private static int cursor;

    @Name("mcvulkanrt.GlFrameTimeline") @StackTrace(false)
    static final class Sample extends Event {
        long sequence, gpuStart, gpuBeforeReady, gpuAfterReady, gpuAfterCopy, gpuAfterDraw, gpuBeforeSubmit, gpuAfterSubmit, gpuEnd;
        long cpuStart, cpuBeforeReady, cpuAfterReady, cpuAfterCopy, cpuAfterDraw, cpuBeforeSubmit, cpuAfterSubmit, cpuEnd;
    }
    private static final class Slot {
        final int[] queries=new int[POINTS.length];
        final long[] cpu=new long[POINTS.length],gpu=new long[POINTS.length];
        long sequence;
        boolean issued;
        Slot(){glGenQueries(queries);}
        void reset(){Arrays.fill(cpu,0);sequence=0;}
        boolean collect(){
            if(!issued)return true;
            if(glGetQueryObjecti(queries[Point.END.ordinal()],GL_QUERY_RESULT_AVAILABLE)==0)return false;
            for(int i=0;i<queries.length;i++)gpu[i]=cpu[i]==0?0:glGetQueryObjectui64(queries[i],GL_QUERY_RESULT);
            var sample=new Sample();sample.sequence=sequence;
            sample.gpuStart=gpu[0];sample.gpuBeforeReady=gpu[1];sample.gpuAfterReady=gpu[2];sample.gpuAfterCopy=gpu[3];
            sample.gpuAfterDraw=gpu[4];sample.gpuBeforeSubmit=gpu[5];sample.gpuAfterSubmit=gpu[6];sample.gpuEnd=gpu[7];
            sample.cpuStart=cpu[0];sample.cpuBeforeReady=cpu[1];sample.cpuAfterReady=cpu[2];sample.cpuAfterCopy=cpu[3];
            sample.cpuAfterDraw=cpu[4];sample.cpuBeforeSubmit=cpu[5];sample.cpuAfterSubmit=cpu[6];sample.cpuEnd=cpu[7];
            sample.commit();issued=false;return true;
        }
    }
    private GlFrameTimeline(){}
    public static void begin(){
        if(!ENABLED)return;
        current=null;
        if(!ComponentTiming.windowActive()){
            for(var slot:pending)if(slot!=null&&slot.issued)slot.collect();
            return;
        }
        int index=cursor++&(pending.length-1);
        Slot slot=pending[index];
        if(slot==null)pending[index]=slot=new Slot();
        if(!slot.collect())return;
        slot.reset();current=slot;mark(Point.START);
    }
    public static boolean active(){return current!=null;}
    public static void sequence(long sequence){if(current!=null)current.sequence=sequence;}
    public static void mark(Point point){
        if(current==null)return;
        int i=point.ordinal();
        if(current.cpu[i]!=0)return;
        current.cpu[i]=System.nanoTime();glQueryCounter(current.queries[i],GL_TIMESTAMP);
    }
    public static void end(){
        if(current==null)return;
        mark(Point.END);current.issued=true;current=null;
    }
    public static void close(){
        if(!ENABLED)return;
        current=null;
        for(int i=0;i<pending.length;i++)if(pending[i]!=null){glDeleteQueries(pending[i].queries);pending[i]=null;}
    }
}
