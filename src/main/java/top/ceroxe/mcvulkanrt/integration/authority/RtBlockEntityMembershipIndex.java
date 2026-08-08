package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/** Maintains BlockEntity membership by BlockPos and the owning Chunk generation. */
final class RtBlockEntityMembershipIndex {
    static final int MAX_RECORDS = 1 << 18;
    static final int MAX_RECORDS_PER_CHUNK_RECONCILIATION = 1 << 12;
    private static final int INITIAL_RECORDS = 1 << 12;

    private final Long2ObjectOpenHashMap<RtBlockEntityRecord> records;
    private final Long2ObjectOpenHashMap<LongOpenHashSet> activeKeysByChunk;
    private final RtAuthorityGenerationClock generations;
    private final RtAuthorityRegistryHealth health;
    private final RtMembershipLifecycle lifecycle;
    private final int maximumRecords;
    private final long[] preparedKeys = new long[MAX_RECORDS_PER_CHUNK_RECONCILIATION];
    private final int[] preparedTypeIds = new int[MAX_RECORDS_PER_CHUNK_RECONCILIATION];
    private final RtAuthorityWorldView.BlockEntityConsumer preparationConsumer = this::prepareRecord;
    private long preparedChunkKey;
    private int expectedPreparedRecords;
    private int preparedRecords;
    private int missingPreparedRecords;
    private boolean preparationFailed;
    private int activeRecords;
    private int tombstoneRecords;
    private RtBlockEntityRecord retiringHead;
    private RtBlockEntityRecord tombstoneHead;

    RtBlockEntityMembershipIndex(
            RtAuthorityGenerationClock generations,
            RtAuthorityRegistryHealth health,
            RtMembershipLifecycle lifecycle,
            int maximumRecords
    ) {
        this.generations = generations;
        this.health = health;
        this.lifecycle = lifecycle;
        this.maximumRecords = maximumRecords;
        int initial = Math.min(maximumRecords, INITIAL_RECORDS);
        this.records = new Long2ObjectOpenHashMap<>(initial);
        this.activeKeysByChunk = new Long2ObjectOpenHashMap<>(initial);
    }

    int prepareChunk(long chunkKey, RtAuthorityWorldView worldView) {
        int blockEntityCount = worldView.blockEntityCount(chunkKey);
        if (blockEntityCount < 0) {
            health.failReconciliation();
            return -1;
        }
        if (blockEntityCount > MAX_RECORDS_PER_CHUNK_RECONCILIATION) {
            health.failCapacity(MAX_RECORDS_PER_CHUNK_RECONCILIATION, blockEntityCount);
            return -1;
        }
        preparedChunkKey = chunkKey;
        expectedPreparedRecords = blockEntityCount;
        preparedRecords = 0;
        missingPreparedRecords = 0;
        preparationFailed = false;
        worldView.forEachBlockEntity(chunkKey, preparationConsumer);
        if (preparationFailed || preparedRecords != expectedPreparedRecords) {
            health.failReconciliation();
            return -1;
        }
        long availableRecords = (long) maximumRecords - records.size() + tombstoneRecords;
        if (missingPreparedRecords > availableRecords) {
            health.failCapacity(
                    maximumRecords,
                    (long) records.size() + missingPreparedRecords
            );
            return -1;
        }
        return blockEntityCount;
    }

    void reconcilePreparedChunk(
            long chunkKey,
            long levelEpoch,
            long chunkGeneration,
            long sequence,
            int blockEntityCount
    ) {
        if (preparedChunkKey != chunkKey || preparedRecords != blockEntityCount) {
            throw new IllegalStateException("prepared BlockEntity owner does not match reconciliation");
        }
        retireChunk(chunkKey, levelEpoch, sequence);
        for (int index = 0; index < preparedRecords; index++) {
            activate(
                    preparedKeys[index], preparedTypeIds[index], levelEpoch,
                    chunkGeneration, sequence, true
            );
        }
    }

    void reconcileEvent(
            McAuthorityEventType eventType,
            long blockPos,
            long levelEpoch,
            long chunkGeneration,
            long sequence,
            RtAuthorityWorldView worldView
    ) {
        int finalType = worldView.blockEntityType(blockPos);
        if (finalType == RtAuthorityWorldView.ABSENT) {
            retire(blockPos, levelEpoch, sequence);
            return;
        }

        RtBlockEntityRecord existing = records.get(blockPos);
        boolean replacement = existing != null && existing.state == RtAuthorityRecordState.ACTIVE
                && existing.levelEpoch == levelEpoch;
        if (eventType == McAuthorityEventType.BLOCK_ENTITY_ADDED && replacement
                && existing.awaitingAddConfirmation && existing.typeId == finalType
                && existing.chunkGeneration == chunkGeneration) {
            existing.awaitingAddConfirmation = false;
            existing.lastMutationSequence = sequence;
            return;
        }
        // An owner remove with a final member at the same position is remove->add ABA. An add
        // callback is itself a new owner admission even when type and position are unchanged.
        if (eventType == McAuthorityEventType.BLOCK_ENTITY_REMOVED || replacement) {
            health.blockEntityReplacements++;
        }
        activate(blockPos, finalType, levelEpoch, chunkGeneration, sequence, false);
        RtBlockEntityRecord current = records.get(blockPos);
        if (current != null) {
            current.awaitingAddConfirmation = eventType == McAuthorityEventType.BLOCK_ENTITY_REMOVED;
        }
    }

