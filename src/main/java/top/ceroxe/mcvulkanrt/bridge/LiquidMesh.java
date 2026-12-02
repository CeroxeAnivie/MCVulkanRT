package top.ceroxe.mcvulkanrt.bridge;

/** Immutable native outward triangles. Packed tint/light retain the original fluid appearance. */
public record LiquidMesh(float[] vertices, boolean hasEmissive, boolean hasRefractive, LiquidFootprint footprint) {
    static final int VOLUME_POSITION=14;
    LiquidMesh(float[] vertices,boolean hasEmissive,boolean hasRefractive){
        this(vertices,hasEmissive,hasRefractive,LiquidFootprint.fromVertices(vertices));
    }
    public static final int STRIDE_FLOATS=19;
    public static final LiquidMesh EMPTY=new LiquidMesh(new float[0],false,false);
    public int vertexCount(){return vertices.length/STRIDE_FLOATS;}
    public interface Owner {
        default LiquidMesh mcvulkanrt$liquid(){return EMPTY;}
        default void mcvulkanrt$liquid(LiquidMesh mesh){}
    }
}
