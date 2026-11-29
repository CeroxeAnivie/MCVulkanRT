package top.ceroxe.mcvulkanrt.bridge;

import java.util.BitSet;

/** Compile-owned surface metadata for exporting the terrain ray scene. */
public final class TerrainSurfaceFlags {
    private TerrainSurfaceFlags() {}
    public static final long EMISSIVE_MATERIAL=0;
    public interface Writer {
        void mcvulkanrt$emissiveVertices(int first,int count);
        void mcvulkanrt$rasterOnlyQuads(int first,int count);
    }
    public interface Mesh {
        void mcvulkanrt$emissiveVertices(BitSet vertices);
        BitSet mcvulkanrt$takeEmissiveVertices();
        void mcvulkanrt$rasterOnlyQuads(BitSet quads);
        BitSet mcvulkanrt$takeRasterOnlyQuads();
    }
}
