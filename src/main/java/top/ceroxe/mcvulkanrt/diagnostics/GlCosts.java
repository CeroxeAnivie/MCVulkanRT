package top.ceroxe.mcvulkanrt.diagnostics;

import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL15;
import java.util.ArrayDeque;

/** Nonblocking timestamp ring. Exhaustion drops evidence, never waits for GPU work. */
public final class GlCosts {
    private static final int CAPACITY=128;
    private static final Span NOOP=new Span();
    private static final ArrayDeque<Span> free=new ArrayDeque<>(),pending=new ArrayDeque<>();
    private static boolean initialized;
    private static boolean unavailable;
    private static long dropped;
    private GlCosts() {}
    public static Span begin(int stage) {
        if(!RenderCosts.sampled()||unavailable) return NOOP;
        if(!initialized) {
            try {if(!org.lwjgl.opengl.GL.getCapabilities().OpenGL33) {unavailable=true;return NOOP;}}
            catch(IllegalStateException noGlContext) {unavailable=true;return NOOP;}
            for(int i=0;i<CAPACITY;i++) {var span=new Span();span.start=GL15.glGenQueries();span.end=GL15.glGenQueries();free.add(span);}
            initialized=true;
        }
        poll();
        var span=free.pollFirst();
        if(span==null) {dropped++;return NOOP;}
        span.stage=stage;span.frame=RenderCosts.frameNumber();GL33.glQueryCounter(span.start,GL33.GL_TIMESTAMP);return span;
    }
    public static void poll() {
        if(!initialized || !RenderCosts.enabled()) return;
        // A bounded poll, including when the producer/GPU is behind.
        for(int i=0;i<16&&!pending.isEmpty();i++) {
            var span=pending.getFirst();
            if(GL15.glGetQueryObjecti(span.end,GL15.GL_QUERY_RESULT_AVAILABLE)==0) break;
            long end=GL33.glGetQueryObjectui64(span.end,GL15.GL_QUERY_RESULT);
            long start=GL33.glGetQueryObjectui64(span.start,GL15.GL_QUERY_RESULT);
            RenderCosts.gpu(span.frame,span.stage,Math.max(0,end-start));pending.removeFirst();free.addLast(span);
        }
    }
    public static long dropped() {return dropped;}
    public static void close() {
        if(!initialized) return;
        for(var s:free) {GL15.glDeleteQueries(s.start);GL15.glDeleteQueries(s.end);}
        for(var s:pending) {GL15.glDeleteQueries(s.start);GL15.glDeleteQueries(s.end);}
        free.clear();pending.clear();initialized=false;
    }
    public static final class Span implements AutoCloseable {
        private int start,end,stage;
        private long frame;
        private Span() {}
        @Override public void close() {if(start!=0) {GL33.glQueryCounter(end,GL33.GL_TIMESTAMP);pending.addLast(this);}}
    }
}
