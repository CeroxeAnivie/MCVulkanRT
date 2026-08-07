package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Reused adapter scratch; no Minecraft object reference crosses the final-vertex boundary. */
public final class RtMovingBlockQuadScratch {
    final float[] positions = new float[12];
    final float[] normal = new float[3];
    final float[] uvs = new float[8];
    final int[] colors = new int[4];
    final int[] lights = new int[4];
    int spriteId;
    int layer;
    int direction;
    int overlay;

    void requireValid() {
        if (spriteId < 0 || layer < 0 || direction < 0 || direction >= 6) {
            throw new IllegalArgumentException("invalid moving-block quad identity");
        }
        for (float value : positions) requireFinite(value);
        for (float value : normal) requireFinite(value);
        for (float value : uvs) requireFinite(value);
    }

    private static void requireFinite(float value) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException("non-finite moving-block quad");
    }
}
