package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EmittingPoolTest {
    @Test void usesAnExposedFaceEvenIfTheCentroidIsInAShaft() {
        var pool=new EmittingPool();
        for(int z=0;z<3;z++)for(int x=0;x<3;x++)if(x!=1 || z!=1)pool.add(x,z);
        pool.finishLayer(6);
        assertEquals(8,pool.area);
        assertEquals(6,pool.y);
        assertFalse(pool.x==1 && pool.z==1);
        pool.add(13,7);pool.finishLayer(10);
        assertEquals(6,pool.y);
        pool.reset();pool.add(13,7);pool.finishLayer(10);
        assertEquals(0,pool.area);
    }
    @Test void fullSectionKeepsItsAreaAndChoosesACentralFace() {
        var pool=new EmittingPool();
        for(int z=0;z<16;z++)for(int x=0;x<16;x++)pool.add(x,z);
        pool.finishLayer(0);
        assertEquals(256,pool.area);
        assertTrue(pool.x>=7 && pool.x<=8 && pool.z>=7 && pool.z<=8);
    }
}
