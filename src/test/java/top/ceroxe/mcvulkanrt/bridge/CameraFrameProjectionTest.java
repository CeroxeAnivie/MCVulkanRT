package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.ExactProjectionState;
import static org.junit.jupiter.api.Assertions.*;

class CameraFrameProjectionTest {
    @Test void walkingHurtAndScreenEffectsPreserveOriginalMinecraftRays() {
        Matrix4f view=new Matrix4f().rotationXYZ(.2f,.3f,.1f);
        Matrix4d world=new Matrix4d().translation(1024,76,-2048).mul(new Matrix4d(view).invert());
        int rays=0,oldShapeRejections=0;
        double maximumDirectionError=0,maximumOriginError=0;
        for(int variant=0;variant<4;variant++)for(int phase=0;phase<16;phase++) {
            Matrix4f projection=new Matrix4f().setPerspective((float)Math.toRadians(65),1.6f,1000,.05f,true);
            float angle=phase*(float)Math.PI/8,bob=.1f;
            if(variant==1||variant==3) {
                projection.translate((float)Math.sin(angle)*bob*.5f,-Math.abs((float)Math.cos(angle)*bob),0)
                        .rotateZ((float)Math.sin(angle)*bob*3*(float)Math.PI/180)
                        .rotateX(Math.abs((float)Math.cos(angle-.2f)*bob)*5*(float)Math.PI/180);
            }
            if(variant==2||variant==3)projection.rotateY(-.7f).rotateZ(-.2f*(float)Math.sin(angle)).rotateY(.7f);
            if(variant==3)projection.rotate(.3f,0,.70710677f,.70710677f).scale(1.3f,1,1).rotate(-.3f,0,.70710677f,.70710677f);
            Matrix4d inverse=new Matrix4d(projection).invert();
            Vector4d originalEye=inverse.transform(new Vector4d(0,0,1,0));originalEye.div(originalEye.w);
            Vector3d expectedOrigin=world.transformPosition(new Vector3d(originalEye.x,originalEye.y,originalEye.z));
            var camera=CameraFrame.create(phase,1280,800,projection,view,1024,76,-2048);
            double[] p=camera.projection();
            if(p[12]!=0||p[13]!=0||p[15]!=0)oldShapeRejections++;
            var exact=ExactProjectionState.builder(1280,800)
                    .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(p).build();
            double[] originalInverse=camera.nativeInverseProjection();
            for(int row=0;row<4;row++)for(int col=0;col<4;col++)assertEquals(inverse.get(col,row),originalInverse[row*4+col],0,"Native depth inverse must remain untouched");
            for(double y:new double[]{0,399.5,799})for(double x:new double[]{0,639.5,1279}) {
                double nx=(x+.5)/1280*2-1,ny=1-(y+.5)/800*2;
                Vector4d n=inverse.transform(new Vector4d(nx,ny,1,1));n.div(n.w);
                Vector4d f=inverse.transform(new Vector4d(nx,ny,.0001,1));f.div(f.w);
                Vector3d expectedDirection=world.transformDirection(new Vector3d(f.x-n.x,f.y-n.y,f.z-n.z)).normalize();
                var ray=exact.rayForPixel(x,y);
                double originError=new Vector3d(ray.originX(),ray.originY(),ray.originZ()).distance(expectedOrigin);
                double directionError=new Vector3d(ray.directionX(),ray.directionY(),ray.directionZ()).distance(expectedDirection);
                assertTrue(originError<2e-10,"Projection center changed: "+originError);
                assertTrue(directionError<2e-10,"Projection ray changed: "+directionError);
                maximumOriginError=Math.max(maximumOriginError,originError);
                maximumDirectionError=Math.max(maximumDirectionError,directionError);rays++;
            }
        }
        assertTrue(oldShapeRejections>=40,"The regression must include projections rejected by the old shape check");
        System.out.println("CAMERA_FRAME_PROJECTION PASS rays="+rays+" poses=64 oldShapeRejections="+oldShapeRejections
                +" maximumDirectionError="+maximumDirectionError+" maximumOriginError="+maximumOriginError);
    }

    public static void main(String[] arguments){new CameraFrameProjectionTest().walkingHurtAndScreenEffectsPreserveOriginalMinecraftRays();}
}
