package top.ceroxe.mcvulkanrt.integration.authority;

import com.sun.management.ThreadMXBean;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.util.Arrays;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;

/** Cumulative G3-G4 ownership, ABA, reclamation, and long-traverse retirement checks. */
final class RtRetirementLifecycleSelfTestCases {
    private static final int PERFORMANCE_WARMUP_SAMPLES = 3;

    private RtRetirementLifecycleSelfTestCases() {
    }

    static void runRegistryCases() {
        everyRecordKindConfirmsAndReclaimsWithoutScanning();
        frameMaintenanceRetainsAndThenClearsRetirementDebt();
        readdUnlinksOldRetirementDebt();
        batchedTraverseReturnsEveryRetirementResource();
        worldResetClearsUnconfirmedDebt();
        shutdownDrainsBeyondTickBudgetAndResetsEveryGate();
        queuedReconciliationBlocksRetirementConfirmation();
        generationOverflowFailsClosed();
    }

    static void runContentCases() {
        supersessionReleasesEveryG4GenerationHolder();
        stagedTicketRemovalIsIntrusiveAndBounded();
    }

    static RetirementPerformanceSample runRetirementPerformance() {
        final int samples = 20;
        final int chunksPerSample = 128;
        final int sectionsPerChunk = 24;
        final int recordsPerSample = chunksPerSample * (sectionsPerChunk + 1);
        long[] elapsed = new long[samples];
        long maximumAllocated = 0L;
        ThreadMXBean bean = allocationBean();
        long threadId = Thread.currentThread().threadId();
        for (int iteration = 0; iteration < PERFORMANCE_WARMUP_SAMPLES + samples; iteration++) {
            int sample = iteration - PERFORMANCE_WARMUP_SAMPLES;
            Fixture fixture = new Fixture();
            fixture.level(true);
            for (int index = 0; index < chunksPerSample; index++) {
                long key = ChunkPos.pack(index, iteration);
                fixture.world.putChunk(key, -4, sectionsPerChunk);
                fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, key, 0L);
            }
            for (int index = 0; index < chunksPerSample; index++) {
                long key = ChunkPos.pack(index, iteration);
                fixture.world.removeChunk(key);
                fixture.chunk(McAuthorityEventType.CHUNK_REMOVED, key, 0L);
            }
            long allocatedBefore = bean == null ? -1L : bean.getThreadAllocatedBytes(threadId);
            long started = System.nanoTime();
            int confirmed = fixture.registry.confirmPendingRetirements(Integer.MAX_VALUE);
            int reclaimed = fixture.registry.reclaimAcknowledgedRetirements(Integer.MAX_VALUE);
            long elapsedNanos = System.nanoTime() - started;
            long allocated = bean == null ? -1L
                    : bean.getThreadAllocatedBytes(threadId) - allocatedBefore;
            check(confirmed == recordsPerSample && reclaimed == recordsPerSample,
                    "retirement performance sample lost lifecycle records");
            assertNoDebt(fixture.registry, "retirement performance");
            if (sample >= 0) {
                elapsed[sample] = elapsedNanos;
                if (allocated > maximumAllocated) maximumAllocated = allocated;
            }
        }
        Arrays.sort(elapsed);
        long p95 = elapsed[(samples * 95 + 99) / 100 - 1];
        long maximum = elapsed[samples - 1];
        check(p95 <= 5_000_000L,
                "3200-record retirement maintenance P95 exceeded 5ms: " + p95);
        check(bean == null || maximumAllocated <= 1_024L,
                "retirement maintenance allocated " + maximumAllocated + " bytes");
        return new RetirementPerformanceSample(
                samples, recordsPerSample, p95, maximum, bean == null ? -1L : maximumAllocated
        );
    }

    private static void everyRecordKindConfirmsAndReclaimsWithoutScanning() {
        Fixture fixture = new Fixture();
        long chunkKey = ChunkPos.pack(3, -2);
        long blockPos = BlockPos.asLong(50, 32, -30);
        fixture.level(true);
        fixture.world.putChunk(chunkKey, 0, 4);
        fixture.world.putBlockEntity(blockPos, 11);
        fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey, 0L);
        fixture.entityStart(7, 19, 31L, 41L);

        fixture.world.removeChunk(chunkKey);
        fixture.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkKey, 0L);
        fixture.entityEnd(7, 31L, 41L);

        RtAuthorityRegistrySnapshot retiring = fixture.registry.snapshot();
        check(retiring.retiringRecords() == 7,
                "Chunk + 4 Sections + BE + Entity did not create exact retirement debt");
        check(retiring.tombstoneRecords() == 0 && retiring.retirementReclamationDebt() == 0,
                "unconfirmed retirement was mislabeled reclaimable");

        check(fixture.registry.confirmPendingRetirements(32) == 7,
                "exact G4 release did not acknowledge every retirement kind");
        RtAuthorityRegistrySnapshot acknowledged = fixture.registry.snapshot();
        check(acknowledged.retiringRecords() == 0 && acknowledged.tombstoneRecords() == 7,
                "acknowledged records did not become tombstones");
        check(acknowledged.retirementReclamationDebt() == 7,
                "generation-safe reclamation tokens were not observable");

        check(fixture.registry.reclaimAcknowledgedRetirements(32) == 7,
                "bounded tombstone reclamation did not consume every token");
        assertNoDebt(fixture.registry, "all-kind retirement");
    }

    private static void queuedReconciliationBlocksRetirementConfirmation() {
        Fixture fixture = new Fixture();
        long chunkKey = ChunkPos.pack(8, 9);
        fixture.level(true);
        fixture.world.putChunk(chunkKey, 0, 1);
        fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey, 0L);
        fixture.world.removeChunk(chunkKey);
        fixture.event(McAuthorityEventType.CHUNK_REMOVED, 0, chunkKey, 0L, 0L, 0L);
        check(fixture.registry.pendingReconciliations() != 0,
                "queued removal did not retain G3 reconciliation debt");
        check(fixture.registry.confirmPendingRetirements(16) == 0,
                "retirement confirmation crossed a queued G3 reconciliation barrier");
        fixture.reconcileOnly();
        check(fixture.registry.confirmPendingRetirements(16) == 2,
                "retirement did not become confirmable after reconciliation converged");
    }

    private static void generationOverflowFailsClosed() {
        RtAuthorityGenerationClock clock = new RtAuthorityGenerationClock();
        RtAuthorityRegistryHealth health = new RtAuthorityRegistryHealth();
        try {
            Field lastGeneration = RtAuthorityGenerationClock.class.getDeclaredField("lastGeneration");
            lastGeneration.setAccessible(true);
            lastGeneration.setLong(clock, Long.MAX_VALUE);
        } catch (ReflectiveOperationException reflectionFailure) {
            throw new AssertionError("generation overflow fixture could not be prepared", reflectionFailure);
        }
        try {
            clock.next(health);
            throw new AssertionError("generation overflow continued with a wrapped sentinel");
        } catch (IllegalStateException expected) {
            check(health.failed(), "generation overflow did not permanently fail the registry health");
        }
    }

    private static void frameMaintenanceRetainsAndThenClearsRetirementDebt() {
        Fixture fixture = new Fixture();
        final int chunks = 16;
        final int sectionsPerChunk = RtChunkMembershipIndex.MAX_SECTIONS_PER_CHUNK;
        final int records = chunks * (sectionsPerChunk + 1);
        fixture.level(true);
        for (int index = 0; index < chunks; index++) {
            long key = ChunkPos.pack(index, 17);
            fixture.world.putChunk(key, -4, sectionsPerChunk);
            fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, key, 0L);
        }
        for (int index = 0; index < chunks; index++) {
            long key = ChunkPos.pack(index, 17);
            fixture.world.removeChunk(key);
            fixture.chunk(McAuthorityEventType.CHUNK_REMOVED, key, 0L);
        }
        check(fixture.registry.snapshot().retiringRecords() == records,
                "frame retirement setup did not retain every legal Chunk/Section record");

        McAuthorityObserverHub hub = new McAuthorityObserverHub(64, fixture.registry);
        hub.maintainAtRenderFrame();
        RtAuthorityRegistrySnapshot bounded = fixture.registry.snapshot();
        check(bounded.retirementReclaimedRecords()
                        == McAuthorityObserverHub.MAX_RETIREMENT_MAINTENANCE_PER_FRAME
                        && bounded.retiringRecords()
                        == records - McAuthorityObserverHub.MAX_RETIREMENT_MAINTENANCE_PER_FRAME
                        && bounded.tombstoneRecords() == 0,
                "one render frame exceeded its retirement budget or lost lifecycle ownership");

        for (int pass = 0; pass < 8 && fixture.registry.pendingLifecycleDebt() != 0; pass++) {
            hub.maintainAtRenderFrame();
        }
        RtAuthorityRegistrySnapshot drained = fixture.registry.snapshot();
        check(fixture.registry.pendingLifecycleDebt() == 0
                        && drained.retiringRecords() == 0
                        && drained.tombstoneRecords() == 0
                        && drained.retirementReclaimedRecords() == records,
                "bounded frame retirement maintenance did not converge to zero debt");
    }

    private static void readdUnlinksOldRetirementDebt() {
        Fixture fixture = new Fixture();
        long chunkKey = ChunkPos.pack(-5, 6);
        fixture.level(true);
        fixture.world.putChunk(chunkKey, -2, 3);
        fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey, 0L);
        fixture.world.removeChunk(chunkKey);
        fixture.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkKey, 0L);
        check(fixture.registry.snapshot().retiringRecords() == 4,
                "remove did not link Chunk and Section retirement debt");

        fixture.world.putChunk(chunkKey, -2, 3);
        fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey, 0L);
        check(fixture.registry.confirmPendingRetirements(32) == 0,
                "old retirement token survived same-key re-add");
        RtAuthorityRegistrySnapshot replacement = fixture.registry.snapshot();
        check(replacement.retiringRecords() == 0 && replacement.tombstoneRecords() == 0
                        && replacement.activeChunks() == 1 && replacement.activeSections() == 3,
                "re-add did not atomically replace old retirement debt");
    }

    private static void batchedTraverseReturnsEveryRetirementResource() {
        Fixture fixture = new Fixture();
        fixture.level(true);
        final int chunks = 512;
        for (int index = 0; index < chunks; index++) {
            long key = ChunkPos.pack(index, 0);
            fixture.world.putChunk(key, -4, 8);
            fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, key, 0L);
        }
        for (int index = 0; index < chunks; index++) {
            long key = ChunkPos.pack(index, 0);
            fixture.world.removeChunk(key);
            fixture.chunk(McAuthorityEventType.CHUNK_REMOVED, key, 0L);
        }
        check(fixture.registry.snapshot().retiringRecords() == chunks * 9,
                "batched traverse lost or duplicated retirement debt");
        fixture.maintainAll();
        assertNoDebt(fixture.registry, "batched traverse");
        RtAuthorityRegistrySnapshot snapshot = fixture.registry.snapshot();
        check(snapshot.chunkRecords() == 0 && snapshot.sectionRecords() == 0,
                "traverse reclamation retained dead membership records");
    }

    private static void worldResetClearsUnconfirmedDebt() {
        Fixture fixture = new Fixture();
        long chunkKey = ChunkPos.pack(1, 1);
        fixture.level(true);
        fixture.world.putChunk(chunkKey, 0, 2);
        fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey, 0L);
        fixture.world.removeChunk(chunkKey);
        fixture.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkKey, 0L);
        check(fixture.registry.snapshot().retiringRecords() == 3,
                "reset fixture did not create retirement debt");
        fixture.level(false);
        assertNoDebt(fixture.registry, "world reset");
    }

    private static void shutdownDrainsBeyondTickBudgetAndResetsEveryGate() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        McAuthorityObserverHub hub = new McAuthorityObserverHub(1 << 13, registry);
        check(hub.observe(
                McAuthorityEventType.LEVEL_CHANGED, 1, 0L, 0L,
                0L, 0L, 0L, 0L, 0L, 0L
        ), "shutdown fixture rejected level admission");
        for (int event = 0; event < 5_000; event++) {
            check(hub.observe(
                    McAuthorityEventType.RENDER_CONFIG_INVALIDATED, 0, 0L, 0L,
                    0L, 0L, 0L, 0L, 0L, 0L
            ), "shutdown fixture overflowed unexpectedly");
        }
        hub.drainAndResetForShutdown();
        McAuthorityObserverSnapshot observer = hub.snapshot();
        check(observer.queueDepth() == 0L
                        && observer.acceptedEvents() == observer.consumedEvents(),
                "shutdown cold path did not drain the full G2 queue");
        RtAuthorityRegistrySnapshot authority = registry.snapshot();
        check(!authority.levelActive() && authority.pendingChunks() == 0
                        && authority.pendingSections() == 0
                        && authority.pendingBlockEntities() == 0,
                "shutdown cold path did not reset G3");
        assertNoDebt(registry, "shutdown");
    }

    private static void supersessionReleasesEveryG4GenerationHolder() {
        Fixture fixture = new Fixture();
        long chunkKey = ChunkPos.pack(0, 0);
        fixture.level(true);
        fixture.world.putChunk(chunkKey, -2, 5);
        fixture.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey, 0L);

        long initialTicket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, initialTicket);
        fixture.fullQueued(chunkKey, initialTicket);
        fixture.lightApplied(chunkKey, initialTicket, true);
        fixture.commitBoundary();
        fixture.flush();

        long stagedIncremental = fixture.nextTicket();
        fixture.incrementalQueued(chunkKey, stagedIncremental);
        fixture.lightApplied(chunkKey, stagedIncremental, false);
        fixture.flush();
        fixture.sectionLightDirty(net.minecraft.core.SectionPos.asLong(0, 0, 0));
        check(fixture.registry.contentSnapshot().outstandingLightTickets() == 1,
                "staged incremental fixture did not retain one exact generation");

        long pendingPacket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, pendingPacket);
        fixture.reconcileOnly();
        check(fixture.registry.contentSnapshot().pendingPacketFrontiers() == 1,
                "packet frontier fixture was not pending");

        fixture.world.removeChunk(chunkKey);
        fixture.chunkWithoutContentDrain(McAuthorityEventType.CHUNK_REMOVED, chunkKey, 0L);
        check(fixture.registry.confirmPendingRetirements(64) == 0,
                "retirement was confirmed before ordered G4 input drained");
        fixture.drainContentOnly();

        RtContentTrackerSnapshot released = fixture.registry.contentSnapshot();
        check(released.outstandingLightTickets() == 0
                        && released.pendingPacketFrontiers() == 0,
                "G4 retained a superseded light ticket or packet frontier");
        check(released.releasedLightTickets() >= 1
                        && released.releasedPacketFrontiers() >= 1
                        && released.releasedSectionLights() >= 1
                        && released.membershipReleaseFailures() == 0,
                "G4 generation release diagnostics are incomplete: " + released);
        check(released.missingPacketFrontierEvents() == 0
                        && released.invalidContentEvents() == 0,
                "superseded frontier became an invalid/missing event");

        fixture.maintainAll();
        assertNoDebt(fixture.registry, "G4 generation release");
    }

    private static void stagedTicketRemovalIsIntrusiveAndBounded() {
        RtAuthorityRegistryHealth health = new RtAuthorityRegistryHealth();
        RtLightTicketLedger ledger = new RtLightTicketLedger(health);
        for (long ticket = 1; ticket <= 100_000L; ticket++) {
            check(ledger.queueIncremental(ticket, 9L, ticket, -2, 1L) != null,
                    "ticket insertion unexpectedly failed");
            check(ledger.stage(ticket, 9L) != null, "ticket staging unexpectedly failed");
            check(ledger.discardGeneration(9L, ticket) == 1,
                    "exact staged ticket was not unlinked");
        }
        check(ledger.outstanding() == 0 && ledger.drainStaged(ignored -> {
        }) == 0, "staged ticket unlink retained hidden FIFO debt");
        check(!health.failed(), "bounded staged-ticket supersession failed health");
    }

    private static void assertNoDebt(RtAuthorityRegistry registry, String phase) {
        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.retiringRecords() == 0 && snapshot.tombstoneRecords() == 0
                        && snapshot.retirementReclamationDebt() == 0,
                phase + " retained G3 lifecycle debt: " + snapshot);
        RtContentTrackerSnapshot content = registry.contentSnapshot();
        check(content.pendingContentEvents() == 0 && content.pendingPacketFrontiers() == 0
                        && content.outstandingLightTickets() == 0,
                phase + " retained G4 debt: " + content);
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean management = ManagementFactory.getThreadMXBean();
        if (!(management instanceof ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    record RetirementPerformanceSample(
            int samples,
            int recordsPerSample,
            long p95Nanos,
            long maximumNanos,
            long maximumAllocatedBytes
    ) {
    }

    private static final class Fixture {
        final FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        final RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        long sequence;
        long ticket;

        void level(boolean active) {
            event(McAuthorityEventType.LEVEL_CHANGED, active ? 1 : 0, 0L, 0L, 0L, 0L);
            flush();
        }

        long nextTicket() {
            return ++ticket;
        }

        void chunk(McAuthorityEventType type, long chunkKey, long lightTicket) {
            event(type, 0, chunkKey, 0L, lightTicket, 0L);
            flush();
        }

        void chunkWithoutContentDrain(McAuthorityEventType type, long chunkKey, long lightTicket) {
            event(type, 0, chunkKey, 0L, lightTicket, 0L);
            reconcileOnly();
        }

        void entityStart(int id, int typeId, long uuidMost, long uuidLeast) {
            event(McAuthorityEventType.ENTITY_TRACKING_STARTED, 0, id, 0L, typeId, uuidMost, uuidLeast);
            flush();
        }

        void entityEnd(int id, long uuidMost, long uuidLeast) {
            event(McAuthorityEventType.ENTITY_TRACKING_ENDED, 0, id, 0L, 0L, uuidMost, uuidLeast);
            flush();
        }

        void fullPacket(long chunkKey, long lightTicket) {
            event(McAuthorityEventType.CHUNK_PACKET_APPLIED, 0, chunkKey, 0L, lightTicket, 0L);
        }

        void fullQueued(long chunkKey, long lightTicket) {
            event(McAuthorityEventType.FULL_CHUNK_LIGHT_QUEUED,
                    McAuthorityLightTickets.FLAG_FULL_CHUNK,
                    chunkKey, lightTicket, -3L, 0b111_1111L);
        }

        void incrementalQueued(long chunkKey, long lightTicket) {
            event(McAuthorityEventType.LIGHT_PACKET_QUEUED,
                    0, chunkKey, lightTicket, -3L, 1L << 3);
        }

        void lightApplied(long chunkKey, long lightTicket, boolean full) {
            event(McAuthorityEventType.LIGHT_DATA_APPLIED,
                    full ? McAuthorityLightTickets.FLAG_FULL_CHUNK : 0,
                    chunkKey, lightTicket, 0L, 0L);
        }

        void sectionLightDirty(long sectionKey) {
            event(McAuthorityEventType.SECTION_LIGHT_DIRTY, 0, sectionKey, 0L, 0L, 0L);
        }

        void commitBoundary() {
            event(McAuthorityEventType.LIGHT_COMMIT_BOUNDARY, 0, 0L, 0L, 0L, 0L);
        }

        void event(
                McAuthorityEventType type,
                int flags,
                long subject,
                long secondary,
                long payload0,
                long payload1
        ) {
            event(type, flags, subject, secondary, payload0, payload1,
                    McAuthorityObservers.UNUSED);
        }

        void event(
                McAuthorityEventType type,
                int flags,
                long subject,
                long secondary,
                long payload0,
                long payload1,
                long payload2
        ) {
            registry.accept(
                    sequence++, System.nanoTime(), Thread.currentThread().threadId(),
                    type.id(), flags, subject, secondary, payload0, payload1, payload2,
                    McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                    McAuthorityObservers.UNUSED
            );
        }

        void flush() {
            reconcileOnly();
            drainContentOnly();
        }

        void reconcileOnly() {
            while (registry.pendingReconciliations() != 0) {
                registry.reconcilePending(Integer.MAX_VALUE, Long.MAX_VALUE);
            }
        }

        void drainContentOnly() {
            while (registry.pendingContentEvents() != 0) {
                int before = registry.pendingContentEvents();
                int processed = registry.processPendingContentEvents(
                        Integer.MAX_VALUE, Long.MAX_VALUE
                );
                check(processed > 0 || registry.pendingContentEvents() < before,
                        "content drain made no progress");
            }
        }

        void maintainAll() {
            while (registry.snapshot().retiringRecords() != 0) {
                check(registry.confirmPendingRetirements(Integer.MAX_VALUE) > 0,
                        "retirement maintenance made no progress");
            }
            while (registry.snapshot().retirementReclamationDebt() != 0) {
                check(registry.reclaimAcknowledgedRetirements(Integer.MAX_VALUE) > 0,
                        "reclamation maintenance made no progress");
            }
        }
    }
}
