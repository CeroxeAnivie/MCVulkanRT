package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

import java.util.Random;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;

final class RtAuthorityRegistryChunkSelfTestCases {
    private RtAuthorityRegistryChunkSelfTestCases() {
    }

    static void runAll() {
        initialPacketAndInPlaceRefreshUseDistinctGenerations();
        removeAddAbaAndRetirementAcknowledgementAreGenerationSafe();
        oppositeHintsConvergeToFinalStorageAndSectionState();
        blockEntityReplacementFollowsChunkGeneration();
        randomizedHintOrderAlwaysConverges();
    }

    private static void initialPacketAndInPlaceRefreshUseDistinctGenerations() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long chunkKey = ChunkPos.pack(4, -7);
        long sectionKey = SectionPos.asLong(4, 0, -7);
        events.level(true);
        world.putChunk(chunkKey, -4, 8);

        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        RtAuthorityRecordView initialChunk = required(registry, RtAuthorityRecordKind.CHUNK, chunkKey);
        RtAuthorityRecordView initialSection = required(registry, RtAuthorityRecordKind.SECTION, sectionKey);
        check(initialChunk.state() == RtAuthorityRecordState.ACTIVE, "initial chunk was not active");
        check(registry.isCurrent(
                RtAuthorityRecordKind.SECTION,
                sectionKey,
                initialSection.levelEpoch(),
                initialSection.generation()
        ), "initial section stamp was not current");

        events.chunk(McAuthorityEventType.CHUNK_PACKET_APPLIED, chunkKey);
        check(required(registry, RtAuthorityRecordKind.CHUNK, chunkKey).generation()
                        == initialChunk.generation(),
                "initial add and packet callback allocated two chunk generations");

