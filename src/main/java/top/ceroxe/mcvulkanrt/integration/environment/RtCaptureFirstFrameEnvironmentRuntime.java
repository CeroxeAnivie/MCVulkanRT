package top.ceroxe.mcvulkanrt.integration.environment;

import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

/**
 * Process owner for capture-first frame-environment snapshots.
 *
 * <p>The new route observes the {@code LevelExtractor.setLevel} boundary directly. It therefore
 * does not need the historical authority queue, registry, snapshot factory, or per-tick callback
 * graph merely to publish camera, sky, fog, lightmap, and weather inputs.</p>
 */
public final class RtCaptureFirstFrameEnvironmentRuntime {
    private static final boolean ENABLED =
            RtClientRuntimeProfile.current() != RtClientRuntimeProfile.CAPTURE_ONLY;
    private static long transitionToken;
    private static long levelEpoch;

    private RtCaptureFirstFrameEnvironmentRuntime() {
    }

    /** Applies one complete level transition before the next extraction can publish a frame. */
    public static synchronized void levelChanged(boolean active) {
        if (!ENABLED) return;
        RtFrameEnvironmentOwner owner = owner();
        try {
            transitionToken = Math.incrementExact(transitionToken);
            levelEpoch = Math.incrementExact(levelEpoch);
            owner.observeLevelTransition(transitionToken);
            owner.applyLevelTransition(transitionToken, levelEpoch, active);
        } catch (ArithmeticException exhausted) {
            owner.markExternalFailure(exhausted);
            throw new IllegalStateException("capture-first environment epoch exhausted", exhausted);
        }
    }

    public static RtFrameEnvironmentCapture beginCapture() {
        return ENABLED ? owner().beginCapture() : null;
    }

    public static RtFrameEnvironmentSnapshot latestSnapshot() {
        return ENABLED ? owner().latestSnapshot() : null;
    }

    public static void reportAfterCapture() {
        if (ENABLED) RtFrameEnvironmentReporter.reportAfterCapture(owner());
    }

    public static void reportFinal() {
        if (ENABLED) RtFrameEnvironmentReporter.reportFinal(owner().gateSnapshot());
    }

    public static void markFailure(Throwable failure) {
        if (ENABLED) owner().markExternalFailure(failure);
    }

    public static void close() {
        if (!ENABLED) return;
        RtFrameEnvironmentOwner owner = owner();
        if (!owner.gateSnapshot().closed()) {
            reportFinal();
            owner.close();
        }
    }

    private static RtFrameEnvironmentOwner owner() {
        return OwnerHolder.INSTANCE;
    }

    /** Prevents G0-G4 class loading from materializing a G5/G6-only retained owner. */
    private static final class OwnerHolder {
        private static final RtFrameEnvironmentOwner INSTANCE = new RtFrameEnvironmentOwner();

        private OwnerHolder() {
        }
    }
}
