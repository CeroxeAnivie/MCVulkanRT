package top.ceroxe.mcvulkanrt.bridge;

/** Photographic controls shared by the sensor, optical stop and settings screen. */
public final class CameraExposure {
    private static final float[] F_STOPS = {1.4f, 2, 2.8f, 4, 5.6f, 8, 11, 16};
    private static final int[] RECIPROCALS = {1000, 500, 250, 125, 60, 30, 15, 8, 4, 2, 1};

    private CameraExposure() {}
    // A sheltered camera can open up for practical lights. A moonlit exterior must
    // not get the same exposure simply because the sun is below the horizon.
    static float printGain(float skyAccess,float daylight){
        float sky=Math.clamp(skyAccess,0,1);
        float ambient=3.65f+(1.47f-3.65f)*sky*sky*(3-2*sky);
        return ambient+(1.09f-ambient)*Math.clamp(daylight,0,1);
    }
    public static float aperture(int index) { return F_STOPS[index]; }
    public static int shutterDenominator(int index) { return RECIPROCALS[index]; }
    public static int iso(int index) { return 100 << index; }
    public static float compensation(int index) { return (index - 6) * .5f; }
}
