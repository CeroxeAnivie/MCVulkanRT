package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Owned native normals only; the shadow shader does not use tangents or replacement topology. */
public final class TerrainVertexFrames {
    public interface Builder { void mcvulkanrt$captureTerrainNormals(); }
    public interface Mesh {
        void mcvulkanrt$normals(Capture normals);
        Capture mcvulkanrt$takeNormals();
    }
    public static final TerrainVertexFrames EMPTY = new TerrainVertexFrames(null);
    private final float[] normals;
    private final byte[] codes;
    private final int[] palette;
    private final int vertexCount;
    private TerrainVertexFrames(float[] normals) {
        this.normals = normals; codes = null; palette = null;
        vertexCount = normals == null ? 0 : normals.length / 3;
    }
    private TerrainVertexFrames(byte[] codes, int[] palette, int vertexCount) {
        this.normals = null; this.codes = codes; this.palette = palette; this.vertexCount = vertexCount;
    }

    /** Ownership transfers from MeshData. The captured float values are never changed. */
    static TerrainVertexFrames borrow(float[] captured, ByteBuffer vertices, int count, boolean sequentialQuads) {
        return borrow(captured, vertices, count, sequentialQuads, 28);
    }
    private static TerrainVertexFrames borrow(float[] captured, ByteBuffer vertices, int count, boolean sequentialQuads, int stride) {
        if (!ComponentTiming.ENABLED) return borrowUntimed(captured, vertices, count, sequentialQuads, stride);
        long started = ComponentTiming.start();
        var result = borrowUntimed(captured, vertices, count, sequentialQuads, stride);
        ComponentTiming.end("normals.convert", started);
        ComponentTiming.count("normals.convert.meshes", 1);
        ComponentTiming.count("normals.convert.vertices", count);
        ComponentTiming.count("normals.convert.retainedBytes", result.bytes());
        if (!result.hasAuthoredNormals()) ComponentTiming.count("normals.convert.payloadsOmitted", 1);
        return result;
    }

    private static TerrainVertexFrames borrowUntimed(float[] captured, ByteBuffer vertices, int count, boolean sequentialQuads, int stride) {
        if (captured == null) return EMPTY;
        if (captured.length != Math.multiplyExact(count, 3)) throw new IllegalArgumentException("Invalid native normal count");
        // Prove the native normal equals geometry before omitting 12 bytes/vertex.
        // Arbitrary topology and non-axis/smooth authored normals retain their data.
        if (sequentialQuads && count % 4 == 0) {
            boolean redundant = true;
            for (int first = 0; first < count; first += 4) {
                if (!geometricAxisQuad(captured, vertices, first, stride)) { redundant = false; break; }
            }
            if (redundant) return EMPTY;
        }
        return new TerrainVertexFrames(captured);
    }

    private static boolean geometricAxisQuad(float[] n, ByteBuffer vertices, int first, int stride) {
        int p = first * 3, axis = -1;
        float nx = 0, ny = 0, nz = 0;
        for (int vertex = 0; vertex < 4; vertex++) {
            int i = p + vertex * 3;
            float x = n[i], y = n[i + 1], z = n[i + 2];
            if (x == 0 && y == 0 && z == 0) continue; // Missing normal uses geometry.
            if (axis < 0) {
                axis = (x == 1 || x == -1) && y == 0 && z == 0 ? 0
                        : (y == 1 || y == -1) && x == 0 && z == 0 ? 1
                        : (z == 1 || z == -1) && x == 0 && y == 0 ? 2 : -1;
                if (axis < 0) return false;
                nx = x; ny = y; nz = z;
            } else if (x != nx || y != ny || z != nz) return false;
        }
        if (axis < 0) return true;
        return planarQuad(vertices, first, axis, stride);
    }

