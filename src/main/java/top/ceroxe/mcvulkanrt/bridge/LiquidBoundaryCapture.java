package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;

/** Reuses the exact vanilla faces once per section compilation, including partial fluid heights. */
public final class LiquidBoundaryCapture {
    private static final ThreadLocal<LiquidBoundaryCapture> CURRENT=new ThreadLocal<>();
    // Reuse ordinary section-build scratch, but don't pin unusually large arrays per worker.
    private static final int MAX_RETAINED_FLOATS=128*1024;
    public static final class FluidCapture {
        public LiquidOptics.Profile profile;public float flowX,flowZ,blockY,topInset;
        public boolean rasterOnly;
    }
    private static final ThreadLocal<FluidCapture> FLUID=ThreadLocal.withInitial(FluidCapture::new);
    public static FluidCapture fluid(){return FLUID.get();}
    private float[] data=new float[LiquidMesh.STRIDE_FLOATS*24];
    private int size;
    private boolean hasEmissive,hasRefractive;
    private LiquidBoundaryCapture(){}
    public static void begin(){
        var c=CURRENT.get();
        if(c!=null)c.reset(); // also discard any partially captured, cancelled build
    }
    public static LiquidMesh finish(){
        var c=CURRENT.get();
        if(c==null||c.size==0)return LiquidMesh.EMPTY;
        var mesh=new LiquidMesh(Arrays.copyOf(c.data,c.size),c.hasEmissive,c.hasRefractive);
        c.reset();
        return mesh;
    }
    private void reset(){
        size=0;hasEmissive=false;hasRefractive=false;
        if(data.length>MAX_RETAINED_FLOATS)CURRENT.remove();
    }
    public static void face(LiquidOptics.Profile p,float flowX,float flowZ,float blockY,float topInset,
            float x0,float y0,float z0,float u0,float v0,float x1,float y1,float z1,float u1,float v1,
            float x2,float y2,float z2,float u2,float v2,float x3,float y3,float z3,float u3,float v3,int color,int light){
        if(p==null)return;
        var c=CURRENT.get();if(c==null){c=new LiquidBoundaryCapture();CURRENT.set(c);}
        c.hasEmissive|=p.emissive();
        c.hasRefractive|=!p.emissive();
        int required=c.size+6*LiquidMesh.STRIDE_FLOATS;
        if(required>c.data.length)c.data=Arrays.copyOf(c.data,Math.max(required,c.data.length*2));
        float nx=(y1-y0)*(z2-z0)-(z1-z0)*(y2-y0),ny=(z1-z0)*(x2-x0)-(x1-x0)*(z2-z0),nz=(x1-x0)*(y2-y0)-(y1-y0)*(x2-x0);
        float snapX=Math.abs(nx)>1e-6f&&Math.abs(ny)<1e-6f?1:0;
        float snapZ=Math.abs(nz)>1e-6f&&Math.abs(ny)<1e-6f?1:0;
        // Bilinear height gradients at the four corners of vanilla's unit top quad.
        // Both triangles share those gradients; vertical faces keep their real plane.
        boolean top=ny>0.000001f;
        int rgba=(color&0xff00ff00)|((color&255)<<16)|((color>>>16)&255);
        c.vertex(p,flowX,flowZ,blockY,topInset,snapX,snapZ,x0,y0,z0,u0,v0,rgba,light,top?y3-y0:0,top?y1-y0:0);c.vertex(p,flowX,flowZ,blockY,topInset,snapX,snapZ,x1,y1,z1,u1,v1,rgba,light,top?y2-y1:0,top?y1-y0:0);c.vertex(p,flowX,flowZ,blockY,topInset,snapX,snapZ,x2,y2,z2,u2,v2,rgba,light,top?y2-y1:0,top?y2-y3:0);
        c.vertex(p,flowX,flowZ,blockY,topInset,snapX,snapZ,x2,y2,z2,u2,v2,rgba,light,top?y2-y1:0,top?y2-y3:0);c.vertex(p,flowX,flowZ,blockY,topInset,snapX,snapZ,x3,y3,z3,u3,v3,rgba,light,top?y3-y0:0,top?y2-y3:0);c.vertex(p,flowX,flowZ,blockY,topInset,snapX,snapZ,x0,y0,z0,u0,v0,rgba,light,top?y3-y0:0,top?y1-y0:0);
    }
    private void vertex(LiquidOptics.Profile p,float flowX,float flowZ,float blockY,float topInset,float snapX,float snapZ,float x,float y,float z,float u,float v,int rgba,int light,float dx,float dz){
        data[size++]=x;data[size++]=y;data[size++]=z;
        var s=p.medium().absorption();data[size++]=s.red();data[size++]=s.green();data[size++]=s.blue();
        data[size++]=u;data[size++]=v;data[size++]=Float.intBitsToFloat(rgba);data[size++]=Float.intBitsToFloat(light);
        data[size++]=p.medium().indexOfRefraction();data[size++]=p.emissive()?1:0;
        data[size++]=p.emissive()?flowX:p.roughness();data[size++]=p.emissive()?flowZ:(float)Math.sqrt(flowX*flowX+flowZ*flowZ);
        // Raster-only offsets open a volume at flowing columns and fluid boundaries.
        // Undo them only in the integration geometry, preserving native surface pixels.
        data[size++]=snapX!=0?(float)Math.rint(x):x;
        data[size++]=y<=blockY+.002f?blockY:y+topInset;
        data[size++]=snapZ!=0?(float)Math.rint(z):z;
        data[size++]=dx;data[size++]=dz;
    }
}