        events.chunk(McAuthorityEventType.CHUNK_PACKET_APPLIED, chunkKey);
        RtAuthorityRecordView refreshedChunk = required(registry, RtAuthorityRecordKind.CHUNK, chunkKey);
        RtAuthorityRecordView refreshedSection = required(registry, RtAuthorityRecordKind.SECTION, sectionKey);
        check(refreshedChunk.generation() > initialChunk.generation(),
                "in-place full packet did not advance chunk generation");
        check(refreshedSection.generation() > initialSection.generation(),
                "in-place full packet did not supersede section generation");
        check(!registry.isCurrent(
                RtAuthorityRecordKind.SECTION,
                sectionKey,
                initialSection.levelEpoch(),
                initialSection.generation()
        ), "old section task stamp survived full refresh");
        check(registry.snapshot().chunkRefreshes() == 1L, "chunk refresh diagnostic mismatch");
    }

    private static void removeAddAbaAndRetirementAcknowledgementAreGenerationSafe() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long chunkKey = ChunkPos.pack(2, 3);
        events.level(true);
        world.putChunk(chunkKey, -2, 4);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        events.chunk(McAuthorityEventType.CHUNK_PACKET_APPLIED, chunkKey);

        world.removeChunk(chunkKey);
        events.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkKey);
        RtAuthorityRecordView retiring = required(registry, RtAuthorityRecordKind.CHUNK, chunkKey);
        check(retiring.state() == RtAuthorityRecordState.RETIRING, "removed chunk did not retire");

        world.putChunk(chunkKey, -2, 4);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        RtAuthorityRecordView replacement = required(registry, RtAuthorityRecordKind.CHUNK, chunkKey);
        check(replacement.state() == RtAuthorityRecordState.ACTIVE
                        && replacement.generation() > retiring.generation(),
                "remove-add ABA reused chunk generation");
        check(!registry.completeRetirement(
                RtAuthorityRecordKind.CHUNK,
                chunkKey,
                retiring.levelEpoch(),
                retiring.generation()
        ), "stale retirement acknowledgement tombstoned replacement");

        world.removeChunk(chunkKey);
        events.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkKey);
        RtAuthorityRecordView secondRetiring = required(registry, RtAuthorityRecordKind.CHUNK, chunkKey);
        check(registry.completeRetirement(
                RtAuthorityRecordKind.CHUNK,
                chunkKey,
                secondRetiring.levelEpoch(),
                secondRetiring.generation()
        ), "matching retirement acknowledgement was rejected");
        check(required(registry, RtAuthorityRecordKind.CHUNK, chunkKey).state()
                        == RtAuthorityRecordState.TOMBSTONE,
                "matching retirement did not create tombstone");
    }

    private static void oppositeHintsConvergeToFinalStorageAndSectionState() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long chunkKey = ChunkPos.pack(-8, 9);
        long sectionKey = SectionPos.asLong(-8, 1, 9);
        events.level(true);
        world.putChunk(chunkKey, 0, 3);
        world.setSectionEmpty(sectionKey, false);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);

        events.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkKey);
        long replacementGeneration = required(
                registry, RtAuthorityRecordKind.CHUNK, chunkKey
        ).generation();
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        check(required(registry, RtAuthorityRecordKind.CHUNK, chunkKey).generation()
                        == replacementGeneration,
                "opposite present hints created order-dependent extra generation");

        // The hint direction lies; current hasOnlyAir remains authoritative.
        events.section(sectionKey, true);
        check(!required(registry, RtAuthorityRecordKind.SECTION, sectionKey).empty(),
                "section trusted hint direction instead of final content");

        world.removeChunk(chunkKey);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        events.chunk(McAuthorityEventType.CHUNK_REMOVED, chunkKey);
        check(required(registry, RtAuthorityRecordKind.CHUNK, chunkKey).state()
                        == RtAuthorityRecordState.RETIRING,
                "opposite absent hints did not converge to removal");
    }

    private static void blockEntityReplacementFollowsChunkGeneration() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long chunkKey = ChunkPos.pack(0, 0);
        long blockPos = BlockPos.asLong(3, 65, 5);
        events.level(true);
        world.putChunk(chunkKey, 0, 8);
        world.putBlockEntity(blockPos, 17);
        events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        events.chunk(McAuthorityEventType.CHUNK_PACKET_APPLIED, chunkKey);
        RtAuthorityRecordView initial = required(
                registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockPos
        );

        // Chunk final-state reconciliation runs before child debt. The Fabric LOAD is a
        // confirmation of the BE already observed in that scan, not a replacement.
        events.blockEntity(McAuthorityEventType.BLOCK_ENTITY_ADDED, blockPos, 17);
        RtAuthorityRecordView initialConfirmed = required(
                registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockPos
        );
        check(initialConfirmed.generation() == initial.generation(),
                "initial BE add confirmation duplicated generation");
        check(registry.snapshot().blockEntityReplacements() == 0L,
                "initial BE add confirmation was misreported as replacement");

        // Same position and same type still represent a new instance after remove->add.
        events.blockEntity(McAuthorityEventType.BLOCK_ENTITY_REMOVED, blockPos, 17);
        RtAuthorityRecordView replaced = required(
                registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockPos
        );
        events.blockEntity(McAuthorityEventType.BLOCK_ENTITY_ADDED, blockPos, 17);
        RtAuthorityRecordView confirmed = required(
                registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockPos
        );
        check(replaced.generation() > initial.generation(), "same-type BE replacement reused generation");
        check(confirmed.generation() == replaced.generation(),
                "BE add confirmation duplicated replacement generation");
        check(registry.snapshot().blockEntityReplacements() == 1L,
                "BE remove-add replacement diagnostic mismatch");

        events.chunk(McAuthorityEventType.CHUNK_PACKET_APPLIED, chunkKey);
        RtAuthorityRecordView refreshed = required(
                registry, RtAuthorityRecordKind.BLOCK_ENTITY, blockPos
        );
        RtAuthorityRecordView chunk = required(registry, RtAuthorityRecordKind.CHUNK, chunkKey);
        check(refreshed.generation() > confirmed.generation(), "full packet did not replace BE generation");
        check(refreshed.ownerGeneration() == chunk.generation(), "BE retained old chunk generation");
    }

    private static void randomizedHintOrderAlwaysConverges() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        Random random = new Random(0x47_33_ABA_26_2L);
        int keys = 128;
        boolean[] present = new boolean[keys];
        events.level(true);
        for (int index = 0; index < keys; index++) {
            long key = ChunkPos.pack(index - 64, index * 3 - 91);
            world.putChunk(key, -4, 8);
            present[index] = true;
            events.chunk(McAuthorityEventType.CHUNK_ADD_HINT, key);
            events.chunk(McAuthorityEventType.CHUNK_PACKET_APPLIED, key);
        }
        for (int operation = 0; operation < 10_000; operation++) {
            int index = random.nextInt(keys);
            long key = ChunkPos.pack(index - 64, index * 3 - 91);
            boolean finalPresent = random.nextBoolean();
            if (finalPresent) {
                world.putChunk(key, -4, 8);
            } else {
                world.removeChunk(key);
            }
            present[index] = finalPresent;
            McAuthorityEventType first = random.nextBoolean()
                    ? McAuthorityEventType.CHUNK_ADD_HINT
                    : McAuthorityEventType.CHUNK_REMOVED;
            McAuthorityEventType second = first == McAuthorityEventType.CHUNK_ADD_HINT
                    ? McAuthorityEventType.CHUNK_REMOVED
                    : McAuthorityEventType.CHUNK_ADD_HINT;
            events.chunk(first, key);
            if (random.nextBoolean()) events.chunk(second, key);

            RtAuthorityRecordView view = registry.recordView(RtAuthorityRecordKind.CHUNK, key);
            check(view != null, "random reconciliation lost record");
            check((view.state() == RtAuthorityRecordState.ACTIVE) == finalPresent,
                    "random opposite hints diverged from final Storage");
        }
        int expectedActive = 0;
        for (boolean value : present) if (value) expectedActive++;
        check(registry.snapshot().activeChunks() == expectedActive,
                "random reconciliation active count mismatch");
        check(!registry.snapshot().gateFailed(), "random reconciliation failed gate");
    }

    static RtAuthorityRecordView required(
            RtAuthorityRegistry registry,
            RtAuthorityRecordKind kind,
            long key
    ) {
        RtAuthorityRecordView view = registry.recordView(kind, key);
        check(view != null, "missing " + kind + " record for " + key);
        return view;
    }
}
