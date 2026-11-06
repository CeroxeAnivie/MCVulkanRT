package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.IntUnaryOperator;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;

/** Immutable section-worker result. Native BLOCK drops these frames; retain them outside its ABI. */
public final class TerrainVertexFrames {
    public interface Mesh {
        void mcvulkanrt$normals(int[] normals);
        int[] mcvulkanrt$takeNormals();
    }
    private final int[] normals, tangents, sources, indices;
    private final int borrowed;
    private TerrainVertexFrames(int[] normals,int[] tangents,int[] sources,int[] indices,int borrowed) {
        this.normals=normals;this.tangents=tangents;this.sources=sources;this.indices=indices;this.borrowed=borrowed;
    }
    public int vertexCount(){return normals.length;}
    public int sourceVertex(int vertex){return sources==null?vertex:sources[vertex];}
    public int index(int index){return indices[index];}
    public int borrowedNormals(){return borrowed;}
    public float normal(int vertex,int axis){return unpack(normals[vertex],axis);}
    public float tangent(int vertex,int axis){return unpack(tangents[vertex],axis);}
    public long bytes(){return (normals.length+tangents.length+indices.length+(sources==null?0:sources.length))*4L;}
    public boolean sameNormals(TerrainVertexFrames other){return Arrays.equals(normals,other.normals)&&Arrays.equals(sources,other.sources)&&Arrays.equals(indices,other.indices);}
    /** Append through grow(), not size(n): fastutil size(n) reallocates to exactly n. */
    public static void capture(IntArrayList normals,int vertex,float x,float y,float z){
        while(normals.size()<=vertex)normals.add(0);
        normals.set(vertex,capture(x,y,z));
    }
    public static int capture(float x,float y,float z){
        double squared=(double)x*x+(double)y*y+(double)z*z;
        if(!Double.isFinite(squared)||squared<1e-20)return 0;
        // Custom consumers can supply non-unit normals. Normalize before snorm clamping.
        if(Math.abs(squared-1)>1e-6){float scale=(float)(1/Math.sqrt(squared));x*=scale;y*=scale;z*=scale;}
        return pack(x,y,z,1);
    }
    private static float unpack(int value,int axis){return (byte)(value>>>(axis*8))/127f;}
    private static int component(float x){return Math.round(Math.clamp(x,-1f,1f)*127)&255;}
    private static int pack(float x,float y,float z,float w){return component(x)|(component(y)<<8)|(component(z)<<16)|(component(w)<<24);}
    private static float position(ByteBuffer data,int vertex,int axis){return data.getFloat(vertex*28+axis*4);}
    static TerrainVertexFrames prepare(ByteBuffer data,int count,int indexCount,IntUnaryOperator index,int[] captured){
        if(captured!=null&&captured.length!=count)throw new IllegalArgumentException("Invalid captured normal count");
        var sources=new IntArrayList(count);var normals=new FloatArrayList(count*3);
        boolean[] authored=new boolean[count],assigned=new boolean[count];int borrowed=0;
        for(int v=0;v<count;v++){
            sources.add(v);int n=captured==null?0:captured[v];
            float x=unpack(n,0),y=unpack(n,1),z=unpack(n,2),length=(float)Math.sqrt(x*x+y*y+z*z);
            authored[v]=assigned[v]=length>1e-10f;
            if(authored[v]){x/=length;y/=length;z/=length;borrowed++;}
            normals.add(x);normals.add(y);normals.add(z);
        }
        int[] triangles=new int[indexCount];
        for(int t=0;t<indexCount;t+=3){
            int a=index.applyAsInt(t),b=index.applyAsInt(t+1),c=index.applyAsInt(t+2);
            double ux=position(data,b,0)-position(data,a,0),uy=position(data,b,1)-position(data,a,1),uz=position(data,b,2)-position(data,a,2);
            double vx=position(data,c,0)-position(data,a,0),vy=position(data,c,1)-position(data,a,1),vz=position(data,c,2)-position(data,a,2);
            double nx=uy*vz-uz*vy,ny=uz*vx-ux*vz,nz=ux*vy-uy*vx,length=Math.sqrt(nx*nx+ny*ny+nz*nz);
            if(length<1e-30){nx=ny=0;nz=length=1;}
            float x=(float)(nx/length),y=(float)(ny/length),z=(float)(nz/length);
            for(int k=0;k<3;k++){
                int v=index.applyAsInt(t+k),out=v;
                if(!authored[v]){
                    int p=v*3;
                    if(!assigned[v]){normals.set(p,x);normals.set(p+1,y);normals.set(p+2,z);assigned[v]=true;}
                    else if(normals.getFloat(p)*x+normals.getFloat(p+1)*y+normals.getFloat(p+2)*z<.999999f){
                        out=sources.size();sources.add(v);normals.add(x);normals.add(y);normals.add(z);
                    }
                }
                triangles[t+k]=out;
            }
        }
        int vertices=sources.size();float[] ts=new float[vertices*3],bs=new float[vertices*3];
        for(int t=0;t<indexCount;t+=3){
            int a=triangles[t],b=triangles[t+1],c=triangles[t+2];int sa=sources.getInt(a),sb=sources.getInt(b),sc=sources.getInt(c);
            float du1=data.getFloat(sb*28+16)-data.getFloat(sa*28+16),dv1=data.getFloat(sb*28+20)-data.getFloat(sa*28+20);
            float du2=data.getFloat(sc*28+16)-data.getFloat(sa*28+16),dv2=data.getFloat(sc*28+20)-data.getFloat(sa*28+20);
            float determinant=du1*dv2-dv1*du2;if(Math.abs(determinant)<1e-20f)continue;
            float tx=0,ty=0,tz=0,bx=0,by=0,bz=0;
            for(int axis=0;axis<3;axis++){
                float e1=position(data,sb,axis)-position(data,sa,axis),e2=position(data,sc,axis)-position(data,sa,axis);
                float tv=(e1*dv2-e2*dv1)/determinant,bv=(e2*du1-e1*du2)/determinant;
                if(axis==0){tx=tv;bx=bv;}else if(axis==1){ty=tv;by=bv;}else{tz=tv;bz=bv;}
            }
            float tl=(float)Math.sqrt(tx*tx+ty*ty+tz*tz),bl=(float)Math.sqrt(bx*bx+by*by+bz*bz);
            if(tl>0&&bl>0)for(int k=0;k<3;k++){int v=triangles[t+k]*3;ts[v]+=tx/tl;ts[v+1]+=ty/tl;ts[v+2]+=tz/tl;bs[v]+=bx/bl;bs[v+1]+=by/bl;bs[v+2]+=bz/bl;}
        }
        int[] packedNormals=new int[vertices],packedTangents=new int[vertices];
        for(int v=0;v<vertices;v++){
            int p=v*3;float nx=normals.getFloat(p),ny=normals.getFloat(p+1),nz=normals.getFloat(p+2);
            if(nx*nx+ny*ny+nz*nz<1e-20f)nz=1;
            float dot=nx*ts[p]+ny*ts[p+1]+nz*ts[p+2];float tx=ts[p]-nx*dot,ty=ts[p+1]-ny*dot,tz=ts[p+2]-nz*dot;
            float length=(float)Math.sqrt(tx*tx+ty*ty+tz*tz);
            if(length<1e-20f){if(Math.abs(nx)<.9f){tx=0;ty=nz;tz=-ny;}else{tx=-nz;ty=0;tz=nx;}length=(float)Math.sqrt(tx*tx+ty*ty+tz*tz);}
            tx/=length;ty/=length;tz/=length;
            float sign=(ny*tz-nz*ty)*bs[p]+(nz*tx-nx*tz)*bs[p+1]+(nx*ty-ny*tx)*bs[p+2]<0?-1:1;
            packedNormals[v]=pack(nx,ny,nz,0);packedTangents[v]=pack(tx,ty,tz,sign);
        }
        return new TerrainVertexFrames(packedNormals,packedTangents,vertices==count?null:sources.toIntArray(),triangles,borrowed);
    }
}
