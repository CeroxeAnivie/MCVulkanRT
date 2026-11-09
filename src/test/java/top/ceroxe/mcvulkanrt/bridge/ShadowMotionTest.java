package top.ceroxe.mcvulkanrt.bridge;

import org.joml.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShadowMotionTest {
    private static Matrix4d matrix(double[] rows) {
        var m=new Matrix4d();for(int r=0;r<4;r++)for(int c=0;c<4;c++)m.set(c,r,rows[r*4+c]);return m;
    }
    private static CameraFrame camera(long seq,double x,double y,double z,float yaw,float pitch,float fov) {
        var p=new Matrix4f().setPerspective(fov,1.6f,.05f,4096f,true);
        for(int c=0;c<4;c++)p.set(c,2,p.get(c,3)-p.get(c,2));
        return CameraFrame.create(seq,2560,1600,p,new Matrix4f().rotateX(pitch).rotateY(yaw),x,y,z);
    }
    @Test void riseFallTurnAndFovUseTheExactLastDeliveredCameraEvenAtWorldLimit() {
        for(double origin:new double[]{0,30_000_000})for(float turn:new float[]{0,.02f,-.05f})for(double dy:new double[]{-.5,0,.5,8}) {
            var old=camera(1,origin,96,origin,.15f,.8f,1.2f);
            var now=camera(2,origin+.1,96+dy,origin+.2,.15f+turn,.8f+turn,1.2f+turn);
            var transform=ShadowMotion.previousFromCurrent(now,old);
            var uploaded=new Matrix4d(transform);
            for(int c=0;c<4;c++)for(int r=0;r<4;r++)uploaded.set(c,r,(float)uploaded.get(c,r));
            for(double z:new double[]{-8,-40,-120}) {
                var world=matrix(now.cameraToWorld()).transform(new Vector4d(1.25,-.75,z,1));
                var current=matrix(now.projection()).mul(matrix(now.cameraToWorld()).invert()).transform(new Vector4d(world));current.div(current.w);
                var expected=matrix(old.projection()).mul(matrix(old.cameraToWorld()).invert()).transform(new Vector4d(world));expected.div(expected.w);
                current.z=1-current.z;
                var result=uploaded.transform(new Vector4d(current));result.div(result.w);
                assertEquals(expected.x,result.x,3e-6);assertEquals(expected.y,result.y,3e-6);
                // Keep native reverse depth throughout the uploaded transform.
                assertEquals(1-expected.z,result.z,3e-6);
            }
        }
    }
}
