package top.ceroxe.mcvulkanrt.bridge;

/** Stable provenance bits for Minecraft chunk snapshot admission. */
final class TerrainIngressSource {
    static final int PACKET = 1;
    static final int FRUSTUM_DISCOVERY = 1 << 1;
    static final int DEFERRED_PACKET = 1 << 2;
    static final int UNKNOWN = 1 << 3;

    private TerrainIngressSource() {
    }
}