    private static boolean planarQuad(ByteBuffer vertices, int first, int axis, int stride) {
        float plane = vertices.getFloat(first * stride + axis * 4);
        for (int vertex = 1; vertex < 4; vertex++)
            if (vertices.getFloat((first + vertex) * stride + axis * 4) != plane) return false;
        int a = (axis + 1) % 3, b = (axis + 2) % 3;
        return nondegenerate(vertices, first, first + 1, first + 2, a, b, stride)
                && nondegenerate(vertices, first + 2, first + 3, first, a, b, stride);
    }
    private static boolean nondegenerate(ByteBuffer vertices, int i, int j, int k, int a, int b, int stride) {
        double x = vertices.getFloat(i * stride + a * 4), y = vertices.getFloat(i * stride + b * 4);
        double area = (vertices.getFloat(j * stride + a * 4) - x) * (vertices.getFloat(k * stride + b * 4) - y)
                - (vertices.getFloat(j * stride + b * 4) - y) * (vertices.getFloat(k * stride + a * 4) - x);
        return Double.isFinite(area) && area != 0;
    }
    public boolean hasAuthoredNormals() { return normals != null || codes != null; }
    boolean sameEncoding(TerrainVertexFrames other){
        return this==other||(vertexCount==other.vertexCount&&Arrays.equals(codes,other.codes)
                &&Arrays.equals(palette,other.palette)&&TerrainMesh.sameFloats(normals,other.normals));
    }
    public long bytes() { return normals != null ? normals.length * 4L
            : codes == null ? 0 : codes.length + (long)palette.length * 4; }
    public float normal(int vertex, int axis) {
        return normals != null ? normals[vertex * 3 + axis]
                : Capture.component(vertex < codes.length ? Byte.toUnsignedInt(codes[vertex]) : 0, palette, axis);
    }
    public MeshAsset adoptMesh(long id,float[] positions,float[] uv,float[] light,int[] colors,int[] indices,long[] materials) {
        return adoptMesh(id,positions,uv,light,colors,IntBuffer.wrap(indices).asReadOnlyBuffer(),
                LongBuffer.wrap(materials).asReadOnlyBuffer());
    }

    public MeshAsset adoptMesh(long id,float[] positions,float[] uv,float[] light,int[] colors,
            IntBuffer indices,LongBuffer materials) {
        return adoptMeshViews(id,positions,uv,light,colors,immutableCopy(indices),immutableCopy(materials));
    }

    static IntBuffer immutableCopy(IntBuffer input) {
        int[] copy = new int[input.remaining()];
        input.duplicate().get(copy);
        return IntBuffer.wrap(copy).asReadOnlyBuffer();
    }

    static LongBuffer immutableCopy(LongBuffer input) {
        long[] copy = new long[input.remaining()];
        input.duplicate().get(copy);
        return LongBuffer.wrap(copy).asReadOnlyBuffer();
    }

    /** Transfers channels whose backing storage stays immutable for the entire mesh lifetime. */
    public MeshAsset adoptMeshViews(long id,float[] positions,float[] uv,float[] light,int[] colors,
            IntBuffer indices,LongBuffer materials) {
        float[] exported = normals;
        // Compilation keeps the exact dictionary representation. Only a mesh
        // actually selected for RT needs its API-owned float channel once.
        if (codes != null) {
            exported = new float[Math.multiplyExact(vertexCount,3)];
            for (int vertex=0;vertex<codes.length;vertex++) Capture.unpack(Byte.toUnsignedInt(codes[vertex]),palette,exported,vertex);
        }
        return MeshAsset.adoptImmutableViews(id,positions,exported==null?EMPTY_NORMALS:exported,uv,light,colors,
                indices,materials);
    }
    private static final float[] EMPTY_NORMALS = new float[0];

    /** Capture MC's final floats directly; no quantization or repeated normalization. */
    public static final class Capture {
        private static final byte[] EMPTY_CODES = new byte[0];
        private byte[] directions = EMPTY_CODES;
        private float[] values;
        private int[] palette = EMPTY_PALETTE;
        private int paletteSize;
        private int lastX, lastY, lastZ, lastCode = -1;
        private int highest = -1;
        private static final int[] EMPTY_PALETTE = new int[0];
        private static final int CUSTOM_BASE = 64, MAX_CUSTOM = 256 - CUSTOM_BASE;

