package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.entity.state.EntityRenderState;

/** The exact renderer invocation whose ground-shadow submit has no consumer. */
public final class ShadowOnlyExtraction {
    private static final ThreadLocal<Object> renderer=new ThreadLocal<>();
    private ShadowOnlyExtraction() {}
    public static Scope open(Object value){
        Object previous=renderer.get();
        if(value==null)renderer.remove();else renderer.set(value);
        return new Scope(previous);
    }
    public static boolean activeFor(Object value){return value!=null&&renderer.get()==value;}
    public static boolean clearGroundShadowIfActive(Object value,EntityRenderState state){
        if(!activeFor(value))return false;
        // Match vanilla's per-extraction cleanup, including a reused native state.
        state.shadowPieces.clear();
        state.shadowRadius=0;
        return true;
    }
    public static final class Scope implements AutoCloseable {
        private final Object previous;
        private boolean closed;
        private Scope(Object previous){this.previous=previous;}
        @Override public void close(){
            if(closed)return;closed=true;
            if(previous==null)renderer.remove();else renderer.set(previous);
        }
    }
}
