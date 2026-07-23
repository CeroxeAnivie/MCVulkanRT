package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Set;

/** Adversarial checks for acceptance/payload atomicity and publication retry semantics. */
public final class McCompileCompletionCoordinatorSelfTest {
    private McCompileCompletionCoordinatorSelfTest() {
    }

    public static void main(String[] args) {
        retainsAcceptedPayloadUntilExactLeaseAcknowledge();
        retiresPayloadInvalidatedBeforePublication();
        clearsPreviousWorldPayloadsWithoutPublishingThem();
        reportsMailboxOverflowAlongsideTypedDrainOutcomes();
        System.out.println("McCompileCompletionCoordinatorSelfTest passed");
    }

    private static void retainsAcceptedPayloadUntilExactLeaseAcknowledge() {
        Fixture fixture = fixture(8);
        SectionKey key = new SectionKey(1, 2, 3);
        fixture.ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket ticket = fixture.ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 10L
        );
        require(fixture.coordinator.offer(completion(ticket, "mesh", 20L)) == McCompletionOffer.ENQUEUED,
                "worker result must enter the transport");
        McCompletionDrainReport drain = fixture.coordinator.drain(8, 30L);
        require(drain.acceptedCompletions() == 1, "current ticket must admit exactly once");

        McWorldPublicationLease<String> lease = requireLease(fixture.coordinator.beginPublication());
        require(lease.acceptedCompletions().get(ticket.requestSequence()).payload().equals("mesh"),
                "publication lease must own the accepted payload");
        require(fixture.coordinator.beginPublication() == lease,
                "failed publication must retry the exact payload-bearing lease");
        require(fixture.coordinator.admittedCompletionCount() == 1,
                "retryable payload must remain retained before acknowledge");
        fixture.coordinator.acknowledge(lease.leaseId());
        require(fixture.coordinator.admittedCompletionCount() == 0,
                "acknowledge must release only the lease payload");
    }

    private static void retiresPayloadInvalidatedBeforePublication() {
        Fixture fixture = fixture(8);
        SectionKey key = new SectionKey(4, 5, 6);
        fixture.ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket ticket = fixture.ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 40L
        );
        fixture.coordinator.offer(completion(ticket, "stale-mesh", 41L));
        fixture.coordinator.drain(8, 42L);
        fixture.ledger.invalidateSection(
                key, McSectionDependency.SOURCE.bit(), McDirtyReason.BLOCK_MUTATION
        );

        McWorldPublicationLease<String> lease = requireLease(fixture.coordinator.beginPublication());
        require(lease.acceptedCompletions().isEmpty(),
                "payload invalidated before publication must not enter the lease");
        require(lease.changes().discardedCompileRequests().contains(ticket.requestSequence()),
                "lease must retain an explicit discard cause for cleanup/debugging");
        fixture.coordinator.acknowledge(lease.leaseId());
        require(fixture.coordinator.admittedCompletionCount() == 0,
                "discard acknowledgement must release the stale retained payload");
    }

    private static void clearsPreviousWorldPayloadsWithoutPublishingThem() {
        Fixture fixture = fixture(8);
        SectionKey key = new SectionKey(7, 8, 9);
        fixture.ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket ticket = fixture.ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 50L
        );
        fixture.coordinator.offer(completion(ticket, "old-world", 51L));
        fixture.coordinator.drain(8, 52L);
        McWorldPublicationLease<String> oldLease = requireLease(fixture.coordinator.beginPublication());

        McWorldVersion next = fixture.ledger.attachWorld();
        McWorldPublicationLease<String> reset = requireLease(fixture.coordinator.beginPublication());
        require(reset.leaseId() != oldLease.leaseId(), "world transition must revoke old payload lease");
        require(reset.changes().worldVersion().equals(next), "replacement lease must use new epoch");
        require(reset.acceptedCompletions().isEmpty(), "old-world payload must never cross epochs");
        require(fixture.coordinator.admittedCompletionCount() == 0,
                "epoch synchronization must release old-world retained payloads");
    }

    private static void reportsMailboxOverflowAlongsideTypedDrainOutcomes() {
        Fixture fixture = fixture(1);
        SectionKey key = new SectionKey(10, 11, 12);
        fixture.ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket accepted = fixture.ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 60L
        );
        require(fixture.coordinator.offer(completion(accepted, "accepted", 61L))
                        == McCompletionOffer.ENQUEUED,
                "first completion must enqueue");
        require(fixture.coordinator.offer(completion(accepted, "overflow", 62L))
                        == McCompletionOffer.RESYNC_REQUIRED,
                "excess completion must request resynchronization");
        McCompletionDrainReport report = fixture.coordinator.drain(1, 63L);
        require(report.resyncRequired() && report.overflow().droppedCompletions() == 1L,
                "drain report must carry exact overflow evidence");
        require(report.acceptedCompletions() == 1,
                "overflow evidence must not erase work already admitted by the mailbox");
    }

    private static Fixture fixture(int capacity) {
        Thread owner = Thread.currentThread();
        McWorldLedger ledger = new McWorldLedger(owner);
        ledger.attachWorld();
        McCompileCompletionMailbox<String> mailbox =
                new McCompileCompletionMailbox<>(owner, capacity);
        McCompileCompletionCoordinator<String> coordinator =
                new McCompileCompletionCoordinator<>(ledger, mailbox, capacity);
        return new Fixture(ledger, coordinator);
    }

    private static McCompileCompletion<String> completion(
            McSectionCompileTicket ticket,
            String payload,
            long completedNanos
    ) {
        return new McCompileCompletion<>(ticket, payload, completedNanos);
    }

    private static McWorldPublicationLease<String> requireLease(McWorldPublicationLease<String> lease) {
        if (lease == null) {
            throw new AssertionError("expected publication lease");
        }
        return lease;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private record Fixture(
            McWorldLedger ledger,
            McCompileCompletionCoordinator<String> coordinator
    ) {
    }
}
