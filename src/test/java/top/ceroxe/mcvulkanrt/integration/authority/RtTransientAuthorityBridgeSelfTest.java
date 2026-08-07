package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientKind;

/** Verifies G2 drain, G3 epoch and the G11 transient owner converge atomically. */
public final class RtTransientAuthorityBridgeSelfTest {
    private RtTransientAuthorityBridgeSelfTest() {
    }

    public static void assertBridge() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        McAuthorityObserverHub hub = new McAuthorityObserverHub(64, registry);
        check(hub.observeLevelChanged(1, 1L), "active level transition was not queued");
        check(!hub.beginTransientFrame(), "transient frame crossed an undrained transition");
        check(hub.drain(64) == 1, "active level transition was not drained");
        check(hub.beginTransientFrame(), "converged active epoch rejected a transient frame");
        hub.beginTransientFramePayload(0.0D, 64.0D, 0.0D);
        check(hub.bindTransientFrameResourceGeneration(1L),
                "transient bridge resource generation was rejected");
        hub.bindDynamicFrameEnvironment(
                1L, registry.levelEpoch(), 0.0D, 64.0D, 0.0D
        );
        hub.recordTransient(RtTransientKind.ENTITY_FIRE, 2);
        hub.endTransientFrame();
        RtTransientGateSnapshot active = hub.transientStateSnapshot();
        check(active.levelEpoch() == registry.levelEpoch()
                        && active.framesPublished() == 1L
                        && active.totalCount(RtTransientKind.ENTITY_FIRE) == 2L,
                "registry and transient owner did not publish one matching epoch");

        check(hub.observeLevelChanged(0, 2L), "inactive level transition was not queued");
        check(hub.drain(64) == 1, "inactive level transition was not drained");
        check(!hub.beginTransientFrame() && !hub.transientStateSnapshot().levelActive(),
                "inactive epoch admitted a transient frame");
        hub.drainAndResetForShutdown();
        check(hub.transientStateSnapshot().closed() && !hub.transientStateSnapshot().frameOpen(),
                "shutdown retained transient frame debt");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
