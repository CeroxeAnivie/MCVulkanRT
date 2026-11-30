package top.ceroxe.mcvulkanrt.bridge;

/** Couples the continuous fixture sweep to the existing world-point trace. */
public final class DielectricSweepProbe {
    // Track the center of the yellow concrete receiver at (-628, 68, 240).
    // The previous point was on the water/receiver boundary, so its projected
    // photon sample could not establish whether the receiver itself was targeted.
    private static final double POOL_TARGET_X = -627.5;
    private static final double POOL_TARGET_Y = 68.5;
    private static final double POOL_TARGET_Z = 240.5;
    private static boolean poolTargetSet;

    private DielectricSweepProbe() {}

    public static boolean enabled() { return DielectricProbe.TRACKS_MOTION; }

    public static void frame(String fixture, int index) {
        if (!DielectricProbe.TRACKS_MOTION) return;
        if (!poolTargetSet && fixture.startsWith("pool-")) {
            // Keep the environment target for the optical comparisons. Both the
            // native trace and the host readback must follow that same point.
            if (fixture.equals("pool-up") || fixture.equals("pool-up-night") || fixture.equals("pool-up-angle")
                    || fixture.equals("pool-up-critical") || fixture.equals("pool-up-critical-night")
                    || fixture.equals("pool-up-open") || fixture.equals("pool-up-layered")) {
                DielectricProbe.clearMotionTarget();
            } else if (fixture.equals("pool-side") || fixture.equals("pool-reload")) {
                DielectricProbe.motionTarget(-614.5, 72.5, 241.5);
            } else if (fixture.equals("pool-flow")) {
                DielectricProbe.motionTarget(-637.5, 73.5, 240.5);
            } else if (fixture.equals("pool-waterlogged")) {
                DielectricProbe.motionTarget(-614.5, 74.5, 240.5);
            } else if (fixture.equals("pool-top") || fixture.equals("pool-top-open")) {
                DielectricProbe.motionTarget(-619.0495, 68.5, 234.9364);
            } else {
                DielectricProbe.motionTarget(POOL_TARGET_X, POOL_TARGET_Y, POOL_TARGET_Z);
            }
            poolTargetSet = true;
        }
        DielectricProbe.motionPhase(fixture + "-" + index);
    }

    public static void clear() {
        if (!DielectricProbe.TRACKS_MOTION) return;
        DielectricProbe.motionPhase(null);
        DielectricProbe.clearMotionTarget();
        poolTargetSet = false;
    }
}