        // Zero and the six signed axes cover ordinary block normals. Keep
        // arbitrary floats verbatim, including signed zero in authored data.
        private static int direction(float x, float y, float z) {
            int a=Float.floatToRawIntBits(x), b=Float.floatToRawIntBits(y), c=Float.floatToRawIntBits(z);
            // Native rotations commonly produce -0.0 on the unused axes.
            // Store their signs too, rather than expanding the entire builder
            // to floats after its first ordinary signed-zero axis normal.
            int ax = a & 0x7fffffff, by = b & 0x7fffffff, cz = c & 0x7fffffff;
            int code;
            if ((ax | by | cz) == 0) code = 0;
            else if ((by | cz) == 0 && (x == 1 || x == -1)) code = x == 1 ? 1 : 2;
            else if ((ax | cz) == 0 && (y == 1 || y == -1)) code = y == 1 ? 3 : 4;
            else if ((ax | by) == 0 && (z == 1 || z == -1)) code = z == 1 ? 5 : 6;
            else return -1;
            return code | (ax == 0 && a < 0 ? 8 : 0) | (by == 0 && b < 0 ? 16 : 0)
                    | (cz == 0 && c < 0 ? 32 : 0);
        }
        private static float component(int code, int[] palette, int axis) {
            if (code >= CUSTOM_BASE) return Float.intBitsToFloat(palette[(code-CUSTOM_BASE)*3+axis]);
            int direction = code & 7;
            if (direction != 0 && (direction-1)/2 == axis) return (direction & 1) == 1 ? 1f : -1f;
            return (code & (8 << axis)) != 0 ? -0f : 0f;
        }
        private static void unpack(int code, int[] palette, float[] output, int vertex) {
            int offset = vertex * 3;
            for (int axis=0;axis<3;axis++) output[offset+axis] = component(code,palette,axis);
        }
        private int code(float x, float y, float z) {
            int axis = direction(x,y,z);
            if (axis >= 0) return axis;
            int a=Float.floatToRawIntBits(x), b=Float.floatToRawIntBits(y), c=Float.floatToRawIntBits(z);
            if (lastCode >= CUSTOM_BASE && a==lastX && b==lastY && c==lastZ) return lastCode;
            for (int entry=0;entry<paletteSize;entry++) {
                int at=entry*3;
                if (palette[at]==a && palette[at+1]==b && palette[at+2]==c)
                    return remember(a,b,c,CUSTOM_BASE+entry);
            }
            if (paletteSize==MAX_CUSTOM) return -1;
            int at=paletteSize*3;
            if (at+3>palette.length) palette=Arrays.copyOf(palette,Math.min(MAX_CUSTOM*3,Math.max(48,palette.length*2)));
            palette[at]=a; palette[at+1]=b; palette[at+2]=c;
            return remember(a,b,c,CUSTOM_BASE+paletteSize++);
        }
        private int remember(int x,int y,int z,int code) {
            lastX=x; lastY=y; lastZ=z; lastCode=code; return code;
        }
        public void vertex(int vertex, float x, float y, float z) {
            if (vertex < 0) throw new IllegalArgumentException("Negative native vertex");
            int count = Math.addExact(vertex, 1);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) x = y = z = 0;
            if (values == null) {
                int code = code(x,y,z);
                if (code >= 0) {
                    if (code != 0 || vertex < directions.length) {
                        if (count > directions.length)
                            directions = Arrays.copyOf(directions, Math.max(count, Math.max(256, directions.length * 2)));
                        directions[vertex] = (byte)code;
                    }
                    highest = Math.max(highest, vertex);
                    return;
                }
                values = new float[Math.multiplyExact(Math.max(count, Math.max(256, directions.length)), 3)];
                for(int i=0;i<Math.min(highest+1,directions.length);i++) unpack(Byte.toUnsignedInt(directions[i]),palette,values,i);
                directions = EMPTY_CODES;
            }
            int end = Math.multiplyExact(count, 3);
            if (end > values.length) values = Arrays.copyOf(values, Math.max(end, values.length * 2));
            int offset = end - 3;
            values[offset] = x; values[offset + 1] = y; values[offset + 2] = z;
            highest = Math.max(highest, vertex);
        }
        TerrainVertexFrames finishTerrain(float[] positions,int count,boolean sequentialQuads){
            requireCount(count);
            if(values==null&&sequentialQuads&&count%4==0){
                boolean redundant=true;
                for(int base=0;base<count&&redundant;base+=4){
                    int code=0;
                    for(int vertex=base;vertex<base+4;vertex++){
                        int stored=vertex<directions.length?Byte.toUnsignedInt(directions[vertex]):0;
                        if(stored>=CUSTOM_BASE){redundant=false;break;}
                        int current=stored&7;if(current==0)continue;
                        if(code!=0&&current!=code){redundant=false;break;}code=current;
                    }
                    if(code!=0){
                        int axis=(code-1)/2;float plane=positions[base*3+axis];
                        for(int vertex=base+1;vertex<base+4;vertex++)if(positions[vertex*3+axis]!=plane)redundant=false;
                        int a=(axis+1)%3,b=(axis+2)%3;
                        redundant&=nondegenerate(positions,base,base+1,base+2,a,b)
                                &&nondegenerate(positions,base+2,base+3,base,a,b);
                    }
                }
                if(redundant){reset();return EMPTY;}
            }
            if(values!=null)return new TerrainVertexFrames(finish(count));
            var packed=directions.length<=count?directions:Arrays.copyOf(directions,count);
            var dictionary=palette.length==paletteSize*3?palette:Arrays.copyOf(palette,paletteSize*3);
            var result=new TerrainVertexFrames(packed,dictionary,count);reset();return result;
        }
        private static boolean nondegenerate(float[] vertices,int i,int j,int k,int a,int b){
            double x=vertices[i*3+a],y=vertices[i*3+b];
            double area=(vertices[j*3+a]-x)*(vertices[k*3+b]-y)-(vertices[j*3+b]-y)*(vertices[k*3+a]-x);
            return Double.isFinite(area)&&area!=0;
        }
        TerrainVertexFrames finishTerrain(ByteBuffer vertices, int count, boolean sequentialQuads) {
            return finishTerrain(vertices, count, sequentialQuads, 28);
        }
        TerrainVertexFrames finishTerrain(ByteBuffer vertices, int count, boolean sequentialQuads, int stride) {
            requireCount(count);
            if (values == null && sequentialQuads && count % 4 == 0) {
                boolean redundant = true;
                for (int base=0;base<count&&redundant;base+=4) {
                    int code=0;
                    for(int v=base;v<base+4;v++) {
                        int stored=v<directions.length?Byte.toUnsignedInt(directions[v]):0;
                        if(stored>=CUSTOM_BASE){redundant=false;break;}
                        int current=stored&7;
                        if(current==0)continue;
                        if(code!=0&&current!=code){redundant=false;break;}
                        code=current;
                    }
                    if (code!=0&&!planarQuad(vertices,base,(code-1)/2,stride)) redundant=false;
                }
                if(redundant){reset();return EMPTY;}
            }
            if (values != null) return borrow(finish(count), vertices, count, sequentialQuads, stride);
            var packed = directions.length <= count ? directions : Arrays.copyOf(directions,count);
            var dictionary = palette.length == paletteSize*3 ? palette : Arrays.copyOf(palette,paletteSize*3);
            var result = new TerrainVertexFrames(packed,dictionary,count);
            reset(); return result;
        }
        /** Produce the exact float payload only for consumers that actually need it. */
        public float[] finish(int vertexCount) {
            requireCount(vertexCount);
            int length = Math.multiplyExact(vertexCount, 3);
            float[] result;
            if (values != null) result = values.length == length ? values : Arrays.copyOf(values, length);
            else {
                result = new float[length];
                for (int i=0;i<Math.min(highest+1,directions.length);i++) unpack(Byte.toUnsignedInt(directions[i]),palette,result,i);
            }
            reset();return result;
        }
        private void requireCount(int count){if(count<=highest)throw new IllegalArgumentException("Captured normal exceeds native vertex count");}
        private void reset(){values=null;directions=EMPTY_CODES;palette=EMPTY_PALETTE;paletteSize=0;lastCode=-1;highest=-1;}
    }
}
