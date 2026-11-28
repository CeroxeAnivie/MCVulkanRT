package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Canonical owned attributes, independent of native vertex strides and buffer lifetime. */
public final class FeatureVertices {
    private final float[] positions;
    private final float[] uv;
    private final float[] light;
    private final float[] normals;
    private final int[] colors;
    private final int[] indices;
    private final int generatedIndexCount;
    private final boolean generatedQuadWinding;
    private volatile int[] materializedIndices;
    private volatile double[] localBounds;
    private static final int[] QUAD_WINDING={0,1,2,2,3,0};
    private record Layout(int position,int texture,int color,int light,int normal) {
        static Layout resolve(VertexFormat f){return new Layout(offset(f,"Position",GpuFormat.RGB32_FLOAT),
                offset(f,"UV0",GpuFormat.RG32_FLOAT),offset(f,"Color",GpuFormat.RGBA8_UNORM),
                offset(f,"UV2",GpuFormat.RG16_SINT),offset(f,"Normal",GpuFormat.RGBA8_SNORM));}
    }
    // Render formats are immutable. Bound the cache for mod-generated formats.
    private static final java.util.concurrent.ConcurrentHashMap<VertexFormat,Layout> LAYOUTS=new java.util.concurrent.ConcurrentHashMap<>();
    private static Layout layout(VertexFormat format){
        var found=LAYOUTS.get(format);if(found!=null)return found;
        synchronized(LAYOUTS){
            found=LAYOUTS.get(format);if(found!=null)return found;
            var resolved=Layout.resolve(format);if(LAYOUTS.size()<64)LAYOUTS.put(format,resolved);return resolved;
        }
    }
    public FeatureVertices(float[] positions,float[] uv,float[] light,float[] normals,int[] colors,int[] indices) {
        this.positions=positions;this.uv=uv;this.light=light;this.normals=normals;this.colors=colors;this.indices=indices;
        generatedIndexCount=-1;generatedQuadWinding=false;
    }
    private FeatureVertices(float[] positions,float[] uv,float[] light,float[] normals,int[] colors,
            int generatedIndexCount,boolean generatedQuadWinding) {
        this.positions=positions;this.uv=uv;this.light=light;this.normals=normals;this.colors=colors;indices=null;
        this.generatedIndexCount=generatedIndexCount;this.generatedQuadWinding=generatedQuadWinding;
    }
    public float[] positions(){return positions;}
    public float[] uv(){return uv;}
    public float[] light(){return light;}
    public float[] normals(){return normals;}
    public int[] colors(){return colors;}
    public void copyLocalBounds(double[] destination){
        if(destination.length<6)throw new IllegalArgumentException("Feature bounds destination needs six values");
        var bounds=localBounds;
        if(bounds==null)synchronized(this){
            bounds=localBounds;
            if(bounds==null){
                bounds=new double[]{Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,
                        Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
                for(int i=0;i<positions.length;i+=3){
                    double x=positions[i],y=positions[i+1],z=positions[i+2];
                    bounds[0]=Math.min(bounds[0],x);bounds[1]=Math.min(bounds[1],y);bounds[2]=Math.min(bounds[2],z);
                    bounds[3]=Math.max(bounds[3],x);bounds[4]=Math.max(bounds[4],y);bounds[5]=Math.max(bounds[5],z);
                }
                localBounds=bounds;
            }
        }
        System.arraycopy(bounds,0,destination,0,6);
    }
    public int[] indices(){
        if(generatedIndexCount<0)return indices;
        var result=materializedIndices;
        if(result!=null)return result;
        synchronized(this){
            result=materializedIndices;
            if(result==null){
                result=new int[generatedIndexCount];
                if(generatedQuadWinding){
                    for(int quad=0;quad<positions.length/12;quad++){
                        int vertex=quad*4,index=quad*6;
                        for(int corner=0;corner<6;corner++)result[index+corner]=vertex+QUAD_WINDING[corner];
                    }
                }else for(int i=0;i<result.length;i++)result[i]=i;
                materializedIndices=result;
            }
        }
        return result;
    }
    public static FeatureVertices copy(MeshData mesh, double dx, double dy, double dz) {
        var state = mesh.drawState();
        return decode(mesh.vertexBuffer(), state.format(), state.primitiveTopology(), state.vertexCount(), dx, dy, dz);
    }
    public static FeatureVertices decode(ByteBuffer source, VertexFormat format, PrimitiveTopology topology, int count,
            double dx, double dy, double dz) {
        if(source.remaining()!=Math.multiplyExact(count,format.getVertexSize()))
            throw new IllegalArgumentException("Feature byte count");
        return decodeRange(source,format,topology,0,count,dx,dy,dz);
    }
    static FeatureVertices decodeRange(ByteBuffer source,VertexFormat format,PrimitiveTopology topology,int firstVertex,int count,
            double dx,double dy,double dz) {
        boolean quads = topology == PrimitiveTopology.QUADS;
        if ((!quads && topology != PrimitiveTopology.TRIANGLES) || firstVertex<0 || count < 0 || count % (quads ? 4 : 3) != 0)
            throw new IllegalArgumentException("Unsupported feature primitive count");
        int stride = format.getVertexSize();
        int start=Math.addExact(source.position(),Math.multiplyExact(firstVertex,stride));
        int end=Math.addExact(start,Math.multiplyExact(count,stride));
        if(end>source.limit())throw new IllegalArgumentException("Feature byte count");
        ByteBuffer data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        var layout=layout(format);
        int pos=layout.position,tex=layout.texture,col=layout.color,lm=layout.light,norm=layout.normal;
        if (pos < 0) throw new IllegalArgumentException("Missing feature position");
        float[] p = new float[count*3], uv = tex < 0 ? new float[0] : new float[count*2];
        float[] light = new float[count*2], normals = norm < 0 ? new float[0] : new float[count*3];
        int[] colors = new int[count];
        int base=start;
        for (int i=0; i<count; i++) {
            p[i*3] = (float)(data.getFloat(base+pos)+dx);
            p[i*3+1] = (float)(data.getFloat(base+pos+4)+dy);
            p[i*3+2] = (float)(data.getFloat(base+pos+8)+dz);
            for (int a=0;a<3;a++) if (!Float.isFinite(p[i*3+a])) throw new IllegalArgumentException("Non-finite feature vertex");
            colors[i] = col < 0 ? -1 : data.getInt(base+col);
            if (tex>=0) {
                uv[i*2]=data.getFloat(base+tex); uv[i*2+1]=data.getFloat(base+tex+4);
                if (!Float.isFinite(uv[i*2]) || !Float.isFinite(uv[i*2+1]))
                    throw new IllegalArgumentException("Non-finite feature UV");
            }
            if (lm>=0) for(int a=0;a<2;a++) light[i*2+a]=Math.clamp(Short.toUnsignedInt(data.getShort(base+lm+a*2))/240f,0f,1f);
            if (norm>=0) for(int a=0;a<3;a++) normals[i*3+a]=Math.max(-1f,data.get(base+norm+a)/127f);
            base+=stride;
        }
        int indexCount=quads?count/4*6:count;
        return new FeatureVertices(p,uv,light,normals,colors,indexCount,quads);
    }
    boolean matchesRange(ByteBuffer source,VertexFormat format,PrimitiveTopology topology,int firstVertex,int count,
            double dx,double dy,double dz) {
        boolean quads=topology==PrimitiveTopology.QUADS;
        if((!quads&&topology!=PrimitiveTopology.TRIANGLES)||firstVertex<0||count<0||count%(quads?4:3)!=0)
            throw new IllegalArgumentException("Unsupported feature primitive count");
        if(generatedIndexCount<0||generatedIndexCount!=(quads?count/4*6:count)||generatedQuadWinding!=quads
                ||positions.length!=count*3||colors.length!=count)return false;
        int stride=format.getVertexSize();
        int start=Math.addExact(source.position(),Math.multiplyExact(firstVertex,stride));
        int end=Math.addExact(start,Math.multiplyExact(count,stride));
        if(end>source.limit())throw new IllegalArgumentException("Feature byte count");
        var data=source.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        var layout=layout(format);
        int pos=layout.position,tex=layout.texture,col=layout.color,lm=layout.light,norm=layout.normal;
        if(pos<0)throw new IllegalArgumentException("Missing feature position");
        if(uv.length!=(tex<0?0:count*2)||light.length!=count*2||normals.length!=(norm<0?0:count*3))return false;
        int base=start;
        for(int i=0;i<count;i++){
            int p=i*3,u=i*2;
            float x=(float)(data.getFloat(base+pos)+dx),y=(float)(data.getFloat(base+pos+4)+dy),z=(float)(data.getFloat(base+pos+8)+dz);
            if(!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(z))throw new IllegalArgumentException("Non-finite feature vertex");
            if(Float.floatToIntBits(x)!=Float.floatToIntBits(positions[p])||Float.floatToIntBits(y)!=Float.floatToIntBits(positions[p+1])
                    ||Float.floatToIntBits(z)!=Float.floatToIntBits(positions[p+2]))return false;
            if(colors[i]!=(col<0?-1:data.getInt(base+col)))return false;
            if(tex>=0){float u0=data.getFloat(base+tex),v0=data.getFloat(base+tex+4);
                if(!Float.isFinite(u0)||!Float.isFinite(v0))throw new IllegalArgumentException("Non-finite feature UV");
                if(Float.floatToIntBits(u0)!=Float.floatToIntBits(uv[u])||Float.floatToIntBits(v0)!=Float.floatToIntBits(uv[u+1]))return false;
            }
            if(lm>=0)for(int a=0;a<2;a++){
                float value=Math.clamp(Short.toUnsignedInt(data.getShort(base+lm+a*2))/240f,0f,1f);
                if(Float.floatToIntBits(value)!=Float.floatToIntBits(light[u+a]))return false;
            }
            if(norm>=0)for(int a=0;a<3;a++){
                float value=Math.max(-1f,data.get(base+norm+a)/127f);
                if(Float.floatToIntBits(value)!=Float.floatToIntBits(normals[p+a]))return false;
            }
            base+=stride;
        }
        return true;
    }
    private static int offset(VertexFormat format, String name, GpuFormat expected) {
        var e = format.getElement(name);
        if (e == null) return -1;
        if (e.format()!=expected) throw new IllegalArgumentException("Unsupported feature attribute " + e);
        return e.offset();
    }
    public long bytes() { return 4L*(positions.length+uv.length+light.length+normals.length+colors.length+indexCount()); }
    public MeshAsset asset(long id, long material) {
        long[] materials = new long[indexCount()/3]; Arrays.fill(materials, material);
        return asset(id,materials);
    }
    // Internal geometry producers own these arrays; all accessors are read-only by convention.
    MeshAsset asset(long id,long[] materials) {
        return MeshAsset.adoptImmutableArrays(id,positions,normals,uv,light,colors,indices(),materials);
    }
    public int indexCount(){return generatedIndexCount<0?indices.length:generatedIndexCount;}
    public boolean same(FeatureVertices other) {
        return sameRtxptContent(other) && Arrays.equals(light,other.light);
    }
    /** Geometry/color comparison; native-lighting baseline coordinates are compared separately by same(). */
    public boolean sameRtxptContent(FeatureVertices other) {
        if(this==other)return true;
        if(other==null||!Arrays.equals(positions,other.positions)||!Arrays.equals(uv,other.uv)
                ||!Arrays.equals(normals,other.normals)||!Arrays.equals(colors,other.colors))return false;
        if(generatedIndexCount>=0&&other.generatedIndexCount>=0)
            return generatedIndexCount==other.generatedIndexCount&&generatedQuadWinding==other.generatedQuadWinding;
        return Arrays.equals(indices(),other.indices());
    }
    @Override public boolean equals(Object value){
        if(this==value)return true;
        if(!(value instanceof FeatureVertices other))return false;
        return positions==other.positions&&uv==other.uv&&light==other.light&&normals==other.normals
                &&colors==other.colors&&indices==other.indices;
    }
    @Override public int hashCode(){
        int result=java.util.Objects.hashCode(positions);
        result=31*result+java.util.Objects.hashCode(uv);result=31*result+java.util.Objects.hashCode(light);
        result=31*result+java.util.Objects.hashCode(normals);result=31*result+java.util.Objects.hashCode(colors);
        return 31*result+java.util.Objects.hashCode(indices);
    }
    @Override public String toString(){
        return "FeatureVertices[positions="+positions+", uv="+uv+", light="+light+", normals="+normals
                +", colors="+colors+", indices="+indices()+"]";
    }
}
