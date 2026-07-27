package top.ceroxe.mcvulkanrt.integration.asset;

/** Requirement bits derived from detached model assets; no live Minecraft owner is retained. */
public final class RtSectionAssetRequirements {
    public static final int AMBIENT_OCCLUSION = 1;
    public static final int ANIMATION_CLOCK = 1 << 1;

    private static final int KNOWN_MASK = AMBIENT_OCCLUSION | ANIMATION_CLOCK;

    private RtSectionAssetRequirements() {
    }

    public static boolean requiresAmbientOcclusion(int mask) {
        requireKnown(mask);
        return (mask & AMBIENT_OCCLUSION) != 0;
    }

    public static boolean requiresAnimationClock(int mask) {
        requireKnown(mask);
        return (mask & ANIMATION_CLOCK) != 0;
    }

    static int requireKnown(int mask) {
        if ((mask & ~KNOWN_MASK) != 0) {
            throw new IllegalArgumentException("unknown Section asset requirement bit");
        }
        return mask;
    }
}
