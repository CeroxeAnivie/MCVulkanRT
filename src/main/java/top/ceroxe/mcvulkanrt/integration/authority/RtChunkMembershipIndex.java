package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/** Coordinates Chunk membership with its Section and BlockEntity child records. */
final class RtChunkMembershipIndex {
    static final int MAX_RECORDS = 1 << 14;
    static final int MAX_SECTIONS_PER_CHUNK = 64;
    private static final int INITIAL_RECORDS = 1 << 13;

    private final Long2ObjectOpenHashMap<RtChunkRecord> records;
    private final RtAuthorityGenerationClock generations;
    private final RtAuthorityRegistryHealth health;
    private final RtMembershipLifecycle lifecycle;
    private final RtAuthorityWorldView worldView;
    private final RtSectionMembershipIndex sections;
    private final RtBlockEntityMembershipIndex blockEntities;
    private final int maximumRecords;
    private int activeRecords;
    private int tombstoneRecords;
    private RtChunkRecord retiringHead;
    private RtChunkRecord tombstoneHead;

    RtChunkMembershipIndex(
            RtAuthorityGenerationClock generations,
            RtAuthorityRegistryHealth health,
            RtAuthorityWorldView worldView,
            RtMembershipLifecycle lifecycle,
            RtAuthorityRegistryLimits limits
    ) {
        this.generations = generations;
        this.health = health;
        this.lifecycle = lifecycle;
        this.worldView = worldView;
        this.records = new Long2ObjectOpenHashMap<>(Math.min(limits.chunks(), INITIAL_RECORDS));
        this.sections = new RtSectionMembershipIndex(
                generations, health, lifecycle, limits.sections()
        );
        this.blockEntities = new RtBlockEntityMembershipIndex(
                generations, health, lifecycle, limits.blockEntities()
        );
        this.maximumRecords = limits.chunks();
    }

    int reconcileChunk(McAuthorityEventType eventType, long chunkKey, long levelEpoch, long sequence) {
        int sectionCount = worldView.sectionCount(chunkKey);
        if (sectionCount == RtAuthorityWorldView.ABSENT) {
            retire(chunkKey, levelEpoch, sequence);
            return 1;
        }
        int minimumSectionY = worldView.minimumSectionY(chunkKey);
        if (sectionCount <= 0 || sectionCount > MAX_SECTIONS_PER_CHUNK
                || minimumSectionY == RtAuthorityWorldView.ABSENT) {
            health.failReconciliation();
            return 1;
        }

        RtChunkRecord record = records.get(chunkKey);
        boolean active = record != null && record.state == RtAuthorityRecordState.ACTIVE
                && record.levelEpoch == levelEpoch;
        int blockEntityWork = 0;
        switch (eventType) {
            case CHUNK_ADD_HINT -> {
                if (active) {
                    if (!sections.prepareChunk(
                            chunkKey, record.minimumSectionY, record.sectionCount, worldView
                    )) return 1;
                    record.lastMutationSequence = sequence;
                    sections.ensurePreparedChunk(
                            chunkKey, record.minimumSectionY, record.sectionCount,
                            levelEpoch, record.generation, sequence
                    );
                } else {
                    blockEntityWork = activate(
                            record, chunkKey, minimumSectionY, sectionCount, levelEpoch, sequence, true
                    );
                }
            }
            case CHUNK_PACKET_APPLIED -> {
                if (active && record.awaitingInitialPacket) {
                    // Storage.onChunkAdded is inside the same successful packet application.
                    // The later Fabric packet callback confirms that admission; it is not a
                    // second content refresh and therefore must not allocate another generation.
                    if (!sections.prepareChunk(
                            chunkKey, record.minimumSectionY, record.sectionCount, worldView
                    )) return 1;
                    record.awaitingInitialPacket = false;
                    record.lastMutationSequence = sequence;
                    sections.ensurePreparedChunk(
                            chunkKey, record.minimumSectionY, record.sectionCount,
                            levelEpoch, record.generation, sequence
                    );
                } else {
                    if (active) health.chunkRefreshes++;
                    blockEntityWork = activate(
                            record, chunkKey, minimumSectionY, sectionCount, levelEpoch, sequence, false
                    );
                }
            }
            case CHUNK_REMOVED -> {
                if (active) health.chunkReplacements++;
                // A remove callback with a final Storage member proves remove->add ABA. The
                // following add/packet hints merely confirm this already-created generation.
                blockEntityWork = activate(
                        record, chunkKey, minimumSectionY, sectionCount, levelEpoch, sequence, true
                );
            }
            default -> health.failInvalid();
        }
        return Math.max(1, sectionCount + blockEntityWork);
    }

