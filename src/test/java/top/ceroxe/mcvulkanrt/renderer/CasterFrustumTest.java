package top.ceroxe.mcvulkanrt.renderer;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import static org.junit.jupiter.api.Assertions.*;

class CasterFrustumTest {
    private static CasterFrustum frustum(){return new CasterFrustum(CameraFrame.create(1,1000,1000,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,0));}
    @Test void opticalGateKeepsEyeSectionAndOffscreenCrossingSections(){
        var f=frustum();
        assertTrue(f.mayHitSection(-16,-16,-64));
        assertTrue(f.mayHitSection(32,0,-64));
        assertTrue(f.mayHitSection(0,0,0));
        assertFalse(f.mayHitSection(64,0,-32));
        assertFalse(f.mayHitSection(-16,-16,16));
    }
    @Test void cameraTurnChangesOpticalSectionEligibilityForTheSameWorldBounds(){
        var projection=new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true);
        var front=new CasterFrustum(CameraFrame.create(1,1000,1000,projection,new Matrix4f(),0,0,0));
        var back=new CasterFrustum(CameraFrame.create(2,1000,1000,projection,new Matrix4f().rotationY((float)Math.PI),0,0,0));
        assertTrue(front.mayHitSection(0,0,-64));assertFalse(back.mayHitSection(0,0,-64));
        assertTrue(front.mayHitSection(0,0,-64));
    }
}
