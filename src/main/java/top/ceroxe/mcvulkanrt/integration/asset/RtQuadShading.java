package top.ceroxe.mcvulkanrt.integration.asset;

/** Reused per-quad light/AO handoff; no object is allocated in either mesh pass. */
final class RtQuadShading {
    final int[] packedLight = new int[4];
    final int[] colorArgb = new int[4];

    void uniform(int light, int color) {
        java.util.Arrays.fill(packedLight, light);
        java.util.Arrays.fill(colorArgb, color);
    }
}
