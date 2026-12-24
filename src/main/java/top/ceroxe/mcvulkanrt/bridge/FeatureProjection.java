package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.MaterialAsset;

/** Current light-space occupancy. Store only front depth and whether the
 * material can transmit light, never a previous-frame sample or colour. */
public final class FeatureProjection {
    private static final int WIDTH=16, AREA=WIDTH*WIDTH, DIRECTORY=256*256, MAX_TILES=4095;
    private static final int HEADER=4;
    private final int[] tiles=new int[DIRECTORY];
    private final int[] used=new int[MAX_TILES];
    private final float[] depth=new float[MAX_TILES*AREA];
    private static final int HULL_WORDS=16,MAX_HULLS=64;
    private final float[] hulls=new float[MAX_HULLS*HULL_WORDS];
    private final double[] bounds=new double[6];
    private final int[] corners=new int[8],faces=new int[6];
    private int hullCount;
    private final byte[] opacity=new byte[MAX_TILES*AREA];
    private final ByteBuffer upload=ByteBuffer.allocateDirect((HEADER+DIRECTORY+depth.length+hulls.length)*4+opacity.length).order(ByteOrder.nativeOrder());
    private int size,budget;
    private final StringBuilder records=WorldFrameCapture.FIELD||Boolean.getBoolean("mcvulkanrt.captureDirectReplay")?new StringBuilder():null;
    private final int[] owners=records==null?null:new int[MAX_TILES*AREA];
    private int ordinal;
    private boolean complete;
    private double sx,sy,sz,ux,uy,vx,vy,vz,cx,cy,cz,phaseU,phaseV;
    private double[] points=new double[768];

    public void begin(double x,double y,double z,double dx,double dy,double dz){
        for(int i=0;i<size;i++)tiles[used[i]]=0;
        size=0;budget=1<<23;ordinal=0;hullCount=0;
        if(records!=null)records.setLength(0);
        double len=Math.sqrt(dx*dx+dy*dy+dz*dz);
        complete=len>0;
        if(!complete)return;
        sx=dx/len;sy=dy/len;sz=dz/len;cx=x;cy=y;cz=z;
        double h=Math.hypot(sx,sy);
        ux=h==0?1:sy/h;uy=h==0?0:-sx/h;
        vx=-uy*sz;vy=ux*sz;vz=uy*sx-ux*sy;
        double u=x*ux+y*uy,v=x*vx+y*vy+z*vz;
        phaseU=u-Math.floor(u);phaseV=v-Math.floor(v);
    }

