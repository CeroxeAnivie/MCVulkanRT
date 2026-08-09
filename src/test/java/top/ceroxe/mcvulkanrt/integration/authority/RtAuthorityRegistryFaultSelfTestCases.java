package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;
import static top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRegistryChunkSelfTestCases.required;

final class RtAuthorityRegistryFaultSelfTestCases {
    private RtAuthorityRegistryFaultSelfTestCases() {
    }

    static void runAll() throws InterruptedException {
        capacityExhaustionFailsClosedWithFirstFailureContext();
        childCapacityExhaustionIsAtomic();
        oversizedBlockEntityChunkFailsBeforeUnboundedIteration();
        acknowledgedTombstonesYieldCapacityWithoutBreakingAba();
        impossibleFinalStateFailsReconciliation();
        ownerQueryExceptionFailsWithoutEscapingDrain();
        wrongThreadFailsPermanentlyAndIdentifiesThreads();
        staleSequenceIsRejectedWithoutMutatingCurrentState();
        blockEntityLoadBeforeChunkPublicationConverges();
        blockEntityLoadCancelledBeforeChunkPublicationClearsDebt();
        orphanBlockEntityDebtIsBoundedAndClearedOnTransition();
        blockEntityWithoutChunkStaleIsClassified();
    }

    private static void childCapacityExhaustionIsAtomic() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(
                world,
                new RtAuthorityRegistryLimits(2, 1, 1, 1)
        );
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long admittedChunk = ChunkPos.pack(0, 0);
        long rejectedChunk = ChunkPos.pack(1, 0);
        events.level(true);
        world.putChunk(admittedChunk, 0, 1);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, admittedChunk);
        world.putChunk(rejectedChunk, 0, 1);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, rejectedChunk);

        check(registry.snapshot().gateFailed(), "Section capacity exhaustion did not fail gate");
        check(registry.recordView(RtAuthorityRecordKind.CHUNK, rejectedChunk) == null,
                "Section capacity failure partially activated its parent Chunk");

        FakeAuthorityWorldView beWorld = new FakeAuthorityWorldView();
        RtAuthorityRegistry beRegistry = new RtAuthorityRegistry(
                beWorld,
                new RtAuthorityRegistryLimits(2, 2, 1, 1)
        );
        RtAuthorityRegistryTestDriver beEvents = new RtAuthorityRegistryTestDriver(beRegistry);
        long firstBe = BlockPos.asLong(1, 1, 1);
        long rejectedBe = BlockPos.asLong(17, 1, 1);
        beEvents.level(true);
        beWorld.putChunk(admittedChunk, 0, 1);
        beWorld.putBlockEntity(firstBe, 11);
        beEvents.chunk(McAuthorityEventType.CHUNK_ADD_HINT, admittedChunk);
        beWorld.putChunk(rejectedChunk, 0, 1);
        beWorld.putBlockEntity(rejectedBe, 12);
        beEvents.chunk(McAuthorityEventType.CHUNK_ADD_HINT, rejectedChunk);

        check(beRegistry.snapshot().gateFailed(), "BE capacity exhaustion did not fail gate");
        check(beRegistry.recordView(RtAuthorityRecordKind.CHUNK, rejectedChunk) == null,
                "BE capacity failure partially activated its parent Chunk");
        check(beRegistry.recordView(
                RtAuthorityRecordKind.SECTION, SectionPos.asLong(1, 0, 0)
        ) == null, "BE capacity failure partially activated child Sections");
        check(beRegistry.recordView(RtAuthorityRecordKind.BLOCK_ENTITY, rejectedBe) == null,
                "BE capacity failure partially activated a BlockEntity");
    }

    private static void capacityExhaustionFailsClosedWithFirstFailureContext() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(
                world,
                new RtAuthorityRegistryLimits(1, 16, 1, 1)
        );
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long first = ChunkPos.pack(0, 0);
        long rejected = ChunkPos.pack(1, 0);
        events.level(true);
        world.putChunk(first, 0, 2);
        world.putChunk(rejected, 0, 2);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, first);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, rejected);

        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.gateFailed() && snapshot.capacityRejections() == 1L,
                "capacity exhaustion did not fail closed");
        check(snapshot.activeChunks() == 1, "capacity failure partially admitted second chunk");
        RtAuthorityFailure failure = snapshot.firstFailure();
        check(failure != null && failure.code() == RtAuthorityFailureCode.CAPACITY_EXHAUSTED,
                "capacity first-failure code missing");
        check(failure.subjectKey() == rejected && failure.expected() == 1L && failure.actual() == 2L,
                "capacity first-failure context incomplete");
    }

    private static void oversizedBlockEntityChunkFailsBeforeUnboundedIteration() {
        long chunkKey = ChunkPos.pack(5, 6);
        RtAuthorityWorldView oversized = new RtAuthorityWorldView() {
            @Override
            public int sectionCount(long key) {
                return key == chunkKey ? 1 : ABSENT;
            }

            @Override
            public int minimumSectionY(long key) {
                return key == chunkKey ? 0 : ABSENT;
            }

            @Override
            public int sectionEmptiness(long sectionKey) {
                return 1;
            }

            @Override
            public int blockEntityType(long blockPos) {
                return ABSENT;
            }

            @Override
            public int blockEntityCount(long key) {
                return RtBlockEntityMembershipIndex.MAX_RECORDS_PER_CHUNK_RECONCILIATION + 1;
            }

            @Override
            public void forEachBlockEntity(long key, BlockEntityConsumer consumer) {
                throw new AssertionError("oversized BE map was iterated");
            }
        };
        RtAuthorityRegistry registry = new RtAuthorityRegistry(oversized);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.gateFailed() && snapshot.capacityRejections() == 1L,
                "oversized per-Chunk BE membership did not fail closed");
        check(registry.recordView(RtAuthorityRecordKind.CHUNK, chunkKey) == null,
                "oversized BE membership partially activated its Chunk");
    }

    private static void acknowledgedTombstonesYieldCapacityWithoutBreakingAba() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(
                world,
                new RtAuthorityRegistryLimits(1, 1, 1, 1)
        );
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long chunkA = ChunkPos.pack(0, 0);
        long sectionA = SectionPos.asLong(0, 0, 0);
        long blockEntityA = BlockPos.asLong(1, 1, 1);
        events.level(true);
        world.putChunk(chunkA, 0, 1);
        world.putBlockEntity(blockEntityA, 11);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkA);

        world.removeChunk(chunkA);
        events.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkA);
        acknowledge(registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockEntityA);
        acknowledge(registry, RtAuthorityRecordKind.SECTION, sectionA);
        acknowledge(registry, RtAuthorityRecordKind.CHUNK, chunkA);

        long chunkB = ChunkPos.pack(1, 0);
        long sectionB = SectionPos.asLong(1, 0, 0);
        long blockEntityB = BlockPos.asLong(17, 1, 1);
        world.putChunk(chunkB, 0, 1);
        world.putBlockEntity(blockEntityB, 12);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkB);
        check(registry.isCurrent(
                RtAuthorityRecordKind.CHUNK,
                chunkB,
                registry.levelEpoch(),
                required(registry, RtAuthorityRecordKind.CHUNK, chunkB).generation()
        ), "acknowledged Chunk tombstone did not yield capacity");
        check(required(registry, RtAuthorityRecordKind.SECTION, sectionB).state()
                        == RtAuthorityRecordState.ACTIVE,
                "acknowledged Section tombstone did not yield capacity");
        check(required(registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockEntityB).state()
                        == RtAuthorityRecordState.ACTIVE,
                "acknowledged BE tombstone did not yield capacity");

        events.entityStart(1, 21, sectionB, 101L, 102L);
        events.entityEnd(1, sectionB, 101L, 102L);
        acknowledge(registry, RtAuthorityRecordKind.ENTITY, 1L);
        events.entityStart(1, 21, sectionB, 103L, 104L);
        events.entityEnd(1, sectionB, 103L, 104L);
        acknowledge(registry, RtAuthorityRecordKind.ENTITY, 1L);
        check(required(registry, RtAuthorityRecordKind.ENTITY, 1L).state()
                        == RtAuthorityRecordState.TOMBSTONE,
                "stale reclamation token evicted a newer same-key tombstone");
        events.entityStart(2, 22, sectionB, 201L, 202L);
        check(required(registry, RtAuthorityRecordKind.ENTITY, 2L).state()
                        == RtAuthorityRecordState.ACTIVE,
                "acknowledged Entity tombstone did not yield capacity");
        check(!registry.snapshot().gateFailed(), "tombstone reclamation failed the registry gate");
    }

    private static void acknowledge(
            RtAuthorityRegistry registry,
            RtAuthorityRecordKind kind,
            long key
    ) {
        RtAuthorityRecordView retiring = required(registry, kind, key);
        check(retiring.state() == RtAuthorityRecordState.RETIRING,
                kind + " was not retiring before acknowledgement");
        check(registry.completeRetirement(
                kind,
                key,
                retiring.levelEpoch(),
                retiring.generation()
        ), kind + " retirement acknowledgement failed");
    }

    private static void impossibleFinalStateFailsReconciliation() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long chunkKey = ChunkPos.pack(9, 9);
        events.level(true);
        world.putChunk(chunkKey, -32, 65);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.gateFailed() && snapshot.reconciliationFailures() == 1L,
                "invalid vertical section range was accepted");
        check(snapshot.firstFailure() != null
                        && snapshot.firstFailure().code()
                        == RtAuthorityFailureCode.FINAL_STATE_RECONCILIATION,
                "reconciliation first-failure evidence missing");
    }

    private static void ownerQueryExceptionFailsWithoutEscapingDrain() {
        RtAuthorityWorldView broken = new RtAuthorityWorldView() {
            @Override
            public int sectionCount(long chunkKey) {
                throw new IllegalStateException("injected owner query failure");
            }

            @Override
            public int minimumSectionY(long chunkKey) {
                return ABSENT;
            }

            @Override
            public int sectionEmptiness(long sectionKey) {
                return ABSENT;
            }

            @Override
            public int blockEntityType(long blockPos) {
                return ABSENT;
            }

            @Override
            public int blockEntityCount(long chunkKey) {
                return ABSENT;
            }

            @Override
            public void forEachBlockEntity(long chunkKey, BlockEntityConsumer consumer) {
            }
        };
        RtAuthorityRegistry registry = new RtAuthorityRegistry(broken);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, ChunkPos.pack(12, -3));
        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.gateFailed() && snapshot.reconciliationFailures() == 1L,
                "owner query exception escaped or did not fail gate");
        check(snapshot.pendingChunks() == 0, "owner query exception leaked pending debt");
        check(snapshot.firstFailure() != null
                        && snapshot.firstFailure().code()
                        == RtAuthorityFailureCode.FINAL_STATE_RECONCILIATION,
                "owner query exception lost first-failure evidence");
    }

    private static void wrongThreadFailsPermanentlyAndIdentifiesThreads() throws InterruptedException {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        long expectedOwner = Thread.currentThread().threadId();
        Thread wrong = Thread.ofPlatform().start(() -> registry.accept(
                events.nextSequence(),
                System.nanoTime(),
                Thread.currentThread().threadId(),
                McAuthorityEventType.FRAME_CAMERA.id(),
                0,
                0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L
        ));
        wrong.join();
        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.gateFailed() && snapshot.wrongThreadEvents() == 1L,
                "wrong-thread registry event did not fail gate");
        RtAuthorityFailure failure = snapshot.firstFailure();
        check(failure != null && failure.code() == RtAuthorityFailureCode.WRONG_THREAD,
                "wrong-thread first-failure code missing");
        check(failure.expected() == expectedOwner && failure.actual() == wrong.threadId(),
                "wrong-thread evidence did not identify both threads");
    }

    private static void staleSequenceIsRejectedWithoutMutatingCurrentState() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        events.entityStart(5, 2, 11L, 51L, 52L);
        RtAuthorityRecordView current = RtAuthorityRegistryChunkSelfTestCases.required(
                registry, RtAuthorityRecordKind.ENTITY, 5L
        );
        registry.accept(
                0L,
                System.nanoTime(),
                Thread.currentThread().threadId(),
                McAuthorityEventType.ENTITY_TRACKING_ENDED.id(),
                0,
                5L, 11L, 2L, 51L, 52L, 0L, 0L, 0L
        );
        RtAuthorityRecordView after = RtAuthorityRegistryChunkSelfTestCases.required(
                registry, RtAuthorityRecordKind.ENTITY, 5L
        );
        check(after.generation() == current.generation()
                        && after.state() == RtAuthorityRecordState.ACTIVE,
                "stale sequence mutated current entity");
        RtAuthorityRegistrySnapshot stale = registry.snapshot();
        check(stale.staleEvents() == 1L
                        && stale.nonMonotonicSequenceStaleEvents() == 1L
                        && stale.firstStaleReason()
                        == RtAuthorityStaleReason.NON_MONOTONIC_SEQUENCE
                        && stale.firstStaleSequence() == 0L
                        && stale.firstStaleEventType()
                        == McAuthorityEventType.ENTITY_TRACKING_ENDED.id()
                        && stale.firstStaleSubject() == 5L
                        && !stale.gateFailed(),
                "stale sequence had incorrect failure semantics");
    }

    private static void blockEntityLoadBeforeChunkPublicationConverges() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        long chunkKey = ChunkPos.pack(0, 0);
        long blockPos = BlockPos.asLong(1, 2, 3);

        events.stageBlockEntity(McAuthorityEventType.BLOCK_ENTITY_ADDED, blockPos, 7);
        check(registry.reconcilePending(1) == 1 && registry.pendingReconciliations() == 1,
                "early BlockEntity LOAD did not remain bounded reconciliation debt");
        RtAuthorityRegistrySnapshot waiting = registry.snapshot();
        check(waiting.staleEvents() == 0L
                        && waiting.blockEntityOwnerWaitAttempts() == 1L
                        && waiting.blockEntityOwnerRecoveries() == 0L
                        && waiting.blockEntityOwnerExpirations() == 0L,
                "legal early BlockEntity LOAD was misclassified before Chunk publication");

        world.putChunk(chunkKey, 0, 8);
        world.putBlockEntity(blockPos, 7);
        events.stageChunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        events.stageChunk(McAuthorityEventType.CHUNK_PACKET_APPLIED, chunkKey);
        events.reconcileAll();

        RtAuthorityRecordView blockEntity = required(
                registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockPos
        );
        RtAuthorityRegistrySnapshot recovered = registry.snapshot();
        check(blockEntity.state() == RtAuthorityRecordState.ACTIVE
                        && blockEntity.typeId() == 7
                        && recovered.pendingBlockEntities() == 0
                        && recovered.staleEvents() == 0L
                        && recovered.blockEntityOwnerRecoveries() == 1L
                        && recovered.blockEntityOwnerExpirations() == 0L,
                "BlockEntity LOAD did not converge after owning Chunk publication");
    }

    private static void blockEntityWithoutChunkStaleIsClassified() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        long blockPos = net.minecraft.core.BlockPos.asLong(1, 2, 3);
        events.blockEntity(McAuthorityEventType.BLOCK_ENTITY_ADDED, blockPos, 7);

        RtAuthorityRegistrySnapshot stale = registry.snapshot();
        check(stale.staleEvents() == 1L
                        && stale.blockEntityWithoutChunkStaleEvents() == 1L
                        && stale.firstStaleReason()
                        == RtAuthorityStaleReason.BLOCK_ENTITY_WITHOUT_CHUNK
                        && stale.firstStaleEventType()
                        == McAuthorityEventType.BLOCK_ENTITY_ADDED.id()
                        && stale.firstStaleSubject() == blockPos
                        && stale.pendingBlockEntities() == 0
                        && stale.blockEntityOwnerWaitAttempts()
                        == RtAuthorityReconciliationQueue.MAX_BLOCK_ENTITY_OWNER_DEFERRALS
                        && stale.blockEntityOwnerRecoveries() == 0L
                        && stale.blockEntityOwnerExpirations() == 1L
                        && stale.maximumBlockEntityOwnerDeferrals()
                        == RtAuthorityReconciliationQueue.MAX_BLOCK_ENTITY_OWNER_DEFERRALS - 1,
                "orphan BlockEntity stale reason was not exact");
    }

    private static void blockEntityLoadCancelledBeforeChunkPublicationClearsDebt() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        long blockPos = BlockPos.asLong(1, 2, 3);
        events.stageBlockEntity(McAuthorityEventType.BLOCK_ENTITY_ADDED, blockPos, 7);
        registry.reconcilePending(1);
        events.stageBlockEntity(McAuthorityEventType.BLOCK_ENTITY_REMOVED, blockPos, 7);
        events.reconcileAll();

        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.pendingBlockEntities() == 0
                        && snapshot.staleEvents() == 0L
                        && snapshot.blockEntityOwnerExpirations() == 0L,
                "cancelled pre-publication BlockEntity admission remained debt or became stale");
    }

    private static void orphanBlockEntityDebtIsBoundedAndClearedOnTransition() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(
                new FakeAuthorityWorldView(), new RtAuthorityRegistryLimits(1, 1, 1, 1)
        );
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        events.level(true);
        events.stageBlockEntity(
                McAuthorityEventType.BLOCK_ENTITY_ADDED, BlockPos.asLong(1, 2, 3), 7
        );
        events.stageBlockEntity(
                McAuthorityEventType.BLOCK_ENTITY_ADDED, BlockPos.asLong(17, 2, 3), 7
        );
        RtAuthorityRegistrySnapshot bounded = registry.snapshot();
        check(bounded.pendingBlockEntities() == 1
                        && bounded.capacityRejections() == 1L
                        && bounded.gateFailed(),
                "orphan BlockEntity owner debt exceeded its configured bound");

        events.level(false);
        check(registry.snapshot().pendingBlockEntities() == 0,
                "world transition retained orphan BlockEntity owner debt");
    }
}
