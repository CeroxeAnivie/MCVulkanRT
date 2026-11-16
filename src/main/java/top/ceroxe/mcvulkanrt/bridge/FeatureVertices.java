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
public record FeatureVertices(float[] positions, float[] uv, float[] light, float[] normals, int[] colors, int[] indices) {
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
    public static FeatureVertices copy(MeshData mesh, double dx, double dy, double dz) {
        var state = mesh.drawState();
        return decode(mesh.vertexBuffer(), state.format(), state.primitiveTopology(), state.vertexCount(), dx, dy, dz);
    }
    public static FeatureVertices decode(ByteBuffer source, VertexFormat format, PrimitiveTopology topology, int count,
            double dx, double dy, double dz) {
        boolean quads = topology == PrimitiveTopology.QUADS;
        if ((!quads && topology != PrimitiveTopology.TRIANGLES) || count < 0 || count % (quads ? 4 : 3) != 0)
            throw new IllegalArgumentException("Unsupported feature primitive count");
        int stride = format.getVertexSize();
        ByteBuffer data = source.slice().order(ByteOrder.LITTLE_ENDIAN);
        if (data.remaining() != Math.multiplyExact(count, stride)) throw new IllegalArgumentException("Feature byte count");
        var layout=layout(format);
        int pos=layout.position,tex=layout.texture,col=layout.color,lm=layout.light,norm=layout.normal;
        if (pos < 0) throw new IllegalArgumentException("Missing feature position");
        float[] p = new float[count*3], uv = tex < 0 ? new float[0] : new float[count*2];
        float[] light = new float[count*2], normals = norm < 0 ? new float[0] : new float[count*3];
        int[] colors = new int[count];
        for (int i=0; i<count; i++) {
            int base = i*stride;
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
        }
        int[] indices = new int[quads ? count/4*6 : count];
        int[] winding = {0,1,2,2,3,0};
        for (int i=0;i<indices.length;i++) indices[i]=quads ? i/6*4+winding[i%6] : i;
        return new FeatureVertices(p,uv,light,normals,colors,indices);
    }
    private static int offset(VertexFormat format, String name, GpuFormat expected) {
        var e = format.getElement(name);
        if (e == null) return -1;
        if (e.format()!=expected) throw new IllegalArgumentException("Unsupported feature attribute " + e);
        return e.offset();
    }
    public long bytes() { return 4L*(positions.length+uv.length+light.length+normals.length+colors.length+indices.length); }
    public MeshAsset asset(long id, long material) {
        long[] materials = new long[indices.length/3]; Arrays.fill(materials, material);
        return asset(id,materials);
    }
    // Internal geometry producers own these arrays; all accessors are read-only by convention.
    MeshAsset asset(long id,long[] materials) {
        return MeshAsset.adoptImmutableArrays(id,positions,normals,uv,light,colors,indices,materials);
    }
    public boolean same(FeatureVertices other) {
        return sameRtxptContent(other) && Arrays.equals(light,other.light);
    }
    /** Geometry/color comparison; native-lighting baseline coordinates are compared separately by same(). */
    public boolean sameRtxptContent(FeatureVertices other) {
        return this==other || other != null && Arrays.equals(positions,other.positions) && Arrays.equals(uv,other.uv)
                && Arrays.equals(normals,other.normals)
                && Arrays.equals(colors,other.colors) && Arrays.equals(indices,other.indices);
    }
}
