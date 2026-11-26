package top.ceroxe.mcvulkanrt.bridge;

import java.util.BitSet;

/** Compile-owned emissive-only surface metadata; raster color stays with Minecraft. */
public final class TerrainSurfaceFlags {
    private TerrainSurfaceFlags() {}
    public static final long EMISSIVE_MATERIAL=0;
    public interface Writer { void mcvulkanrt$emissiveVertices(int first,int count); }
    public interface Mesh {
        void mcvulkanrt$emissiveVertices(BitSet vertices);
        BitSet mcvulkanrt$takeEmissiveVertices();
    }
}
