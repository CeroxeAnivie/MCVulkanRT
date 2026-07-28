package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.actor.RtActorGateSnapshot;

/** G2 queue -> G3 membership generation -> G11 actor-state bridge regression. */
public final class RtActorAuthorityBridgeSelfTest {
    private static final int ENTITY_ID = 17;
    private static final int TYPE_ID = 4;
    private static final long UUID_MOST = 0x1122334455667788L;
    private static final long UUID_LEAST = 0x8877665544332211L;
    private static final long SECTION_KEY = 0x0102030405060708L;

    private RtActorAuthorityBridgeSelfTest() {
    }

    public static void assertBridge() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        McAuthorityObserverHub hub = new McAuthorityObserverHub(64, registry);
        check(hub.observeLevelChanged(1, 1L), "level transition was not queued");
        check(!hub.beginActorFrame(), "actor frame crossed an undrained transition");
        check(hub.drain(64) == 1 && hub.beginActorFrame(),
                "drained active transition did not admit actor frame");

        hub.captureVisibleEntity(
                ENTITY_ID, TYPE_ID, UUID_MOST, UUID_LEAST, SECTION_KEY,
                1.0, 2.0, 3.0, 0.0f, 0.0f,
                0.5, 1.5, 2.5, 1.5, 2.5, 3.5,
                1.0f, 0.6f, 1.8f, 1.5f, 4.0,
                0x00F000F0, 0, 0, 0, 0, 1
        );
        check(hub.actorStateSnapshot().membershipPendingSkips() == 1L,
                "visible list created membership before tracking authority");

        check(hub.observe(
                McAuthorityEventType.ENTITY_TRACKING_STARTED,
                0, ENTITY_ID, SECTION_KEY, TYPE_ID, UUID_MOST, UUID_LEAST,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        ), "tracking start was not queued");
        check(hub.drain(64) == 1, "tracking start was not drained");
        hub.captureVisibleEntity(
                ENTITY_ID, TYPE_ID, UUID_MOST, UUID_LEAST, SECTION_KEY,
                5.0, 6.0, 7.0, 10.0f, -5.0f,
                4.5, 5.5, 6.5, 5.5, 6.5, 7.5,
                2.0f, 0.6f, 1.8f, 1.5f, 9.0,
                0x00E000D0, 0, 0, 0, 0, 2
        );
        hub.endActorFrame();
        RtActorGateSnapshot active = hub.actorStateSnapshot();
        check(active.framesPublished() == 1L && active.activeEntityRecords() == 1
                        && active.entityVisibleUpdates() == 1L && !active.gateFailed(),
                "tracking generation did not admit exactly one visible update: " + active);

        check(hub.observe(
                McAuthorityEventType.ENTITY_TRACKING_ENDED,
                0, ENTITY_ID, SECTION_KEY, TYPE_ID, UUID_MOST, UUID_LEAST,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        ), "tracking end was not queued");
        check(hub.drain(64) == 1, "tracking end was not drained");
        check(hub.actorStateSnapshot().activeEntityRecords() == 0
                        && hub.actorStateSnapshot().membershipRetirements() == 1L,
                "exact tracking retirement left stale actor state consumable");

        hub.drainAndResetForShutdown();
        check(hub.actorStateSnapshot().closed() && !hub.actorStateSnapshot().frameOpen(),
                "bridge shutdown retained actor frame debt");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
