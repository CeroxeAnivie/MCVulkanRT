package top.ceroxe.mcvulkanrt.renderer;

import org.joml.Matrix4d;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.ShadowCasterVolume;

/** Necessary plane tests for the whole swept caster AABB, never a view-only entity test. */
public final class CasterFrustum {
    private final double[][] planes=new double[6][4];
    private boolean valid=true;
    private boolean sidePlanesValid=true;
    public CasterFrustum(CameraFrame camera){
        double[] view=camera.cameraToWorld(),projection=camera.projection();
        Matrix4d v=new Matrix4d(),p=new Matrix4d();
        for(int row=0;row<4;row++)for(int col=0;col<4;col++){v.set(col,row,view[row*4+col]);p.set(col,row,projection[row*4+col]);}
        p.mul(v.invert());
        for(int col=0;col<4;col++){
            planes[0][col]=p.get(col,3)+p.get(col,0);planes[1][col]=p.get(col,3)-p.get(col,0);
            planes[2][col]=p.get(col,3)+p.get(col,1);planes[3][col]=p.get(col,3)-p.get(col,1);
            planes[4][col]=p.get(col,2);planes[5][col]=p.get(col,3)-p.get(col,2);
        }
        for(int i=0;i<planes.length;i++){
            var plane=planes[i];double length=Math.sqrt(plane[0]*plane[0]+plane[1]*plane[1]+plane[2]*plane[2]);
            boolean usable=Double.isFinite(length)&&length>=1e-20;
            if(usable)for(int a=0;a<4;a++){plane[a]/=length;usable&=Double.isFinite(plane[a]);}
            valid&=usable;
            if(i<4)sidePlanesValid&=usable;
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
    public boolean mayCast(double[] box,ShadowCasterVolume.Direction sun,ShadowCasterVolume.Direction moon){
        if(!valid)return true;for(int i=0;i<6;i++)if(!Double.isFinite(box[i]))return true;
        return intersects(box,ShadowCasterVolume.LOCAL_REACH,null)||sun.active()&&intersects(box,.004,sun)||moon.active()&&intersects(box,.004,moon);
    }
    /** A BOX source reaches the Minkowski sum of its box and an L1 ball.
     * Cull only that complete support, never the emitter itself. */
    public boolean reachesView(top.ceroxe.rt.renderer.api.SparseLightSource source){
        if(!valid)return true;
        for(var p:planes){
            double x=Math.abs(p[0]),y=Math.abs(p[1]),z=Math.abs(p[2]);
            double d=p[3]+p[0]*source.x()+p[1]*source.y()+p[2]*source.z();
            if(d+x*source.halfX()+y*source.halfY()+z*source.halfZ()+Math.max(x,Math.max(y,z))*source.range()<-.1)return false;
        }
        return true;
    }
    private boolean intersects(double[] box,double padding,ShadowCasterVolume.Direction towardsLight){
        double near=0,far=Double.POSITIVE_INFINITY;
        if(towardsLight!=null&&(!Double.isFinite(towardsLight.x())||!Double.isFinite(towardsLight.y())||!Double.isFinite(towardsLight.z())||towardsLight.x()*towardsLight.x()+towardsLight.y()*towardsLight.y()+towardsLight.z()*towardsLight.z()==0))return true;
        for(var p:planes){
            double support=p[3];for(int a=0;a<3;a++)support+=p[a]*box[p[a]>=0?a+3:a]+Math.abs(p[a])*padding;
            // A visible receiver lies in caster - t*towardsLight, t>=0. All six planes must admit the SAME t.
            double speed=towardsLight==null?0:-(p[0]*towardsLight.x()+p[1]*towardsLight.y()+p[2]*towardsLight.z());
            if(speed==0){if(support< -1e-7)return false;}
            else if(speed>0)near=Math.max(near,(-support-1e-7)/speed);else far=Math.min(far,(-support-1e-7)/speed);
            if(far<near)return false;
        }return far>=near;
    }
}
