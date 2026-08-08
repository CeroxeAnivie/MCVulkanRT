package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;

/** Owns Section membership and final emptiness assertions under a Chunk generation. */
final class RtSectionMembershipIndex {
    static final int MAX_RECORDS = 1 << 19;

    private static final int INITIAL_RECORDS = 1 << 17;

    private final Long2ObjectOpenHashMap<RtSectionRecord> records;
    private final RtAuthorityGenerationClock generations;
    private final RtAuthorityRegistryHealth health;
    private final RtMembershipLifecycle lifecycle;
    private final int maximumRecords;
    private final long[] preparedKeys = new long[RtChunkMembershipIndex.MAX_SECTIONS_PER_CHUNK];
    private final boolean[] preparedEmptiness =
            new boolean[RtChunkMembershipIndex.MAX_SECTIONS_PER_CHUNK];
    private long preparedChunkKey;
    private int preparedMinimumSectionY;
    private int preparedSectionCount;
    private int activeRecords;
    private int tombstoneRecords;
    private RtSectionRecord retiringHead;
    private RtSectionRecord tombstoneHead;
    private RtSectionRecord activeHead;
    private long activeMutationSerial;

    RtSectionMembershipIndex(
            RtAuthorityGenerationClock generations,
            RtAuthorityRegistryHealth health,
            RtMembershipLifecycle lifecycle,
            int maximumRecords
    ) {
        this.generations = generations;
        this.health = health;
        this.lifecycle = lifecycle;
        this.maximumRecords = maximumRecords;
        this.records = new Long2ObjectOpenHashMap<>(Math.min(maximumRecords, INITIAL_RECORDS));
    }

    boolean prepareChunk(
            long chunkKey,
            int minimumSectionY,
            int sectionCount,
            RtAuthorityWorldView worldView
    ) {
        int missingRecords = 0;
        int chunkX = net.minecraft.world.level.ChunkPos.getX(chunkKey);
        int chunkZ = net.minecraft.world.level.ChunkPos.getZ(chunkKey);
        for (int index = 0; index < sectionCount; index++) {
            long sectionKey = SectionPos.asLong(chunkX, minimumSectionY + index, chunkZ);
            int emptiness = worldView.sectionEmptiness(sectionKey);
            if (emptiness == RtAuthorityWorldView.ABSENT) {
                health.failReconciliation();
                return false;
            }
            preparedKeys[index] = sectionKey;
            preparedEmptiness[index] = emptiness != 0;
            if (!records.containsKey(sectionKey)) missingRecords++;
        }
        long availableRecords = (long) maximumRecords - records.size() + tombstoneRecords;
        if (missingRecords > availableRecords) {
            health.failCapacity(maximumRecords, (long) records.size() + missingRecords);
            return false;
        }
        preparedChunkKey = chunkKey;
        preparedMinimumSectionY = minimumSectionY;
        preparedSectionCount = sectionCount;
        return true;
    }

    void replacePreparedChunk(
            long chunkKey,
            int oldMinimumSectionY,
            int oldSectionCount,
            int minimumSectionY,
            int sectionCount,
            long levelEpoch,
            long chunkGeneration,
            long sequence
    ) {
        requirePreparedChunk(chunkKey, minimumSectionY, sectionCount);
        retireChunk(chunkKey, oldMinimumSectionY, oldSectionCount, levelEpoch, sequence);
        for (int index = 0; index < sectionCount; index++) {
            activate(
                    preparedKeys[index], levelEpoch, chunkGeneration, sequence,
                    preparedEmptiness[index], true
            );
        }
    }

    void ensurePreparedChunk(
            long chunkKey,
            int minimumSectionY,
            int sectionCount,
            long levelEpoch,
            long chunkGeneration,
            long sequence
    ) {
        requirePreparedChunk(chunkKey, minimumSectionY, sectionCount);
        for (int index = 0; index < sectionCount; index++) {
            long sectionKey = preparedKeys[index];
            RtSectionRecord record = records.get(sectionKey);
            if (record != null && record.state == RtAuthorityRecordState.ACTIVE
                    && record.levelEpoch == levelEpoch && record.chunkGeneration == chunkGeneration) {
                continue;
            }
            activate(
                    sectionKey, levelEpoch, chunkGeneration, sequence,
                    preparedEmptiness[index], true
            );
        }
    }

