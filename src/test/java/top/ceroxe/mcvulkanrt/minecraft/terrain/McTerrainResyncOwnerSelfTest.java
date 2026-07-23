package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Verifies exact recovery coalescing and bounded escalation to Vanilla allChanged. */
public final class McTerrainResyncOwnerSelfTest {
    private McTerrainResyncOwnerSelfTest() {
    }

    public static void main(String[] args) {
        coalescesExactRecoveryCauses();
        escalatesWithoutRetainingUnboundedCoordinates();
        System.out.println("McTerrainResyncOwnerSelfTest passed");
    }

    private static void coalescesExactRecoveryCauses() {
        McTerrainResyncOwner owner = new McTerrainResyncOwner(Thread.currentThread(), 4);
        SectionKey key = new SectionKey(1, 2, 3);
        require(owner.request(key, McTerrainResyncCause.BACKLOG_EVICTION)
                        == McTerrainResyncOffer.TRACKED,
                "first exact recovery must be retained");
        require(owner.request(key, McTerrainResyncCause.COMPLETION_MAILBOX_OVERFLOW)
                        == McTerrainResyncOffer.COALESCED,
                "same section must merge recovery causes");
        McTerrainResyncBatch batch = owner.drain();
        int expected = McTerrainResyncCause.BACKLOG_EVICTION.bit()
                | McTerrainResyncCause.COMPLETION_MAILBOX_OVERFLOW.bit();
        require(batch.sectionCauseMasks().get(key) == expected,
                "drain must preserve every merged root cause");
        require(owner.drain().isEmpty(), "drain must transfer ownership exactly once");
    }

    private static void escalatesWithoutRetainingUnboundedCoordinates() {
        McTerrainResyncOwner owner = new McTerrainResyncOwner(Thread.currentThread(), 2);
        owner.request(new SectionKey(1, 0, 0), McTerrainResyncCause.BACKLOG_REJECTION);
        owner.request(new SectionKey(2, 0, 0), McTerrainResyncCause.BACKLOG_REJECTION);
        require(owner.request(new SectionKey(3, 0, 0), McTerrainResyncCause.BACKLOG_REJECTION)
                        == McTerrainResyncOffer.FULL_RESYNC_REQUIRED,
                "capacity exhaustion must escalate instead of growing memory");
        McTerrainResyncBatch batch = owner.drain();
        require(batch.fullResync() && batch.sectionCauseMasks().isEmpty(),
                "full Vanilla recovery supersedes redundant exact coordinates");
        require((batch.fullResyncCauseMask() & McTerrainResyncCause.BACKLOG_REJECTION.bit()) != 0,
                "full recovery must retain the root cause after dropping coordinates");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
