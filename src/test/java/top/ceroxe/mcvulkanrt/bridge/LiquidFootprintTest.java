package top.ceroxe.mcvulkanrt.bridge;

import java.util.Random;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;
import static org.junit.jupiter.api.Assertions.*;

class LiquidFootprintTest {
    @Test void conservativelyEnclosesProjectedVolumeAtObliqueAngles() {
        var screen = new LiquidFootprint.Screen();
        var box = new LiquidFootprint(-3,-1,-2,5,4,3);
        var random = new Random(227);
        for(int i=0;i<150;i++){
            var clip = new Matrix4d().perspective(1.2,1.7,.05,1024)
                    .translate(random.nextDouble(-25,25),random.nextDouble(-10,10),random.nextDouble(-50,.5))
                    .rotateY(random.nextDouble(6)).rotateX(random.nextDouble(2));
            screen.reset(1921,1081); screen.include(clip,box);
            var gpu = new Matrix4f(clip);
            for(int j=0;j<200;j++){
                var p = new Vector4f(random.nextFloat(-3,5),random.nextFloat(-1,4),random.nextFloat(-2,3),1).mul(gpu);
                if(p.w<=0)continue;
                int x=(int)Math.floor((p.x/p.w+1)*.5*1921), y=(int)Math.floor((p.y/p.w+1)*.5*1081);
                if(x<0||x>=1921||y<0||y>=1081)continue;
                assertTrue(screen.left<=x&&x<screen.right&&screen.bottom<=y&&y<screen.top);
            }
        }
        screen.reset(57,33); screen.include(new Matrix4d().translation(30,0,0),box); assertTrue(screen.isEmpty());
        screen.include(new Matrix4d().perspective(1.1,1,.1,32),box); assertTrue(screen.isFull());
    }

    @Test void twoKindsOfFaceInOneMeshKeepTheNearestSurfacePass() {
        var refractive = new LiquidOptics.Profile(new Medium(new Rgb(.1f,.2f,.3f),1.3f),false);
        LiquidBoundaryCapture.begin(); face(LiquidOptics.LAVA);
        var lava=LiquidBoundaryCapture.finish(); assertTrue(lava.hasEmissive()); assertFalse(lava.hasRefractive());
        LiquidBoundaryCapture.begin(); face(LiquidOptics.LAVA); face(refractive);
        var mixed=LiquidBoundaryCapture.finish(); assertTrue(mixed.hasEmissive()); assertTrue(mixed.hasRefractive());
        LiquidBoundaryCapture.begin(); face(refractive);
        var custom=LiquidBoundaryCapture.finish(); assertFalse(custom.hasEmissive()); assertTrue(custom.hasRefractive());
        assertEquals(1.001f,custom.footprint().maxY());
        assertSame(LiquidMesh.EMPTY,LiquidBoundaryCapture.finish());
    }

    private static void face(LiquidOptics.Profile p) {
        LiquidBoundaryCapture.face(p,0,0,0,.001f, 0,1,0,0,0, 0,1,1,0,1, 1,1,1,1,1, 1,1,0,1,0, -1,0);
    }
}
