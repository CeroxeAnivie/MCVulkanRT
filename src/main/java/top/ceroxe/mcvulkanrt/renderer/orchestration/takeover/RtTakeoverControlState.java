package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

/**
 * The state boundary for Minecraft-to-RT world takeover.
 *
 * <p>This object intentionally groups the foreground epoch, both visual
 * stability histories, and smoke-only evidence recorders. They describe one
 * ownership transition and must reset together at a world boundary. Vulkan
 * resources and presentation images remain outside this class.</p>
 */
public final class RtTakeoverControlState {
    private final RtTakeoverTelemetry telemetry = new RtTakeoverTelemetry();
    private final RtTakeoverFlightRecorder flightRecorder = new RtTakeoverFlightRecorder();
    private final RtForegroundSectionEpoch foregroundEpoch = new RtForegroundSectionEpoch();
    private final RtVisualStabilityTracker postVanillaStability;
    private final RtVisualStabilityTracker replacementStability;

    public RtTakeoverControlState(int requiredStableFrames, int maxTransientUnreadyFrames) {
        postVanillaStability = new RtVisualStabilityTracker(
                requiredStableFrames, maxTransientUnreadyFrames
        );
        replacementStability = new RtVisualStabilityTracker(
                requiredStableFrames, maxTransientUnreadyFrames
        );
    }

    public RtTakeoverTelemetry telemetry() {
        return telemetry;
    }

    public RtTakeoverFlightRecorder flightRecorder() {
        return flightRecorder;
    }

    public RtForegroundSectionEpoch foregroundEpoch() {
        return foregroundEpoch;
    }

    public RtVisualStabilityTracker postVanillaStability() {
        return postVanillaStability;
    }

    public RtVisualStabilityTracker replacementStability() {
        return replacementStability;
    }

    /** Starts a new world handoff without leaking any prior visual history. */
    public void resetForWorld(long dispatchesBeforeWorld) {
        foregroundEpoch.reset();
        postVanillaStability.resetHard();
        replacementStability.resetHard();
        telemetry.beginWorld(dispatchesBeforeWorld);
        flightRecorder.reset();
    }
}