    void reconcileSection(long sectionKey, long levelEpoch, long sequence) {
        long chunkKey = ChunkPos.pack(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
        int sectionCount = worldView.sectionCount(chunkKey);
        if (sectionCount == RtAuthorityWorldView.ABSENT) {
            retire(chunkKey, levelEpoch, sequence);
            return;
        }
        int minimumSectionY = worldView.minimumSectionY(chunkKey);
        if (sectionCount <= 0 || sectionCount > MAX_SECTIONS_PER_CHUNK
                || minimumSectionY == RtAuthorityWorldView.ABSENT) {
            health.failReconciliation();
            return;
        }
        RtChunkRecord chunk = records.get(chunkKey);
        if (chunk == null || chunk.state != RtAuthorityRecordState.ACTIVE
                || chunk.levelEpoch != levelEpoch) {
            activate(chunk, chunkKey, minimumSectionY, sectionCount, levelEpoch, sequence, false);
            chunk = records.get(chunkKey);
            if (chunk == null || chunk.state != RtAuthorityRecordState.ACTIVE) return;
        }
        int emptiness = worldView.sectionEmptiness(sectionKey);
        if (emptiness == RtAuthorityWorldView.ABSENT) {
            health.failReconciliation();
            return;
        }
        sections.reconcileEmptiness(sectionKey, levelEpoch, chunk.generation, sequence, emptiness);
    }

    boolean hasActiveBlockEntityOwner(long blockPos, long levelEpoch) {
        RtChunkRecord chunk = records.get(RtBlockEntityMembershipIndex.chunkKey(blockPos));
        return chunk != null && chunk.state == RtAuthorityRecordState.ACTIVE
                && chunk.levelEpoch == levelEpoch;
    }

    void reconcileBlockEntity(
            McAuthorityEventType eventType,
            long blockPos,
            long levelEpoch,
            long sequence
    ) {
        long chunkKey = RtBlockEntityMembershipIndex.chunkKey(blockPos);
        RtChunkRecord chunk = records.get(chunkKey);
        if (chunk == null || chunk.state != RtAuthorityRecordState.ACTIVE
                || chunk.levelEpoch != levelEpoch) {
            throw new IllegalStateException("BlockEntity reconciliation requires an active owner Chunk");
        }
        blockEntities.reconcileEvent(
                eventType, blockPos, levelEpoch, chunk.generation, sequence, worldView
        );
    }

    boolean acknowledge(RtAuthorityRecordKind kind, long key, long levelEpoch, long generation) {
        return switch (kind) {
            case CHUNK -> acknowledgeChunk(key, levelEpoch, generation);
            case SECTION -> sections.acknowledge(key, levelEpoch, generation);
            case BLOCK_ENTITY -> blockEntities.acknowledge(key, levelEpoch, generation);
            case ENTITY -> false;
        };
    }

    RtAuthorityRecordView view(RtAuthorityRecordKind kind, long key) {
        return switch (kind) {
            case CHUNK -> viewChunk(key);
            case SECTION -> sections.view(key);
            case BLOCK_ENTITY -> blockEntities.view(key);
            case ENTITY -> null;
        };
    }

    long activeBlockEntityGeneration(long blockPos, int typeId) {
        return blockEntities.activeGeneration(blockPos, typeId);
    }

    void reset() {
        records.clear();
        sections.reset();
        blockEntities.reset();
        activeRecords = 0;
        tombstoneRecords = 0;
        retiringHead = null;
        tombstoneHead = null;
    }

    int confirmRetirements(int limit) {
        int confirmed = sections.confirmRetirements(limit);
        if (confirmed < limit) {
            confirmed += blockEntities.confirmRetirements(limit - confirmed);
        }
        while (retiringHead != null && confirmed < limit) {
            RtChunkRecord record = retiringHead;
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.CHUNK,
                    record.chunkKey,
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
        int processed = sections.reclaimAcknowledgedTombstones(limit);
        if (processed < limit) {
            processed += blockEntities.reclaimAcknowledgedTombstones(limit - processed);
        }
        while (tombstoneHead != null && processed < limit) {
            RtChunkRecord candidate = tombstoneHead;
            long key = candidate.chunkKey;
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
        return tombstoneRecords
                + sections.reclamationDebt()
                + blockEntities.reclamationDebt();
    }

    int chunkSize() {
        return records.size();
    }

    int activeChunks() {
        return activeRecords;
    }

    int sectionSize() {
        return sections.size();
    }

    int activeSections() {
        return sections.activeCount();
    }

    int blockEntitySize() {
        return blockEntities.size();
    }

    int activeBlockEntities() {
        return blockEntities.activeCount();
    }

    int retiringCount() {
        return records.size() - activeRecords - tombstoneRecords
                + sections.retiringCount() + blockEntities.retiringCount();
    }

    int tombstoneCount() {
        return tombstoneRecords + sections.tombstoneCount() + blockEntities.tombstoneCount();
    }

    RtChunkRecord activeChunk(long chunkKey, long levelEpoch) {
        RtChunkRecord record = records.get(chunkKey);
        return record != null && record.state == RtAuthorityRecordState.ACTIVE
                && record.levelEpoch == levelEpoch ? record : null;
    }

    RtSectionRecord activeSection(long sectionKey, long levelEpoch) {
        return sections.activeRecord(sectionKey, levelEpoch);
    }

    RtSectionRecord firstActiveSection() {
        return sections.firstActiveRecord();
    }

    long activeSectionMutationSerial() {
        return sections.activeMutationSerial();
    }

    private int activate(
            RtChunkRecord record,
            long chunkKey,
            int minimumSectionY,
            int sectionCount,
            long levelEpoch,
            long sequence,
            boolean awaitingInitialPacket
    ) {
        if (!sections.prepareChunk(chunkKey, minimumSectionY, sectionCount, worldView)) return 0;
        int blockEntityCount = blockEntities.prepareChunk(chunkKey, worldView);
        if (blockEntityCount < 0) return 0;
        if (record == null) {
            if (records.size() >= maximumRecords && !evictAcknowledgedTombstone()) {
                health.failCapacity(maximumRecords, records.size() + 1L);
                return 0;
            }
            record = new RtChunkRecord(chunkKey);
            records.put(chunkKey, record);
        }
        int oldMinimumSectionY = record.minimumSectionY;
        int oldSectionCount = record.sectionCount;
        boolean wasActive = record.state == RtAuthorityRecordState.ACTIVE
                && record.levelEpoch == levelEpoch;
        if (record.state == RtAuthorityRecordState.RETIRING && record.levelEpoch == levelEpoch) {
            if (!lifecycle.releaseRetirement(
                    RtAuthorityRecordKind.CHUNK,
                    record.chunkKey,
                    record.levelEpoch,
                    record.retiredGeneration,
                    record.generation
            )) {
                health.failReconciliation();
                return 0;
            }
        }
        if (wasActive) {
            lifecycle.generationSuperseded(
                    RtAuthorityRecordKind.CHUNK,
                    record.chunkKey,
                    record.levelEpoch,
                    record.generation
            );
        }
        setState(record, RtAuthorityRecordState.ACTIVE);
        record.levelEpoch = levelEpoch;
        record.generation = generations.next(health);
        record.minimumSectionY = minimumSectionY;
        record.sectionCount = sectionCount;
        record.awaitingInitialPacket = awaitingInitialPacket;
        record.expectedLightTicket = 0L;
        record.stagedLightTicket = 0L;
        record.committedLightTicket = 0L;
        record.lightCommitSerial = 0L;
        record.lastMutationSequence = sequence;
        sections.replacePreparedChunk(
                chunkKey,
                wasActive ? oldMinimumSectionY : 0,
                wasActive ? oldSectionCount : 0,
                minimumSectionY,
                sectionCount,
                levelEpoch,
                record.generation,
                sequence
        );
        blockEntities.reconcilePreparedChunk(
                chunkKey, levelEpoch, record.generation, sequence, blockEntityCount
        );
        return blockEntityCount;
    }

    private void retire(long chunkKey, long levelEpoch, long sequence) {
        RtChunkRecord record = records.get(chunkKey);
        if (record == null || record.state != RtAuthorityRecordState.ACTIVE
                || record.levelEpoch != levelEpoch) return;
        sections.retireChunk(
                chunkKey, record.minimumSectionY, record.sectionCount, levelEpoch, sequence
        );
        blockEntities.retireChunk(chunkKey, levelEpoch, sequence);
        record.retiredGeneration = record.generation;
        record.generation = generations.next(health);
        setState(record, RtAuthorityRecordState.RETIRING);
        record.awaitingInitialPacket = false;
        record.expectedLightTicket = 0L;
        record.stagedLightTicket = 0L;
        record.committedLightTicket = 0L;
        record.lightCommitSerial = 0L;
        record.lastMutationSequence = sequence;
        lifecycle.generationSuperseded(
                RtAuthorityRecordKind.CHUNK,
                record.chunkKey,
                record.levelEpoch,
                record.retiredGeneration
        );
    }

    private boolean acknowledgeChunk(long key, long levelEpoch, long generation) {
        RtChunkRecord record = records.get(key);
        if (record == null || record.levelEpoch != levelEpoch || record.generation != generation
                || record.state != RtAuthorityRecordState.RETIRING) return false;
        setState(record, RtAuthorityRecordState.TOMBSTONE);
        return true;
    }

    private RtAuthorityRecordView viewChunk(long key) {
        RtChunkRecord record = records.get(key);
        return record == null ? null : new RtAuthorityRecordView(
                RtAuthorityRecordKind.CHUNK,
                record.chunkKey,
                record.levelEpoch,
                record.generation,
                record.state,
                0L,
                record.chunkKey,
                -1,
                0L,
                0L,
                false,
                record.lastMutationSequence
        );
    }

    private void setState(RtChunkRecord record, RtAuthorityRecordState state) {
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

    private void linkRetiring(RtChunkRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = retiringHead;
        if (retiringHead != null) retiringHead.previousRetiring = record;
        retiringHead = record;
    }

    private void unlinkRetiring(RtChunkRecord record) {
        RtChunkRecord previous = record.previousRetiring;
        RtChunkRecord next = record.nextRetiring;
        if (previous == null) retiringHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
        record.retiredGeneration = 0L;
    }

    private void linkTombstone(RtChunkRecord record) {
        record.previousRetiring = null;
        record.nextRetiring = tombstoneHead;
        if (tombstoneHead != null) tombstoneHead.previousRetiring = record;
        tombstoneHead = record;
    }

    private void unlinkTombstone(RtChunkRecord record) {
        RtChunkRecord previous = record.previousRetiring;
        RtChunkRecord next = record.nextRetiring;
        if (previous == null) tombstoneHead = next;
        else previous.nextRetiring = next;
        if (next != null) next.previousRetiring = previous;
        record.previousRetiring = null;
        record.nextRetiring = null;
    }

    private boolean evictAcknowledgedTombstone() {
        if (tombstoneHead == null) return false;
        RtChunkRecord candidate = tombstoneHead;
        long key = candidate.chunkKey;
        long generation = candidate.generation;
        if (records.get(key) != candidate || candidate.state != RtAuthorityRecordState.TOMBSTONE
                || candidate.generation != generation) return false;
        unlinkTombstone(candidate);
        records.remove(key);
        tombstoneRecords--;
        return true;
    }
}