    public void add(FeatureVertices mesh,AffineTransform pose,FeatureGeometry.Material material,
                    AtlasReader atlas,byte[] rgba,int width,int height){
        if(!complete)return;
        if(records!=null){
            records.append(++ordinal).append(' ').append(material.texture()).append(' ').append(material.surface())
                    .append(' ').append(mesh.indexCount()).append(' ').append(material.doubleSided());
            for(int i=0;i<12;i++)records.append(' ').append(pose.element(i));
            records.append('\n');
        }
        var surface=material.surface();
        boolean opaque=surface.mode()==MaterialAsset.BlendMode.OPAQUE;
        boolean textureOnly=surface.testSource()==MaterialAsset.AlphaTestSource.COLOR_TEXTURE;
        float[] p=mesh.positions(),uv=mesh.uv();int[] ids=mesh.indices(),color=mesh.colors();
        if(p.length>points.length)points=new double[p.length];
        for(int i=0;i<p.length;i+=3){
            double a=p[i],b=p[i+1],c=p[i+2];
            double x=a*pose.element(0)+b*pose.element(1)+c*pose.element(2)+(pose.element(3)-cx);
            double y=a*pose.element(4)+b*pose.element(5)+c*pose.element(6)+(pose.element(7)-cy);
            double z=a*pose.element(8)+b*pose.element(9)+c*pose.element(10)+(pose.element(11)-cz);
            points[i]=(x*ux+y*uy+phaseU)*WIDTH-.5;
            points[i+1]=(x*vx+y*vy+z*vz+phaseV)*WIDTH-.5;
            points[i+2]=x*sx+y*sy+z*sz;
        }
        if(opaque && ids.length==36 && hullCount<MAX_HULLS && boxProjection(mesh,p,ids))return;
        for(int i=0;i+2<ids.length;i+=3){
            int a=ids[i],b=ids[i+1],c=ids[i+2];
            double x=points[3*a],y=points[3*a+1],z=points[3*a+2];
            double bx=points[3*b]-x,by=points[3*b+1]-y,cx=points[3*c]-x,cy=points[3*c+1]-y;
            double det=bx*cy-cx*by;
            if(Math.abs(det)<1e-10)continue;
            int left=(int)Math.ceil(x+Math.min(0,Math.min(bx,cx))),right=(int)Math.floor(x+Math.max(0,Math.max(bx,cx)));
            int top=(int)Math.ceil(y+Math.min(0,Math.min(by,cy))),bottom=(int)Math.floor(y+Math.max(0,Math.max(by,cy)));
            if(left>right||top>bottom)continue;
            long cost=(long)(right-left+1)*(bottom-top+1);
            if(cost>budget)continue;
            budget-=(int)cost;
            boolean mapped=!opaque && uv.length!=0;
            AtlasReader.Tile sprite=mapped && atlas!=null?atlas.tile(material.texture(),
                    (uv[2*a]+uv[2*b]+uv[2*c])/3,(uv[2*a+1]+uv[2*b+1]+uv[2*c+1])/3):null;
            double inv=1/det;
            for(int j=top;j<=bottom;j++)for(int k=left;k<=right;k++){
                double s=((k-x)*cy-(j-y)*cx)*inv,t=((j-y)*bx-(k-x)*by)*inv,r=1-s-t;
                if(r<0||s<0||t<0)continue;
                double alpha=1.;
                if(!opaque){
                    alpha=textureOnly?1:(r*(color[a]>>>24)+s*(color[b]>>>24)+t*(color[c]>>>24))/255;
                    if(mapped){
                        double u=r*uv[2*a]+s*uv[2*b]+t*uv[2*c],v=r*uv[2*a+1]+s*uv[2*b+1]+t*uv[2*c+1];
                        if(sprite!=null)alpha*=sprite.coverageAlpha(u,v);
                        else if(rgba!=null){
                            int tx=Math.clamp((int)Math.floor(u*width),0,width-1),ty=Math.clamp((int)Math.floor(v*height),0,height-1);
                            alpha*=(rgba[(ty*width+tx)*4+3]&255)/255.;
                        }
                    }
                    if(alpha<=0 || alpha<surface.cutoff())continue;
                }
                int cell=((j>>4)&255)*256+((k>>4)&255);
                int tag=((j>>4)&1023)<<22|((k>>4)&1023)<<12;
                while(tiles[cell]!=0&&(tiles[cell]&~4095)!=tag)cell=(cell+1)&65535;
                int entry=tiles[cell];
                if(entry==0){
                    if(size==MAX_TILES)continue;
                    used[size]=cell;
                    Arrays.fill(depth,size*AREA,(size+1)*AREA,Float.NEGATIVE_INFINITY);
                    Arrays.fill(opacity,size*AREA,(size+1)*AREA,(byte)0);
                    if(owners!=null)Arrays.fill(owners,size*AREA,(size+1)*AREA,0);
                    entry=tag|(++size);tiles[cell]=entry;
                }
                int site=((entry&4095)-1)*AREA+(j&15)*WIDTH+(k&15);
                float front=(float)(r*z+s*points[3*b+2]+t*points[3*c+2]);
                if(front>depth[site]){
                    int bits=Float.floatToRawIntBits(front)&~1;
                    if(surface.mode()==MaterialAsset.BlendMode.TRANSLUCENT){
                        bits|=1;
                        opacity[site]=(byte)Math.round(255*Math.clamp(alpha,0.,1.));
                    }
                    depth[site]=Float.intBitsToFloat(bits);
                    if(owners!=null)owners[site]=ordinal;
                }
            }
        }
    }

