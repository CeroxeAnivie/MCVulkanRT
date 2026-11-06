import java.lang.management.ManagementFactory;
import java.util.Arrays;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;

/** CPU-only comparison of the previous capture loop and the production capture helper. */
class NormalCaptureAllocation {
    static IntArrayList capture(int count,boolean previous) {
        var normals=new IntArrayList();
        for(int vertex=0;vertex<count;vertex++) {
            if(previous) {
                if(normals.size()<=vertex)normals.size(vertex+1);
                normals.set(vertex,TerrainVertexFrames.capture(0,0,1));
            } else TerrainVertexFrames.capture(normals,vertex,0,0,1);
        }
        return normals;
    }
    public static void main(String[] args) {
        var memory=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        if(!memory.isThreadAllocatedMemoryEnabled())memory.setThreadAllocatedMemoryEnabled(true);
        capture(1024,true);capture(1024,false);
        long thread=Thread.currentThread().threadId(),before=memory.getThreadAllocatedBytes(thread);
        var previous=capture(8192,true);
        long oldBytes=memory.getThreadAllocatedBytes(thread)-before;
        before=memory.getThreadAllocatedBytes(thread);
        var current=capture(8192,false);
        long newBytes=memory.getThreadAllocatedBytes(thread)-before;
        if(!Arrays.equals(previous.toIntArray(),current.toIntArray()))throw new AssertionError("Normal capture changed");
        System.out.printf("{\"vertices\":8192,\"previousAllocatedBytes\":%d,\"currentAllocatedBytes\":%d,\"sameOutput\":true}%n",oldBytes,newBytes);
    }
}