    void retireChunk(long chunkKey, long levelEpoch, long sequence) {
        LongOpenHashSet keys = activeKeysByChunk.remove(chunkKey);
        if (keys == null) return;
        LongIterator iterator = keys.iterator();
        while (iterator.hasNext()) {
            long blockPos = iterator.nextLong();
            RtBlockEntityRecord record = records.get(blockPos);
            if (record == null || record.state != RtAuthorityRecordState.ACTIVE
                    || record.levelEpoch != levelEpoch) continue;
            record.retiredGeneration = record.generation;
            record.generation = generations.next(health);
            setState(record, RtAuthorityRecordState.RETIRING);
            record.lastMutationSequence = sequence;
            lifecycle.generationSuperseded(
                    RtAuthorityRecordKind.BLOCK_ENTITY,
                    record.blockPos,
                    record.levelEpoch,
                    record.retiredGeneration
            );
        }
    }

    boolean acknowledge(long key, long levelEpoch, long generation) {
        RtBlockEntityRecord record = records.get(key);
        if (record == null || record.levelEpoch != levelEpoch || record.generation != generation
                || record.state != RtAuthorityRecordState.RETIRING) return false;
        setState(record, RtAuthorityRecordState.TOMBSTONE);
        return true;
    }

    RtAuthorityRecordView view(long key) {
        RtBlockEntityRecord record = records.get(key);
        return record == null ? null : new RtAuthorityRecordView(
                RtAuthorityRecordKind.BLOCK_ENTITY,
                record.blockPos,
                record.levelEpoch,
                record.generation,
                record.state,
                record.chunkGeneration,
                record.blockPos,
                record.typeId,
                0L,
                0L,
                false,
                record.lastMutationSequence
        );
    }

    long activeGeneration(long blockPos, int typeId) {
        RtBlockEntityRecord record = records.get(blockPos);
        return record != null && record.state == RtAuthorityRecordState.ACTIVE
                && record.typeId == typeId ? record.generation : 0L;
    }

    void reset() {
        records.clear();
        activeKeysByChunk.clear();
        activeRecords = 0;
        tombstoneRecords = 0;
        retiringHead = null;
        tombstoneHead = null;
    }