    // Prove all six faces are tiled by complementary triangles before
    // replacing a mesh by its exact projected support. No AABB silhouette
    // is used for disconnected geometry, open meshes or alpha-tested faces.
    private boolean boxProjection(FeatureVertices mesh,float[] p,int[] ids){
        mesh.copyLocalBounds(bounds);
        for(int j=0;j<3;j++)if(bounds[j]>=bounds[j+3])return false;
        Arrays.fill(faces,0);
        for(int i=0;i<36;i+=3){
            int tri=0;
            for(int j=i;j<i+3;j++){
                int index=ids[j],corner=0;
                for(int k=0;k<3;k++){
                    double v=p[3*index+k];
                    if(v==bounds[k+3])corner|=1<<k;
                    else if(v!=bounds[k])return false;
                }
                corners[corner]=3*index;tri|=1<<corner;
            }
            if(Integer.bitCount(tri)!=3)return false;
            int axis=(tri&0x55)==0?1:(tri&0xaa)==0?0:(tri&0x33)==0?3:(tri&0xcc)==0?2:
                    (tri&0x0f)==0?5:(tri&0xf0)==0?4:-1;
            if(axis<0)return false;
            if(faces[axis]==0)faces[axis]=tri;
            else{
                int diagonal=faces[axis]&tri;
                if(faces[axis]<0 || Integer.bitCount(diagonal)!=2)return false;
                int a=Integer.numberOfTrailingZeros(diagonal),b=31-Integer.numberOfLeadingZeros(diagonal);
                if(Integer.bitCount(a^b)!=2)return false;
                faces[axis]=-1;
            }
        }
        for(int face:faces)if(face!=-1)return false;
        int first=hullCount*HULL_WORDS;
        double x=(points[corners[0]]+points[corners[7]]+1)/(2*WIDTH);
        double y=(points[corners[0]+1]+points[corners[7]+1]+1)/(2*WIDTH);
        double near=Double.POSITIVE_INFINITY,far=Double.NEGATIVE_INFINITY;
        for(int k:corners){near=Math.min(near,points[k+2]);far=Math.max(far,points[k+2]);}
        hulls[first]=(float)x;hulls[first+1]=(float)y;hulls[first+2]=(float)near;hulls[first+3]=(float)far;
        // A parallel projection of a box is the intersection of at most
        // three symmetric strips, one perpendicular to each projected axis.
        for(int j=0;j<3;j++){
            int k=corners[1<<j];
            double a=points[k+1]-points[corners[0]+1],b=points[corners[0]]-points[k];
            double len=Math.hypot(a,b);
            if(len>1.e-10){a/=len;b/=len;}else{a=0;b=0;}
            double extent=0;
            for(int vertex:corners)extent=Math.max(extent,Math.abs(a*((points[vertex]+.5)/WIDTH-x)+b*((points[vertex+1]+.5)/WIDTH-y)));
            int at=first+4+4*j;
            hulls[at]=(float)a;hulls[at+1]=(float)b;hulls[at+2]=(float)extent;hulls[at+3]=ordinal;
        }
        hullCount++;return true;
    }

    boolean covers(double u,double v,double d){
        int x=(int)Math.floor(u*WIDTH),y=(int)Math.floor(v*WIDTH);
        int cell=((y>>4)&255)*256+((x>>4)&255),tag=((y>>4)&1023)<<22|((x>>4)&1023)<<12;
        while(tiles[cell]!=0&&(tiles[cell]&~4095)!=tag)cell=(cell+1)&65535;
        int entry=tiles[cell];
        return entry!=0 && depth[((entry&4095)-1)*AREA+(y&15)*WIDTH+(x&15)]>d;
    }

    ByteBuffer data(){
        if(records!=null && WorldFrameCapture.requested()){
            var buffer=ByteBuffer.allocate(size*AREA*4).order(ByteOrder.nativeOrder());
            buffer.asIntBuffer().put(owners,0,size*AREA);
            WorldFrameCapture.featureOwners(records,buffer);
        }
        upload.clear();upload.putInt(complete?1:0).putInt(size).putInt(hullCount).putInt(size*AREA+hullCount*HULL_WORDS);
        if(complete){
            upload.asIntBuffer().put(tiles);upload.position((HEADER+DIRECTORY)*4);
            upload.asFloatBuffer().put(depth,0,size*AREA);upload.position((HEADER+DIRECTORY+size*AREA)*4);
            upload.asFloatBuffer().put(hulls,0,hullCount*HULL_WORDS);upload.position(upload.position()+hullCount*HULL_WORDS*4);
            upload.put(opacity,0,size*AREA);
        }
        return upload.flip();
    }
}
