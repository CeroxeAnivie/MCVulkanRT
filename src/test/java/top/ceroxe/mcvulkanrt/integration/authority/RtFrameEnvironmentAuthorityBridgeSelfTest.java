package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentCapture;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentGateSnapshot;

/** Verifies that G2 drain, G3 epoch ownership, and the G11 environment token converge together. */
public final class RtFrameEnvironmentAuthorityBridgeSelfTest {
    private RtFrameEnvironmentAuthorityBridgeSelfTest() {
    }

    public static void assertBridge() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        McAuthorityObserverHub hub = new McAuthorityObserverHub(64, registry);
        check(hub.observeLevelChanged(1, 1L), "active level transition was not queued");
        check(hub.beginFrameEnvironmentCapture() == null,
                "environment capture crossed an undrained level transition");
        check(hub.drain(64) == 1, "active level transition was not drained");
        RtFrameEnvironmentGateSnapshot active = hub.frameEnvironmentSnapshot();
        check(active.observedTransitionToken() == 1L && active.appliedTransitionToken() == 1L
                        && active.levelEpoch() == registry.levelEpoch()
                        && active.levelActive() && registry.levelActive(),
                "registry and environment owner did not converge on the same active epoch");
        RtFrameEnvironmentCapture capture = hub.beginFrameEnvironmentCapture();
        check(capture != null, "converged active epoch did not admit environment capture");
        capture.abortIfOpen();

        check(hub.observeLevelChanged(0, 2L), "inactive level transition was not queued");
        check(hub.drain(64) == 1, "inactive level transition was not drained");
        RtFrameEnvironmentGateSnapshot inactive = hub.frameEnvironmentSnapshot();
        check(inactive.appliedTransitionToken() == 2L
                        && inactive.levelEpoch() == registry.levelEpoch()
                        && !inactive.levelActive() && !registry.levelActive()
                        && hub.beginFrameEnvironmentCapture() == null,
                "level close left the environment owner active or epoch-divergent");
        hub.drainAndResetForShutdown();
        check(hub.frameEnvironmentSnapshot().closed()
                        && !hub.frameEnvironmentSnapshot().captureOpen(),
                "bridge shutdown retained environment writer debt");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
