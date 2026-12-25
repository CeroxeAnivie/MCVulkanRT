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
    private final PackedFeatureAttribute packedLight, packedNormals;
    private final int[] colors;
    private final int[] indices;
    private final int generatedIndexCount;
    private final boolean generatedQuadWinding;
    private volatile int[] materializedIndices;
    private volatile double[] localBounds;
    private int captureHash;
    private boolean captureHashed;
    private static final int[] QUAD_WINDING={0,1,2,2,3,0};
    private static final int MAX_CACHED_QUADS=128;
    private static final java.util.concurrent.atomic.AtomicReferenceArray<int[]> QUAD_INDICES=
            new java.util.concurrent.atomic.AtomicReferenceArray<>(MAX_CACHED_QUADS+1);
    // Immutable mesh export only. Hash collisions replace an entry, never an array in use by the native owner.
    private static final int MAX_SHARED_TRIANGLES=4096;
    private static final java.util.concurrent.atomic.AtomicReferenceArray<long[]> UNIFORM_MATERIALS=
            new java.util.concurrent.atomic.AtomicReferenceArray<>(128);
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
        packedLight=null;packedNormals=null;
        generatedIndexCount=-1;generatedQuadWinding=false;
    }
    private FeatureVertices(float[] positions,float[] uv,PackedFeatureAttribute packedLight,PackedFeatureAttribute packedNormals,int[] colors,
            int generatedIndexCount,boolean generatedQuadWinding) {
        this.positions=positions;this.uv=uv;this.packedLight=packedLight;this.packedNormals=packedNormals;
        light=null;normals=null;this.colors=colors;indices=null;
        this.generatedIndexCount=generatedIndexCount;this.generatedQuadWinding=generatedQuadWinding;
    }
    public float[] positions(){return positions;}
    public float[] uv(){return uv;}
    public float[] light(){return packedLight==null?light:packedLight.expanded();}
    public float[] normals(){return packedNormals==null?normals:packedNormals.expanded();}
    int lightLength(){return packedLight==null?light.length:packedLight.length();}
    int normalLength(){return packedNormals==null?normals.length:packedNormals.length();}
    void copyLight(int from,float[] target,int at){
        if(packedLight==null)System.arraycopy(light,from*2,target,at,2);else packedLight.copy(from,target,at);
    }
    void copyNormal(int from,float[] target,int at){
        if(packedNormals==null)System.arraycopy(normals,from*3,target,at,3);else packedNormals.copy(from,target,at);
    }
    public int[] colors(){return colors;}
    public void copyLocalBounds(double[] destination){
        if(destination.length<6)throw new IllegalArgumentException("Feature bounds destination needs six values");
        var bounds=localBounds;
        if(bounds==null)synchronized(this){
            bounds=localBounds;
            if(bounds==null){
                bounds=measureLocalBounds();
                localBounds=bounds;
            }
        }
        System.arraycopy(bounds,0,destination,0,6);
    }
    private double[] measureLocalBounds(){
        if(generatedQuadWinding && positions.length!=0)return FeatureQuadBounds.measure(positions);
        double[] bounds={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(int i=0;i<positions.length;i+=3){
            double x=positions[i],y=positions[i+1],z=positions[i+2];
            bounds[0]=Math.min(bounds[0],x);bounds[1]=Math.min(bounds[1],y);bounds[2]=Math.min(bounds[2],z);
            bounds[3]=Math.max(bounds[3],x);bounds[4]=Math.max(bounds[4],y);bounds[5]=Math.max(bounds[5],z);
        }
        return bounds;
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
        return decodeRange(source,format,topology,firstVertex,count,dx,dy,dz,null);
    }
    static FeatureVertices decodeRange(ByteBuffer source,VertexFormat format,PrimitiveTopology topology,int firstVertex,int count,
            double dx,double dy,double dz,FeatureVertices previous) {
        return decodeRange(source,format,topology,firstVertex,count,dx,dy,dz,previous,null);
    }
    /** Render-thread scratch only; published meshes and transforms never borrow this state. */
    static final class Translation {
        float x,y,z;
        final float originX,originY,originZ;
        Translation(int x,int y,int z){originX=x;originY=y;originZ=z;}
    }
    static FeatureVertices decodeRange(ByteBuffer source,VertexFormat format,PrimitiveTopology topology,int firstVertex,int count,
            double dx,double dy,double dz,FeatureVertices previous,Translation translation) {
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
        int indexCount=quads?count/4*6:count;
        boolean compatible=previous!=null&&previous.generatedIndexCount==indexCount&&previous.generatedQuadWinding==quads
                &&previous.positions.length==count*3&&previous.uv.length==(tex<0?0:count*2)
                &&previous.colors.length==count&&(col>=0||allEqual(previous.colors,-1));
        float[] p = compatible?previous.positions:new float[count*3];
        float[] uv = compatible?previous.uv:(tex < 0 ? new float[0] : new float[count*2]);
        int[] colors = compatible?previous.colors:new int[count];
        float tx=0,ty=0,tz=0;
        boolean normalize=!compatible&&translation!=null;
        if(translation!=null){translation.x=0;translation.y=0;translation.z=0;}
        int base=start;
        for (int i=0; i<count; i++) {
            int position=i*3;
            float x=(float)(data.getFloat(base+pos)+dx),y=(float)(data.getFloat(base+pos+4)+dy),z=(float)(data.getFloat(base+pos+8)+dz);
            if(!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(z))throw new IllegalArgumentException("Non-finite feature vertex");
            if(translation!=null&&i==0){
                tx=compatible?x-p[0]:x;ty=compatible?y-p[1]:y;tz=compatible?z-p[2]:z;
                if(!Float.isFinite(tx)||!Float.isFinite(ty)||!Float.isFinite(tz))tx=ty=tz=0;
            }
            if(normalize){
                float px=x-tx,py=y-ty,pz=z-tz;
                if(translatedPosition(px,x,tx,translation.originX)&&translatedPosition(py,y,ty,translation.originY)
                        &&translatedPosition(pz,z,tz,translation.originZ)){
                    p[position]=px;p[position+1]=py;p[position+2]=pz;
                }else {
                    // Normalize only if the final vertex positions remain bit-for-bit unchanged.
                    for(int at=0;at<position;at+=3){
                        p[at]=translate(p[at],tx);p[at+1]=translate(p[at+1],ty);p[at+2]=translate(p[at+2],tz);
                    }
                    p[position]=x;p[position+1]=y;p[position+2]=z;
                    normalize=false;tx=ty=tz=0;
                }
            }else if(!compatible||p!=previous.positions){
                p[position]=x;p[position+1]=y;p[position+2]=z;
            }else if(!translatedPosition(p[position],x,tx,translation==null?0:translation.originX)
                    ||!translatedPosition(p[position+1],y,ty,translation==null?0:translation.originY)
                    ||!translatedPosition(p[position+2],z,tz,translation==null?0:translation.originZ)){
                // Only exact translations survive. Bake the already checked prefix if a later vertex deforms.
                p=new float[p.length];
                for(int at=0;at<position;at+=3){
                    p[at]=translate(previous.positions[at],tx);p[at+1]=translate(previous.positions[at+1],ty);
                    p[at+2]=translate(previous.positions[at+2],tz);
                }
                p[position]=x;p[position+1]=y;p[position+2]=z;
                tx=ty=tz=0;
            }
            int color=col < 0 ? -1 : data.getInt(base+col);
            if(!compatible||colors[i]!=color){
                if(compatible&&colors==previous.colors)colors=Arrays.copyOf(colors,colors.length);
                colors[i]=color;
            }
            if (tex>=0) {
                float u=data.getFloat(base+tex),v=data.getFloat(base+tex+4);
                if (!Float.isFinite(u) || !Float.isFinite(v))
                    throw new IllegalArgumentException("Non-finite feature UV");
                int at=i*2;
                if(!compatible||Float.floatToIntBits(uv[at])!=Float.floatToIntBits(u)
                        ||Float.floatToIntBits(uv[at+1])!=Float.floatToIntBits(v)){
                    if(compatible&&uv==previous.uv)uv=Arrays.copyOf(uv,uv.length);
                    uv[at]=u;uv[at+1]=v;
                }
            }
            base+=stride;
        }
        int corners=quads?4:3;
        var light=PackedFeatureAttribute.decode(PackedFeatureAttribute.Kind.LIGHT,data,start,stride,lm,count,corners,compatible?previous.packedLight:null);
        var normals=PackedFeatureAttribute.decode(PackedFeatureAttribute.Kind.NORMAL,data,start,stride,norm,count,corners,compatible?previous.packedNormals:null);
        if(translation!=null){translation.x=tx;translation.y=ty;translation.z=tz;}
        if(compatible&&p==previous.positions&&uv==previous.uv&&light==previous.packedLight
                &&normals==previous.packedNormals&&colors==previous.colors)return previous;
        var decoded=new FeatureVertices(p,uv,light,normals,colors,indexCount,quads);
        if(compatible){
            decoded.materializedIndices=previous.materializedIndices;
            if(p==previous.positions)decoded.localBounds=previous.localBounds;
        }
        return decoded;
    }
    private static boolean translatedPosition(float previous,float current,float delta,float origin){
        return Float.floatToRawIntBits(translate(previous,delta))==Float.floatToRawIntBits(current)
                // Combining a section origin and translation must preserve the old world-position rounding too.
                &&Float.floatToRawIntBits(previous+(origin+delta))==Float.floatToRawIntBits(current+origin);
    }
    private static float translate(float value,float delta){return delta==0?value:value+delta;}
    /** The decoder keeps immutable channel owners on exact equality, including packed light and normals. */
    boolean sharesDecodedSurface(FeatureVertices other){
        return generatedIndexCount>=0&&generatedIndexCount==other.generatedIndexCount
                &&generatedQuadWinding==other.generatedQuadWinding&&positions.length==other.positions.length
                &&uv==other.uv&&colors==other.colors&&packedLight==other.packedLight&&packedNormals==other.packedNormals;
    }
    private static boolean allEqual(int[] values,int expected){
        for(int value:values)if(value!=expected)return false;
        return true;
    }
    private static int offset(VertexFormat format, String name, GpuFormat expected) {
        var e = format.getElement(name);
        if (e == null) return -1;
        if (e.format()!=expected) throw new IllegalArgumentException("Unsupported feature attribute " + e);
        return e.offset();
    }
    public long bytes() {
        // Charge lazy arrays up front as well as the packed payload retained after export.
        return 4L*((long)positions.length+uv.length+lightLength()+normalLength()+colors.length+indexCount())
                +(packedLight==null?0:packedLight.packedBytes()+packedNormals.packedBytes());
    }
    /** Payload charged to native residency, including source arrays and exported mesh attributes. */
    public long residentBytes(boolean atlas){
        long indexCount=indexCount();
        long sourceBytes=bytes()+(packedLight==null?0:4L*(lightLength()+normalLength()));
        if(atlas){
            // Remapping atlas UVs can split a shared vertex at a sprite seam. At most one per index.
            int valuesPerCorner=3+2+1+1+(lightLength()==0?0:2)+(normalLength()==0?0:3);
            sourceBytes+=4L*valuesPerCorner*indexCount;
        }else if(generatedQuadWinding&&indexCount/6<=MAX_CACHED_QUADS){
            // The native export may share quad indices while the public view owns a separate array.
            sourceBytes+=4L*indexCount;
        }
        return sourceBytes+8L*(indexCount/3);
    }
    public MeshAsset asset(long id, long material) {
        return asset(id,uniformMaterials(indexCount()/3,material));
    }
    public MeshAsset asset(long id,long material,PipelineSurface surface){
        int[] export=colors;
        if(surface.mode()==top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.OPAQUE){
            for(int i=0;i<colors.length;i++)if((colors[i]>>>24)!=255){
                if(export==colors)export=colors.clone();
                export[i]|=0xff000000;
            }
        }
        return asset(id,uniformMaterials(indexCount()/3,material),export);
    }
    static long[] uniformMaterials(int triangles,long material){
        int hash=31*Long.hashCode(material)+triangles;
        int slot=(hash^(hash>>>16))&(UNIFORM_MATERIALS.length()-1);
        boolean share=triangles>0&&triangles<=MAX_SHARED_TRIANGLES;
        if(share){
            var cached=UNIFORM_MATERIALS.get(slot);
            if(cached!=null&&cached.length==triangles&&cached[0]==material)return cached;
        }
        long[] values=new long[triangles];
        Arrays.fill(values,material);
        if(share)UNIFORM_MATERIALS.set(slot,values);
        return values;
    }
    // Internal geometry producers own these arrays; all accessors are read-only by convention.
    MeshAsset asset(long id,long[] materials) {
        return asset(id,materials,colors);
    }
    private MeshAsset asset(long id,long[] materials,int[] exportColors){
        return MeshAsset.adoptImmutableArrays(id,positions,packedNormals==null?normals:packedNormals.immutableMeshValues(),
                uv,packedLight==null?light:packedLight.immutableMeshValues(),exportColors,immutableMeshIndices(),materials);
    }
    private int[] immutableMeshIndices(){
        if(!generatedQuadWinding || generatedIndexCount/6>MAX_CACHED_QUADS)return indices();
        int quads=generatedIndexCount/6;
        var shared=QUAD_INDICES.get(quads);
        if(shared!=null)return shared;
        shared=new int[generatedIndexCount];
        for(int q=0;q<quads;q++)for(int c=0;c<6;c++)shared[q*6+c]=q*4+QUAD_WINDING[c];
        QUAD_INDICES.set(quads,shared);
        return shared;
    }
    public int indexCount(){return generatedIndexCount<0?indices.length:generatedIndexCount;}
    /** Exact-content lookup hash for immutable data, without expanding packed channels or implicit indices. */
    public int captureHash(){
        if(!captureHashed){
            int hash=Arrays.hashCode(positions);
            hash=31*hash+Arrays.hashCode(uv);hash=31*hash+Arrays.hashCode(colors);
            hash=31*hash+(packedLight==null?Arrays.hashCode(light):packedLight.valueHash());
            hash=31*hash+(packedNormals==null?Arrays.hashCode(normals):packedNormals.valueHash());
            hash=31*hash+indexContentHash();
            captureHash=hash;captureHashed=true;
        }
        return captureHash;
    }
    private int indexContentHash(){
        if(generatedIndexCount<0)return Arrays.hashCode(indices);
        int hash=1;
        if(generatedQuadWinding){
            for(int quad=0;quad<generatedIndexCount/6;quad++)
                for(int corner:QUAD_WINDING)hash=31*hash+quad*4+corner;
        }else for(int index=0;index<generatedIndexCount;index++)hash=31*hash+index;
        return hash;
    }
    public boolean same(FeatureVertices other) {
        if (!sameRtxptContent(other)) return false;
        if (packedLight != null && other.packedLight != null) return packedLight.same(other.packedLight);
        return Arrays.equals(light(), other.light());
    }
    /** Affine motion maps corresponding vertices; tint, UV and lighting do not move them. */
    public boolean sameMotionGeometry(FeatureVertices other){
        if(this==other)return true;
        if(!Arrays.equals(positions,other.positions))return false;
        if(generatedIndexCount>=0&&other.generatedIndexCount>=0)
            return generatedIndexCount==other.generatedIndexCount&&generatedQuadWinding==other.generatedQuadWinding;
        return Arrays.equals(indices(),other.indices());
    }
    /** Geometry/color comparison; native-lighting baseline coordinates are compared separately by same(). */
    public boolean sameRtxptContent(FeatureVertices other) {
        if(this==other)return true;
        if(other==null||!Arrays.equals(positions,other.positions)||!Arrays.equals(uv,other.uv)
                ||!Arrays.equals(colors,other.colors))return false;
        if(packedNormals!=null&&other.packedNormals!=null){if(!packedNormals.same(other.packedNormals))return false;}
        else if(!Arrays.equals(normals(),other.normals()))return false;
        if(generatedIndexCount>=0&&other.generatedIndexCount>=0)
            return generatedIndexCount==other.generatedIndexCount&&generatedQuadWinding==other.generatedQuadWinding;
        return Arrays.equals(indices(),other.indices());
    }
    @Override public boolean equals(Object value){
        if(this==value)return true;
        if(!(value instanceof FeatureVertices other))return false;
        return positions==other.positions&&uv==other.uv&&light==other.light&&normals==other.normals
                &&packedLight==other.packedLight&&packedNormals==other.packedNormals&&colors==other.colors&&indices==other.indices;
    }
    @Override public int hashCode(){
        int result=java.util.Objects.hashCode(positions);
        result=31*result+java.util.Objects.hashCode(uv);result=31*result+java.util.Objects.hashCode(packedLight==null?light:packedLight);
        result=31*result+java.util.Objects.hashCode(packedNormals==null?normals:packedNormals);result=31*result+java.util.Objects.hashCode(colors);
        return 31*result+java.util.Objects.hashCode(indices);
    }
    @Override public String toString(){
        return "FeatureVertices[vertices="+colors.length+", lightFloats="+lightLength()+", normalFloats="+normalLength()
                +", indices="+indexCount()+"]";
    }
}