    void reconcileEmptiness(
            long sectionKey,
            long levelEpoch,
            long chunkGeneration,
            long sequence,
            int emptiness
    ) {
        RtSectionRecord record = records.get(sectionKey);
        boolean needsGeneration = record == null || record.state != RtAuthorityRecordState.ACTIVE
                || record.levelEpoch != levelEpoch || record.chunkGeneration != chunkGeneration;
        activate(sectionKey, levelEpoch, chunkGeneration, sequence, emptiness != 0, needsGeneration);
    }

    void retireChunk(long chunkKey, int minimumSectionY, int sectionCount, long levelEpoch, long sequence) {
        if (sectionCount <= 0) return;
        int chunkX = net.minecraft.world.level.ChunkPos.getX(chunkKey);
        int chunkZ = net.minecraft.world.level.ChunkPos.getZ(chunkKey);
        for (int index = 0; index < sectionCount; index++) {
            RtSectionRecord record = records.get(SectionPos.asLong(chunkX, minimumSectionY + index, chunkZ));
            if (record == null || record.state != RtAuthorityRecordState.ACTIVE
                    || record.levelEpoch != levelEpoch) continue;
            record.retiredGeneration = record.generation;
            record.generation = generations.next(health);
            setState(record, RtAuthorityRecordState.RETIRING);
            record.lastMutationSequence = sequence;
            lifecycle.generationSuperseded(
                    RtAuthorityRecordKind.SECTION,
                    record.sectionKey,
                    record.levelEpoch,
                    record.retiredGeneration
            );
        }
    }

    boolean acknowledge(long key, long levelEpoch, long generation) {
        RtSectionRecord record = records.get(key);
        if (record == null || record.levelEpoch != levelEpoch || record.generation != generation
                || record.state != RtAuthorityRecordState.RETIRING) return false;
        setState(record, RtAuthorityRecordState.TOMBSTONE);
        return true;
    }

    RtAuthorityRecordView view(long key) {
        RtSectionRecord record = records.get(key);
        return record == null ? null : new RtAuthorityRecordView(
                RtAuthorityRecordKind.SECTION,
                record.sectionKey,
                record.levelEpoch,
                record.generation,
                record.state,
                record.chunkGeneration,
                record.sectionKey,
                -1,
                0L,
                0L,
                record.empty,
                record.lastMutationSequence
        );
    }

    void reset() {
        records.clear();
        activeRecords = 0;
        tombstoneRecords = 0;
        retiringHead = null;
        tombstoneHead = null;
        activeHead = null;
        activeMutationSerial++;
    }

    int confirmRetirements(int limit) {
        int confirmed = 0;
        while (retiringHead != null && confirmed < limit) {
            RtSectionRecord record = retiringHead;
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.SECTION,
                    record.sectionKey,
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
            RtSectionRecord candidate = tombstoneHead;
            long key = candidate.sectionKey;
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

    RtSectionRecord activeRecord(long sectionKey, long levelEpoch) {
        RtSectionRecord record = records.get(sectionKey);
        return record != null && record.state == RtAuthorityRecordState.ACTIVE
                && record.levelEpoch == levelEpoch ? record : null;
    }

    RtSectionRecord firstActiveRecord() {
        return activeHead;
    }

    long activeMutationSerial() {
        return activeMutationSerial;
    }

    private void activate(
            long sectionKey,
            long levelEpoch,
            long chunkGeneration,
            long sequence,
            boolean empty,
            boolean assignGeneration
    ) {
        RtSectionRecord record = records.get(sectionKey);
        if (record == null) {
            if (records.size() >= maximumRecords && !evictAcknowledgedTombstone()) {
                health.failCapacity(maximumRecords, records.size() + 1L);
                return;
            }
            record = new RtSectionRecord(sectionKey);
            records.put(sectionKey, record);
            assignGeneration = true;
        }
        if (record.state == RtAuthorityRecordState.RETIRING && record.levelEpoch == levelEpoch) {
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.SECTION,
                    record.sectionKey,
                    record.levelEpoch,
                    record.retiredGeneration,
                    record.generation
            )) {
                health.failReconciliation();
                return;
            }
        }
        if (assignGeneration && record.state == RtAuthorityRecordState.ACTIVE
                && record.levelEpoch == levelEpoch) {
            lifecycle.generationSuperseded(
                    RtAuthorityRecordKind.SECTION,
                    record.sectionKey,
                    record.levelEpoch,
                    record.generation
            );
        }
        setState(record, RtAuthorityRecordState.ACTIVE);
        record.levelEpoch = levelEpoch;
        if (assignGeneration) {
            record.generation = generations.next(health);
            record.geometryInputRevision = 0L;
            record.shadingInputRevision = 0L;
            record.lightRevision = 0L;
            record.biomeTintRevision = 0L;
            record.everNonEmpty = !empty;
        } else if (!empty) {
            // Once this generation could have published geometry, later empty observations must
            // continue through G7/G8 so the stable mesh and instance identities are removed.
            record.everNonEmpty = true;
        }
        record.chunkGeneration = chunkGeneration;
        record.lastMutationSequence = sequence;
        record.empty = empty;
    }

