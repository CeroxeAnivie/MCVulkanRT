package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Matrix4d;

/** Project current native reverse-depth clip coordinates into the last delivered camera. */
final class ShadowMotion {
    private ShadowMotion() {}
    static Matrix4d previousFromCurrent(CameraFrame current,CameraFrame previous) {
        // Compose in double precision before conversion to the 80-byte GL uniform.
        // In particular, cancel large world translations before storing floats.
        var oldCamera=matrix(previous.cameraToWorld());
        var newCamera=matrix(current.cameraToWorld());
        double dx=newCamera.m30()-oldCamera.m30(),dy=newCamera.m31()-oldCamera.m31(),dz=newCamera.m32()-oldCamera.m32();
        oldCamera.setTranslation(0,0,0);
        newCamera.setTranslation(dx,dy,dz);
        var relative=oldCamera.invert().mul(newCamera);
        var reverse=new Matrix4d().m22(-1).m32(1);
        return new Matrix4d(reverse).mul(matrix(previous.projection())).mul(relative)
            .mul(new Matrix4d(reverse).mul(matrix(current.projection())).invert());
    }
    private static Matrix4d matrix(double[] rows) {
        var m=new Matrix4d();
        for(int r=0;r<4;r++)for(int c=0;c<4;c++)m.set(c,r,rows[r*4+c]);
        return m;
    }
}
