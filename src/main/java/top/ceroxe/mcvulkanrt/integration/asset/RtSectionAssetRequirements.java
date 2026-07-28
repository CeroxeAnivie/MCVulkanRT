package top.ceroxe.mcvulkanrt.integration.asset;

/** Requirement bits derived from detached model assets; no live Minecraft owner is retained. */
public final class RtSectionAssetRequirements {
    public static final int AMBIENT_OCCLUSION = 1;

    private static final int KNOWN_MASK = AMBIENT_OCCLUSION;

    private RtSectionAssetRequirements() {
    }

    public static boolean requiresAmbientOcclusion(int mask) {
        requireKnown(mask);
        return (mask & AMBIENT_OCCLUSION) != 0;
    }

    static int requireKnown(int mask) {
        if ((mask & ~KNOWN_MASK) != 0) {
            throw new IllegalArgumentException("unknown Section asset requirement bit");
        }
        return mask;
    }
}
