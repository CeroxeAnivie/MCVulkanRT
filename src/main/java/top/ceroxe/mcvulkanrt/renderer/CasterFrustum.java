package top.ceroxe.mcvulkanrt.renderer;

import org.joml.Matrix4d;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;

/** Conservative side-plane broad phase for primary optical section rays. */
public final class CasterFrustum {
    private final double[][] planes=new double[4][4];
    private boolean sidePlanesValid=true;
    public CasterFrustum(CameraFrame camera){
        double[] view=camera.cameraToWorld(),projection=camera.projection();
        Matrix4d v=new Matrix4d(),p=new Matrix4d();
        for(int row=0;row<4;row++)for(int col=0;col<4;col++){v.set(col,row,view[row*4+col]);p.set(col,row,projection[row*4+col]);}
        p.mul(v.invert());
        for(int col=0;col<4;col++){
            planes[0][col]=p.get(col,3)+p.get(col,0);planes[1][col]=p.get(col,3)-p.get(col,0);
            planes[2][col]=p.get(col,3)+p.get(col,1);planes[3][col]=p.get(col,3)-p.get(col,1);
        }
        for(int i=0;i<planes.length;i++){
            var plane=planes[i];double length=Math.sqrt(plane[0]*plane[0]+plane[1]*plane[1]+plane[2]*plane[2]);
            boolean usable=Double.isFinite(length)&&length>=1e-20;
            if(usable)for(int a=0;a<4;a++){plane[a]/=length;usable&=Double.isFinite(plane[a]);}
            sidePlanesValid&=usable;
        }
    }
    /** The optical primary ray begins at the eye, not at the raster near plane. */
    boolean mayHitSection(int x,int y,int z){
        return mayHitSection(x,y,z,0);
    }
    public boolean mayHitSection(int x,int y,int z,double padding){
        if(!sidePlanesValid)return true;
        for(int i=0;i<4;i++){
            var p=planes[i];
            double support=p[3]+p[0]*(x+(p[0]>=0?16.0:0))+p[1]*(y+(p[1]>=0?16.0:0))+p[2]*(z+(p[2]>=0?16.0:0));
            if(support<-.001-padding*(Math.abs(p[0])+Math.abs(p[1])+Math.abs(p[2])))return false;
        }
        return true;
    }
}
