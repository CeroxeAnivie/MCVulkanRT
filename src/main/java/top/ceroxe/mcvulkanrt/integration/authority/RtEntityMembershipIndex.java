package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/** Entity tracking membership. Visibility and ticking never mutate this index. */
final class RtEntityMembershipIndex {
    static final int MAX_RECORDS = 1 << 17;
    private static final int INITIAL_RECORDS = 1 << 12;

    private final Int2ObjectOpenHashMap<RtEntityRecord> records;
    private final RtAuthorityGenerationClock generations;
    private final RtAuthorityRegistryHealth health;
    private final RtMembershipLifecycle lifecycle;
    private final int maximumRecords;
    private RtEntityRecord retiringHead;
    private RtEntityRecord tombstoneHead;
    private int activeRecords;
    private int tombstoneRecords;

    RtEntityMembershipIndex(
            RtAuthorityGenerationClock generations,
            RtAuthorityRegistryHealth health,
            RtMembershipLifecycle lifecycle,
            int maximumRecords
    ) {
        this.generations = generations;
        this.health = health;
        this.lifecycle = lifecycle;
        this.maximumRecords = maximumRecords;
        this.records = new Int2ObjectOpenHashMap<>(Math.min(maximumRecords, INITIAL_RECORDS));
    }

    void trackingStarted(
            int entityId,
            int typeId,
            long sectionKey,
            long uuidMost,
            long uuidLeast,
            long levelEpoch,
            long sequence
    ) {
        if (entityId < 0 || typeId < 0) {
            health.failInvalid();
            return;
        }
        RtEntityRecord record = records.get(entityId);
        if (record == null) {
            if (records.size() >= maximumRecords && !evictAcknowledgedTombstone()) {
                health.failCapacity(maximumRecords, records.size() + 1L);
                return;
            }
            record = new RtEntityRecord(entityId);
            records.put(entityId, record);
        } else if (record.state == RtAuthorityRecordState.RETIRING
                && record.levelEpoch == levelEpoch) {
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.ENTITY,
                    Integer.toUnsignedLong(record.entityId),
                    record.levelEpoch,
                    record.retiredGeneration,
                    record.generation
            )) {
                health.failReconciliation();
                return;
            }
        } else if (record.state == RtAuthorityRecordState.ACTIVE && record.levelEpoch == levelEpoch) {
            health.entityReplacements++;
            lifecycle.generationSuperseded(
                    RtAuthorityRecordKind.ENTITY,
                    Integer.toUnsignedLong(record.entityId),
                    record.levelEpoch,
                    record.generation
            );
        }
        setState(record, RtAuthorityRecordState.ACTIVE);
        record.levelEpoch = levelEpoch;
        record.generation = generations.next(health);
        record.sectionKey = sectionKey;
        record.uuidMost = uuidMost;
        record.uuidLeast = uuidLeast;
        record.typeId = typeId;
        record.lastMutationSequence = sequence;
    }

    void trackingEnded(
            int entityId,
            long uuidMost,
            long uuidLeast,
            long levelEpoch,
            long sequence
    ) {
        RtEntityRecord record = records.get(entityId);
        if (!matchesActive(record, levelEpoch, uuidMost, uuidLeast)) {
            health.stale(RtAuthorityStaleReason.ENTITY_TRACKING_END_MISMATCH);
            return;
        }
        record.retiredGeneration = record.generation;
        record.generation = generations.next(health);
        setState(record, RtAuthorityRecordState.RETIRING);
        record.lastMutationSequence = sequence;
        lifecycle.generationSuperseded(
                RtAuthorityRecordKind.ENTITY,
                Integer.toUnsignedLong(record.entityId),
                record.levelEpoch,
                record.retiredGeneration
        );
    }

    void sectionChanged(
            int entityId,
            long sectionKey,
            long uuidMost,
            long uuidLeast,
            long levelEpoch,
            long sequence
    ) {
        RtEntityRecord record = records.get(entityId);
        if (!matchesActive(record, levelEpoch, uuidMost, uuidLeast)) {
            health.stale(RtAuthorityStaleReason.ENTITY_SECTION_MISMATCH);
            return;
        }
        if (record.sectionKey != sectionKey) health.entitySectionMoves++;
        record.sectionKey = sectionKey;
        record.lastMutationSequence = sequence;
    }

    boolean acknowledge(long key, long levelEpoch, long generation) {
        if (key < 0L || key > Integer.MAX_VALUE) return false;
        RtEntityRecord record = records.get((int) key);
        if (record == null || record.levelEpoch != levelEpoch || record.generation != generation
                || record.state != RtAuthorityRecordState.RETIRING) return false;
        setState(record, RtAuthorityRecordState.TOMBSTONE);
        return true;
    }

    RtAuthorityRecordView view(long key) {
        if (key < 0L || key > Integer.MAX_VALUE) return null;
        RtEntityRecord record = records.get((int) key);
        return record == null ? null : new RtAuthorityRecordView(
                RtAuthorityRecordKind.ENTITY,
                Integer.toUnsignedLong(record.entityId),
                record.levelEpoch,
                record.generation,
                record.state,
                0L,
                record.sectionKey,
                record.typeId,
                record.uuidMost,
                record.uuidLeast,
                false,
                record.lastMutationSequence
        );
    }

    long activeGeneration(int entityId, int typeId, long uuidMost, long uuidLeast) {
        RtEntityRecord record = records.get(entityId);
        return record != null && record.state == RtAuthorityRecordState.ACTIVE
                && record.typeId == typeId
                && record.uuidMost == uuidMost && record.uuidLeast == uuidLeast
                ? record.generation : 0L;
    }

    void reset() {
        records.clear();
        activeRecords = 0;
        tombstoneRecords = 0;
        retiringHead = null;
        tombstoneHead = null;
    }

    int confirmRetirements(int limit) {
        int confirmed = 0;
        while (retiringHead != null && confirmed < limit) {
            RtEntityRecord record = retiringHead;
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.ENTITY,
                    Integer.toUnsignedLong(record.entityId),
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
            RtEntityRecord candidate = tombstoneHead;
            int key = candidate.entityId;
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

    private static boolean matchesActive(
            RtEntityRecord record,
            long levelEpoch,
            long uuidMost,
            long uuidLeast
    ) {
        return record != null && record.state == RtAuthorityRecordState.ACTIVE
                && record.levelEpoch == levelEpoch
                && record.uuidMost == uuidMost && record.uuidLeast == uuidLeast;
    }

    private void setState(RtEntityRecord record, RtAuthorityRecordState state) {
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

    private void linkRetiring(RtEntityRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = retiringHead;
        if (retiringHead != null) retiringHead.previousRetiring = record;
        retiringHead = record;
    }

    private void unlinkRetiring(RtEntityRecord record) {
        RtEntityRecord previous = record.previousRetiring;
        RtEntityRecord next = record.nextRetiring;
        if (previous == null) retiringHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
        record.retiredGeneration = 0L;
    }

    private void linkTombstone(RtEntityRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = tombstoneHead;
        if (tombstoneHead != null) tombstoneHead.previousRetiring = record;
        tombstoneHead = record;
    }

    private void unlinkTombstone(RtEntityRecord record) {
        RtEntityRecord previous = record.previousRetiring;
        RtEntityRecord next = record.nextRetiring;
        if (previous == null) tombstoneHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
    }

    private boolean evictAcknowledgedTombstone() {
        if (tombstoneHead == null) return false;
        RtEntityRecord candidate = tombstoneHead;
        int key = candidate.entityId;
        long generation = candidate.generation;
        if (records.get(key) != candidate || candidate.state != RtAuthorityRecordState.TOMBSTONE
                || candidate.generation != generation) return false;
        unlinkTombstone(candidate);
        records.remove(key);
        tombstoneRecords--;
        return true;
    }
}
