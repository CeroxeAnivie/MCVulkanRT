package top.ceroxe.mcvulkanrt.integration.snapshot;

/**
 * Pre-capture G6/G7 admission verdict. A semantic blocker is persistent until a new authority
 * event wakes the Section; it must never be converted into timed capture backpressure.
 */
public enum RtSectionCaptureAdmission {
    CAPTURE_REQUIRED(false, false),
    /**
     * The live owner proved that the Section contains only air.
     *
     * <p>G7 may close this as a local no-op only when no asset identity has ever been
     * published for the exact Section generation. A previously published identity must still
     * take the normal capture/compiler path so G8 receives an exact mesh/instance removal.</p>
     */
    EMPTY_SECTION(false, false),
    NOT_READY(false, true),
    AWAITING_AUTHORITY_DRAIN(false, true),
    BLOCKED_RESOURCE_GENERATION(true, false),
    BLOCKED_FLUID_ASSETS(true, false),
    BLOCKED_AMBIENT_OCCLUSION(true, false),
    BLOCKED_ANIMATION_CLOCK(true, false),
    BLOCKED_ORIGIN_PRECISION(true, false),
    INVALID_SOURCE(false, false),
    SOURCE_FAILURE(false, false);

    private final boolean blocked;
    private final boolean retryable;

    RtSectionCaptureAdmission(boolean blocked, boolean retryable) {
        this.blocked = blocked;
        this.retryable = retryable;
    }

    public boolean blocked() {
        return blocked;
    }

    public boolean retryable() {
        return retryable;
    }
}
