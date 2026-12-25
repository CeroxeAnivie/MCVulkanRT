package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;
import top.ceroxe.rt.renderer.api.AffineTransform;

/** Broad phase only. The bits never decide whether the light is visible.
 * Separate submissions can be hundreds of blocks apart. Project each box
 * separately, in the plane perpendicular to the current light direction. */
public final class FeatureShadowMask {
    private static final int SIDE=256;
    public static final int BYTES=32+SIDE*SIDE/8;
    private final int[] rows=new int[SIDE*SIDE/32];
    public final FeatureProjection projection=new FeatureProjection();
    final java.util.ArrayList<LocalFeatureCasters.Part> parts=new java.util.ArrayList<>();
    public void local(FeatureGeometry.Part part,AffineTransform pose,double[] bounds){
        parts.add(new LocalFeatureCasters.Part(part,pose,bounds));
    }
    private final double[] triangle=new double[6];
    private double ux,uy,uz,vx,vy,vz,cx,cy,cz,phaseU,phaseV;
    private float radius;
    private boolean occupied;
    private final StringBuilder boxes=Boolean.getBoolean("mcvulkanrt.captureDirectReplay")||WorldFrameCapture.FIELD?new StringBuilder():null;
    private java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> blocks,dynamic;
    public void sources(java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> fixed,
                        java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> additional){
        blocks=fixed;dynamic=additional;
    }
    java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> lights(){return blocks;}
    java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> movingLights(){return dynamic;}
    void captureSources(){
        if(boxes==null || blocks==null)return;
        var rows=new StringBuilder();
        for(var sources:java.util.List.of(blocks,dynamic))for(var source:sources){
            rows.append(source.id()).append(' ').append(source.layer().ordinal()).append(' ')
                    .append(source.x()).append(' ').append(source.y()).append(' ').append(source.z()).append(' ')
                    .append(source.halfX()).append(' ').append(source.halfY()).append(' ').append(source.halfZ()).append(' ')
                    .append(source.red()).append(' ').append(source.green()).append(' ').append(source.blue()).append(' ')
                    .append(source.intensity()).append(' ').append(source.range()).append(' ').append(source.visibility().ordinal())
                    .append(' ').append(source.visibilityRadius()).append(' ').append(source.emitterRadius()).append('\n');
        }
        WorldFrameCapture.sourceRecords(rows);
    }

    public void begin(double x,double y,double z,double sx,double sy,double sz,float angularRadius){
        begin(x,y,z,sx,sy,sz,angularRadius,16);
    }
    public void begin(double x,double y,double z,double sx,double sy,double sz,float angularRadius,int density){
        projection.begin(x,y,z,sx,sy,sz,density);
        parts.clear();
        Arrays.fill(rows,0);occupied=false;
        if(boxes!=null)boxes.setLength(0);
        cx=x;cy=y;cz=z;radius=angularRadius;
        double len=Math.sqrt(sx*sx+sy*sy+sz*sz);
        if(len==0){sx=0;sy=1;sz=0;len=1;}
        sx/=len;sy/=len;sz/=len;
        double h=Math.hypot(sx,sy);
        ux=h==0?1:sy/h;uy=h==0?0:-sx/h;uz=0;
        vx=-uy*sz;vy=ux*sz;vz=uy*sx-ux*sy;
        // Use a fixed world lattice. Rebase only by whole cells, never by
        // the camera's fractional translation in the plane of the light.
        double a=x*ux+y*uy+z*uz,b=x*vx+y*vy+z*vz;
        phaseU=a-Math.floor(a);phaseV=b-Math.floor(b);
    }

    public void addMesh(double[] bounds,FeatureVertices vertices,AffineTransform pose){
        // The renderer can submit disconnected geometry as one mesh. Its
        // aggregate box must not mark the empty space between those objects.
        if(bounds[3]-bounds[0]<=2 && bounds[4]-bounds[1]<=2 && bounds[5]-bounds[2]<=2){
            add(bounds);return;
        }
        float[] p=vertices.positions();int[] indices=vertices.indices();
        for(int i=0;i+2<indices.length;i+=3){
            int a=3*indices[i],b=3*indices[i+1],c=3*indices[i+2];
            for(int axis=0;axis<3;axis++){
                int k=axis*4;
                double x=pose.element(k),y=pose.element(k+1),z=pose.element(k+2),t=pose.element(k+3);
                double r=x*p[a]+y*p[a+1]+z*p[a+2];
                double s=x*p[b]+y*p[b+1]+z*p[b+2];
                double q=x*p[c]+y*p[c+1]+z*p[c+2];
                triangle[axis]=t+Math.min(r,Math.min(s,q));
                triangle[axis+3]=t+Math.max(r,Math.max(s,q));
            }
            add(triangle);
        }
    }

    public void add(double[] box){
        double dx=(box[3]-box[0])*.5,dy=(box[4]-box[1])*.5,dz=(box[5]-box[2])*.5;
        double x=box[0]+dx-cx,y=box[1]+dy-cy,z=box[2]+dz-cz;
        double u=x*ux+y*uy+z*uz+phaseU,v=x*vx+y*vy+z*vz+phaseV;
        double margin=.05+radius*(Math.max(0,box[4]-box[1])+dx+dy+dz);
        double du=dx*Math.abs(ux)+dy*Math.abs(uy)+dz*Math.abs(uz)+margin;
        double dv=dx*Math.abs(vx)+dy*Math.abs(vy)+dz*Math.abs(vz)+margin;
        int left=(int)Math.floor(u-du),right=(int)Math.floor(u+du);
        int top=(int)Math.floor(v-dv),bottom=(int)Math.floor(v+dv);
        if(boxes!=null)boxes.append(Arrays.toString(box)).append(' ').append(left).append(' ').append(right)
                .append(' ').append(top).append(' ').append(bottom).append('\n');
        occupied=true;
        // Wrap rather than dropping distant casters. Collisions can only
        // require current rays, never suppress their contribution.
        for(int j=top;j<=Math.min(top+255,bottom);j++){
            int row=(j&255)*8;
            for(int i=left;i<=Math.min(left+255,right);i++)rows[row+((i&255)>>5)]|=1<<(i&31);
        }
    }

    public void writeTo(ByteBuffer out,boolean movingLights){
        out.putFloat((float)ux).putFloat((float)uy).putFloat((float)uz).putFloat(occupied?(float)(1+phaseU):-1);
        out.putFloat((float)vx).putFloat((float)vy).putFloat((float)vz).putFloat((float)(phaseV+(movingLights?2:0)));
        out.asIntBuffer().put(rows);out.position(out.position()+rows.length*4);
    }
    CharSequence submissions(){return boxes;}
}
