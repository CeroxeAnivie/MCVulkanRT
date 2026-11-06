package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainVertexFramesTest {
    @Test void capturedNormalsKeepMissingSlotsAndAllowChainedOverwrite() {
        var captured=new it.unimi.dsi.fastutil.ints.IntArrayList();
        TerrainVertexFrames.capture(captured,2,0,0,1);
        TerrainVertexFrames.capture(captured,0,0,1,0);
        assertArrayEquals(new int[]{TerrainVertexFrames.capture(0,1,0),0,TerrainVertexFrames.capture(0,0,1)},captured.toIntArray());
    }
    @Test void vertexByVertexCaptureHasLinearAllocation() {
        var memory=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
        assertTrue(memory.isThreadAllocatedMemorySupported());
        if(!memory.isThreadAllocatedMemoryEnabled())memory.setThreadAllocatedMemoryEnabled(true);
        var warmup=new it.unimi.dsi.fastutil.ints.IntArrayList();
        for(int vertex=0;vertex<1024;vertex++)TerrainVertexFrames.capture(warmup,vertex,0,0,1);
        var captured=new it.unimi.dsi.fastutil.ints.IntArrayList();
        long thread=Thread.currentThread().threadId(),before=memory.getThreadAllocatedBytes(thread);
        for(int vertex=0;vertex<8192;vertex++)TerrainVertexFrames.capture(captured,vertex,0,0,1);
        long allocated=memory.getThreadAllocatedBytes(thread)-before;
        assertEquals(8192,captured.size());
        assertTrue(allocated<8192*32L,"Normal capture allocated "+allocated+" bytes for 8192 vertices");
        System.out.println("MC_NORMAL_CAPTURE_ALLOCATION: vertices=8192, allocatedBytes="+allocated);
    }
    private static final int[] INDICES={0,1,2,2,3,0};
    private static ByteBuffer quad(float lastZ,boolean mirror) {
        var data=ByteBuffer.allocate(112).order(ByteOrder.LITTLE_ENDIAN);
        float[] xy={0,0,1,0,1,1,0,1};
        for(int v=0;v<4;v++) {
            int p=v*28;
            data.putFloat(p,xy[v*2]).putFloat(p+4,xy[v*2+1]).putFloat(p+8,v==3?lastZ:0);
            data.putInt(p+12,0xff000000|v).putFloat(p+16,(mirror?-1:1)*xy[v*2]).putFloat(p+20,xy[v*2+1]);
            data.putShort(p+24,(short)(v*16)).putShort(p+26,(short)240);
        }
        return data;
    }
    private static TerrainVertexFrames frames(ByteBuffer data,int[] normals) {
        return TerrainVertexFrames.prepare(data,4,6,i->INDICES[i],normals);
    }
    private static void valid(TerrainVertexFrames f) {
        for(int v=0;v<f.vertexCount();v++) {
            float nn=0,tt=0,nt=0;
            for(int a=0;a<3;a++) {
                float n=f.normal(v,a),t=f.tangent(v,a);
                assertTrue(Float.isFinite(n)&&Float.isFinite(t));nn+=n*n;tt+=t*t;nt+=n*t;
            }
            assertEquals(1,nn,.02);assertEquals(1,tt,.02);assertEquals(0,nt,.02);
            assertEquals(1,Math.abs(f.tangent(v,3)));
        }
    }
    @Test void planarFallbackKeepsFourVerticesAndUvTangent() {
        var f=frames(quad(0,false),null);
        assertEquals(4,f.vertexCount());assertEquals(0,f.borrowedNormals());
        for(int i=0;i<6;i++)assertEquals(INDICES[i],f.index(i));
        for(int v=0;v<4;v++){assertEquals(1,f.normal(v,2));assertEquals(1,f.tangent(v,0));assertEquals(1,f.tangent(v,3));}
        valid(f);
    }
    @Test void nonPlanarFallbackSplitsOnlyConflictingCornersAndRetainsSourceAttributes() {
        var data=quad(1,false);var f=frames(data,null);
        assertEquals(6,f.vertexCount());assertEquals(2,f.sourceVertex(f.index(3)));assertEquals(0,f.sourceVertex(f.index(5)));
        for(int t=0;t<6;t++)assertEquals(INDICES[t],f.sourceVertex(f.index(t)));
        assertEquals(1,f.normal(f.index(0),2));assertTrue(f.normal(f.index(3),2)<.9f);
        for(int v=4;v<6;v++){
            int source=f.sourceVertex(v);
            assertEquals(0xff000000|source,data.getInt(source*28+12));
            assertEquals(source*16,data.getShort(source*28+24));
        }
        valid(f);
    }
    @Test void capturedSmoothNormalsPreserveAuthorIntentAndParticipateInDeduplication() {
        int n=TerrainVertexFrames.capture(0,0,1);int[] smooth={n,n,n,n};
        var f=frames(quad(1,false),smooth);
        assertEquals(4,f.vertexCount());assertEquals(4,f.borrowedNormals());valid(f);
        assertTrue(f.sameNormals(frames(quad(1,false),smooth)));
        smooth[0]=TerrainVertexFrames.capture(0,1,0);
        assertFalse(f.sameNormals(frames(quad(1,false),smooth)));
        assertFalse(f.sameNormals(frames(quad(1,false),null)));
    }
    @Test void mirroredUvsKeepHandednessAndDegenerateUvsRemainFinite() {
        var mirrored=frames(quad(0,true),null);valid(mirrored);
        for(int v=0;v<4;v++){assertEquals(-1,mirrored.tangent(v,0));assertEquals(-1,mirrored.tangent(v,3));}
        var data=quad(0,false);
        for(int v=0;v<4;v++){data.putFloat(v*28+16,0);data.putFloat(v*28+20,0);}
        valid(frames(data,null));
        for(int v=0;v<4;v++)for(int axis=0;axis<3;axis++)data.putFloat(v*28+axis*4,0);
        valid(frames(data,null));
        assertEquals(0,TerrainVertexFrames.capture(Float.NaN,0,1));
        assertEquals(0,TerrainVertexFrames.capture(0,0,0));
        assertEquals(TerrainVertexFrames.capture(.6f,.8f,0),TerrainVertexFrames.capture(3,4,0));
    }
}