    private void setState(RtSectionRecord record, RtAuthorityRecordState state) {
        if (record.state == state) return;
        if (record.state == RtAuthorityRecordState.ACTIVE) {
            activeRecords--;
            unlinkActive(record);
        }
        if (record.state == RtAuthorityRecordState.TOMBSTONE) {
            tombstoneRecords--;
            unlinkTombstone(record);
        }
        if (record.state == RtAuthorityRecordState.RETIRING) unlinkRetiring(record);
        record.state = state;
        if (state == RtAuthorityRecordState.ACTIVE) {
            activeRecords++;
            linkActive(record);
        }
        if (state == RtAuthorityRecordState.TOMBSTONE) {
            tombstoneRecords++;
            linkTombstone(record);
        }
        if (state == RtAuthorityRecordState.RETIRING) linkRetiring(record);
    }

    private void linkActive(RtSectionRecord record) {
        record.previousActive = null;
        record.nextActive = activeHead;
        if (activeHead != null) activeHead.previousActive = record;
        activeHead = record;
        activeMutationSerial++;
    }

    private void unlinkActive(RtSectionRecord record) {
        RtSectionRecord previous = record.previousActive;
        RtSectionRecord next = record.nextActive;
        if (previous == null) activeHead = next;
        else previous.nextActive = next;
        if (next != null) next.previousActive = previous;
        record.previousActive = null;
        record.nextActive = null;
        activeMutationSerial++;
    }

    private void linkRetiring(RtSectionRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = retiringHead;
        if (retiringHead != null) retiringHead.previousRetiring = record;
        retiringHead = record;
    }

    private void unlinkRetiring(RtSectionRecord record) {
        RtSectionRecord previous = record.previousRetiring;
        RtSectionRecord next = record.nextRetiring;
        if (previous == null) retiringHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
        record.retiredGeneration = 0L;
    }

    private void linkTombstone(RtSectionRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = tombstoneHead;
        if (tombstoneHead != null) tombstoneHead.previousRetiring = record;
        tombstoneHead = record;
    }

    private void unlinkTombstone(RtSectionRecord record) {
        RtSectionRecord previous = record.previousRetiring;
        RtSectionRecord next = record.nextRetiring;
        if (previous == null) tombstoneHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
    }

    private boolean evictAcknowledgedTombstone() {
        if (tombstoneHead == null) return false;
        RtSectionRecord candidate = tombstoneHead;
        long key = candidate.sectionKey;
        long generation = candidate.generation;
        if (records.get(key) != candidate || candidate.state != RtAuthorityRecordState.TOMBSTONE
                || candidate.generation != generation) return false;
        unlinkTombstone(candidate);
        records.remove(key);
        tombstoneRecords--;
        return true;
    }

    private void requirePreparedChunk(long chunkKey, int minimumSectionY, int sectionCount) {
        if (preparedChunkKey != chunkKey || preparedMinimumSectionY != minimumSectionY
                || preparedSectionCount != sectionCount) {
            throw new IllegalStateException("prepared Section owner does not match reconciliation");
        }
    }
}
