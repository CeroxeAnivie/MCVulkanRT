package top.ceroxe.mcvulkanrt.renderer;

import java.util.Random;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import static org.junit.jupiter.api.Assertions.*;

class CasterFrustumTest {
    private static final ShadowCasterVolume.Direction OFF=new ShadowCasterVolume.Direction(0,0,0,false);
    private static CasterFrustum frustum(){return new CasterFrustum(CameraFrame.create(1,1000,1000,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,0));}
    private static double[] box(double x,double y,double z){return new double[]{x-.1,y-.1,z-.1,x+.1,y+.1,z+.1};}
    @Test void opticalGateKeepsEyeSectionAndOffscreenCrossingSections(){
        var f=frustum();
        assertTrue(f.mayHitSection(-16,-16,-64));
        assertTrue(f.mayHitSection(32,0,-64));
        assertTrue(f.mayHitSection(0,0,0));
        assertFalse(f.mayHitSection(64,0,-32));
        assertFalse(f.mayHitSection(-16,-16,16));
    }
    @Test void rejectsUnrelatedCastersButNotVisibleOrUnknownGeometry(){
        var f=frustum();assertTrue(f.mayCast(box(0,0,-50),OFF,OFF));assertFalse(f.mayCast(box(0,0,50),OFF,OFF));
        assertFalse(f.mayCast(box(500,0,-5),new ShadowCasterVolume.Direction(0,1,0,true),OFF));
        assertTrue(f.mayCast(new double[]{Double.NaN,0,0,1,1,1},OFF,OFF));
    }
    @Test void cameraTurnChangesOnlyCasterEligibilityForTheSameWorldBounds(){
        var projection=new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true);
        var front=new CasterFrustum(CameraFrame.create(1,1000,1000,projection,new Matrix4f(),0,0,0));
        var back=new CasterFrustum(CameraFrame.create(2,1000,1000,projection,new Matrix4f().rotationY((float)Math.PI),0,0,0));
        var bounds=box(0,0,-50);var unchanged=bounds.clone();
        assertTrue(front.mayCast(bounds,OFF,OFF));assertFalse(back.mayCast(bounds,OFF,OFF));
        assertTrue(front.mayCast(bounds,OFF,OFF));assertArrayEquals(unchanged,bounds);
    }
    @Test void everyRandomCasterOnAVisibleReceiversLightRaySurvives(){
        var f=frustum();var random=new Random(20261108);
        for(int i=0;i<20000;i++){double z=-1-random.nextDouble()*500,x=(random.nextDouble()-.5)*-z*.5,y=(random.nextDouble()-.5)*-z*.5;
            double dx=random.nextDouble()*2-1,dy=random.nextDouble()*2-1,dz=random.nextDouble()*2-1,t=random.nextDouble()*1000;
            assertTrue(f.mayCast(box(x+t*dx,y+t*dy,z+t*dz),new ShadowCasterVolume.Direction(dx,dy,dz,true),OFF),"A real current-frame receiver/light path cannot be culled");
        }
    }
    @Test void localLightReachIsConservativeInEveryDirection(){
        var f=frustum();var random=new Random(26);
        for(int i=0;i<10000;i++){double z=-1-random.nextDouble()*500,x=(random.nextDouble()-.5)*-z*.5,y=(random.nextDouble()-.5)*-z*.5;
            assertTrue(f.mayCast(box(x+(random.nextDouble()*2-1)*15,y+(random.nextDouble()*2-1)*15,z+(random.nextDouble()*2-1)*15),OFF,OFF));
        }
    }
}
