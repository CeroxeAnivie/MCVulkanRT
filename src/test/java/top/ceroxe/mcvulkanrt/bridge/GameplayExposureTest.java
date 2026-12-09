package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GameplayExposureTest {
    @Test void moonlitExteriorsNeverUseTheDarkInteriorGain(){
        assertEquals(3.65f,CameraExposure.printGain(0,0),.001f);
        assertEquals(1.47f,CameraExposure.printGain(1,0),.001f);
        assertEquals(1.09f,CameraExposure.printGain(1,1),.001f);
        float prev=CameraExposure.printGain(0,0);
        for(int i=1;i<=100;i++){
            float next=CameraExposure.printGain(i/100f,0);
            assertTrue(next<=prev && prev-next<.04f);prev=next;
        }
    }
}