    int confirmRetirements(int limit) {
        int confirmed = 0;
        while (retiringHead != null && confirmed < limit) {
            RtBlockEntityRecord record = retiringHead;
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.BLOCK_ENTITY,
                    record.blockPos,
                    record.levelEpoch,
                    record.retiredGeneration,
                    record.generation
            )) break;
            setState(record, RtAuthorityRecordState.TOMBSTONE);
            confirmed++;
        }
        return confirmed;
    }

    int reclaimAcknowledgedTombstones(int limit) {
        int processed = 0;
        while (tombstoneHead != null && processed < limit) {
            RtBlockEntityRecord candidate = tombstoneHead;
            long key = candidate.blockPos;
            long generation = candidate.generation;
            if (records.get(key) != candidate
                    || candidate.state != RtAuthorityRecordState.TOMBSTONE) {
                health.failReconciliation();
                break;
            }
            unlinkTombstone(candidate);
            if (candidate.generation == generation) records.remove(key);
            tombstoneRecords--;
            processed++;
        }
        return processed;
    }

    int reclamationDebt() {
        return tombstoneRecords;
    }

    int size() {
        return records.size();
    }

    int activeCount() {
        return activeRecords;
    }

    int retiringCount() {
        return records.size() - activeRecords - tombstoneRecords;
    }

    int tombstoneCount() {
        return tombstoneRecords;
    }

    private void prepareRecord(long blockPos, int typeId) {
        if (preparationFailed) return;
        if (preparedRecords >= expectedPreparedRecords || chunkKey(blockPos) != preparedChunkKey
                || typeId < 0) {
            preparationFailed = true;
            return;
        }
        preparedKeys[preparedRecords] = blockPos;
        preparedTypeIds[preparedRecords] = typeId;
        preparedRecords++;
        if (!records.containsKey(blockPos)) missingPreparedRecords++;
    }

    private void activate(
            long blockPos,
            int typeId,
            long levelEpoch,
            long chunkGeneration,
            long sequence,
            boolean awaitingAddConfirmation
    ) {
        RtBlockEntityRecord record = records.get(blockPos);
        if (record == null) {
            if (records.size() >= maximumRecords && !evictAcknowledgedTombstone()) {
                health.failCapacity(maximumRecords, records.size() + 1L);
                return;
            }
            record = new RtBlockEntityRecord(blockPos);
            records.put(blockPos, record);
        } else if (record.state == RtAuthorityRecordState.RETIRING
                && record.levelEpoch == levelEpoch) {
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.BLOCK_ENTITY,
                    record.blockPos,
                    record.levelEpoch,
                    record.retiredGeneration,
                    record.generation
            )) {
                health.failReconciliation();
                return;
            }
        } else if (record.state == RtAuthorityRecordState.ACTIVE
                && record.levelEpoch == levelEpoch) {
            lifecycle.generationSuperseded(
                    RtAuthorityRecordKind.BLOCK_ENTITY,
                    record.blockPos,
                    record.levelEpoch,
                    record.generation
            );
        }
        setState(record, RtAuthorityRecordState.ACTIVE);
        record.levelEpoch = levelEpoch;
        record.generation = generations.next(health);
        record.chunkGeneration = chunkGeneration;
        record.typeId = typeId;
        record.lastMutationSequence = sequence;
        // A final-state Chunk scan can observe a BE before Fabric's corresponding LOAD
        // callback reaches G3. That later callback confirms the same owner admission; it
        // must not manufacture a replacement generation or inflate replacement telemetry.
        record.awaitingAddConfirmation = awaitingAddConfirmation;
        activeKeysByChunk.computeIfAbsent(chunkKey(blockPos), ignored -> new LongOpenHashSet()).add(blockPos);
    }

    private void retire(long blockPos, long levelEpoch, long sequence) {
        RtBlockEntityRecord record = records.get(blockPos);
        if (record == null || record.state != RtAuthorityRecordState.ACTIVE
                || record.levelEpoch != levelEpoch) return;
        record.retiredGeneration = record.generation;
        record.generation = generations.next(health);
        setState(record, RtAuthorityRecordState.RETIRING);
        record.lastMutationSequence = sequence;
        lifecycle.generationSuperseded(
                RtAuthorityRecordKind.BLOCK_ENTITY,
                record.blockPos,
                record.levelEpoch,
                record.retiredGeneration
        );
        LongOpenHashSet keys = activeKeysByChunk.get(chunkKey(blockPos));
        if (keys != null) {
            keys.remove(blockPos);
            if (keys.isEmpty()) activeKeysByChunk.remove(chunkKey(blockPos));
        }
    }

    private void setState(RtBlockEntityRecord record, RtAuthorityRecordState state) {
        if (record.state == state) return;
        if (record.state == RtAuthorityRecordState.ACTIVE) activeRecords--;
        if (record.state == RtAuthorityRecordState.TOMBSTONE) {
            tombstoneRecords--;
            unlinkTombstone(record);
        }
        if (record.state == RtAuthorityRecordState.RETIRING) unlinkRetiring(record);
        record.state = state;
        if (state == RtAuthorityRecordState.ACTIVE) activeRecords++;
        if (state == RtAuthorityRecordState.TOMBSTONE) {
            tombstoneRecords++;
            linkTombstone(record);
        }
        if (state == RtAuthorityRecordState.RETIRING) linkRetiring(record);
    }

    private void linkRetiring(RtBlockEntityRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = retiringHead;
        if (retiringHead != null) retiringHead.previousRetiring = record;
        retiringHead = record;
    }

    private void unlinkRetiring(RtBlockEntityRecord record) {
        RtBlockEntityRecord previous = record.previousRetiring;
        RtBlockEntityRecord next = record.nextRetiring;
        if (previous == null) retiringHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
        record.retiredGeneration = 0L;
    }

    private void linkTombstone(RtBlockEntityRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = tombstoneHead;
        if (tombstoneHead != null) tombstoneHead.previousRetiring = record;
        tombstoneHead = record;
    }

    private void unlinkTombstone(RtBlockEntityRecord record) {
        RtBlockEntityRecord previous = record.previousRetiring;
        RtBlockEntityRecord next = record.nextRetiring;
        if (previous == null) tombstoneHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
    }

    private boolean evictAcknowledgedTombstone() {
        if (tombstoneHead == null) return false;
        RtBlockEntityRecord candidate = tombstoneHead;
        long key = candidate.blockPos;
        long generation = candidate.generation;
        if (records.get(key) != candidate || candidate.state != RtAuthorityRecordState.TOMBSTONE
                || candidate.generation != generation) return false;
        unlinkTombstone(candidate);
        records.remove(key);
        tombstoneRecords--;
        return true;
    }

    static long chunkKey(long blockPos) {
        return ChunkPos.pack(
                SectionPos.blockToSectionCoord(BlockPos.getX(blockPos)),
                SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos))
        );
    }
}
