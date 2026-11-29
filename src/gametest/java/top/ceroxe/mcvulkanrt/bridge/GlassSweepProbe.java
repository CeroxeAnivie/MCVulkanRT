package top.ceroxe.mcvulkanrt.bridge;

/** Couples the continuous fixture sweep to the existing world-point trace. */
public final class GlassSweepProbe {
    private GlassSweepProbe() {}

    public static void frame(int index) {
        if (DielectricProbe.TRACKS_MOTION) DielectricProbe.motionPhase("glass-" + index);
    }

    public static void clear() {
        if (DielectricProbe.TRACKS_MOTION) DielectricProbe.motionPhase(null);
    }
}
