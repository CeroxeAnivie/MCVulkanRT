package top.ceroxe.mcvulkanrt.terrain;

/** Tells extraction whether the shared terrain graph is ready for occlusion queries. */
public interface TerrainVisibility {
    boolean mcvulkanrt$matchesCamera(double x, double y, double z);
}
