package top.ceroxe.mcvulkanrt.integration.actor;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;

import java.util.concurrent.atomic.AtomicReferenceArray;

/** Bounded BE table; invisible entries persist by tracking generation, never by visible list. */
final class RtBlockEntityFrameStateTable {
    static final int MAX_RECORDS = 1 << 18;
    private static final int TABLE_CAPACITY = MAX_RECORDS << 1;
    private static final int TABLE_MASK = TABLE_CAPACITY - 1;
    private static final int MAX_SNAPSHOT_RETRIES = 64;
    private static final Record TOMBSTONE = new Record(0L);

    private final AtomicReferenceArray<Record> records = new AtomicReferenceArray<>(TABLE_CAPACITY);
    private int size;

    boolean reconcile(RtAuthorityRecordView view) {
        long blockPos = view.key();
        if (view.state() != RtAuthorityRecordState.ACTIVE) {
            return remove(blockPos) != null;
        }
        Record record = find(blockPos);
        if (record == null) {
            if (size >= MAX_RECORDS) return false;
            record = new Record(blockPos);
            record.admit(view);
            if (!insert(record)) return false;
            size++;
            return true;
        }
        record.admit(view);
        return true;
    }

    boolean updateVisible(
            long blockPos,
            long generation,
            long revision,
            long frameSequence,
            int blockStateId,
            int packedLight,
            int breakingProgress,
            int renderStateClassId,
            boolean globallyRendered
    ) {
        Record record = find(blockPos);
        if (record == null || record.generation != generation) return false;
        record.stamp = -revision;
        record.blockStateId = blockStateId;
        record.packedLight = packedLight;
        record.breakingProgress = breakingProgress;
        record.renderStateClassId = renderStateClassId;
        record.globallyRendered = globallyRendered;
        record.lastVisibleFrame = frameSequence;
        record.revision = revision;
        record.stamp = revision;
        return true;
    }

    RtBlockEntityFrameStateSnapshot snapshot(long blockPos) {
        Record record = find(blockPos);
        if (record == null) return null;
        for (int retry = 0; retry < MAX_SNAPSHOT_RETRIES; retry++) {
            long first = record.stamp;
            if (first <= 0L) continue;
            RtBlockEntityFrameStateSnapshot snapshot = record.copy(first);
            if (record.stamp == first) return snapshot;
        }
        return null;
    }

    boolean accepts(long blockPos, long generation) {
        Record record = find(blockPos);
        return record != null && record.generation == generation;
    }

    long generation(long blockPos) {
        Record record = find(blockPos);
        return record == null ? 0L : record.generation;
    }

    boolean retire(long blockPos, long levelEpoch, long generation) {
        Record record = find(blockPos);
        if (record == null || record.levelEpoch != levelEpoch || record.generation != generation) {
            return false;
        }
        return remove(blockPos) == record;
    }

    int size() {
        return size;
    }

    void clear() {
        for (int index = 0; index < TABLE_CAPACITY; index++) records.set(index, null);
        size = 0;
    }

    private Record find(long blockPos) {
        int index = mix(blockPos) & TABLE_MASK;
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Record candidate = records.get(index);
            if (candidate == null) return null;
            if (candidate != TOMBSTONE && candidate.blockPos == blockPos) return candidate;
            index = index + 1 & TABLE_MASK;
        }
        return null;
    }

    private boolean insert(Record record) {
        int index = mix(record.blockPos) & TABLE_MASK;
        int tombstoneIndex = -1;
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Record candidate = records.get(index);
            if (candidate == null) {
                records.set(tombstoneIndex >= 0 ? tombstoneIndex : index, record);
                return true;
            }
            if (candidate == TOMBSTONE && tombstoneIndex < 0) tombstoneIndex = index;
            index = index + 1 & TABLE_MASK;
        }
        if (tombstoneIndex < 0) return false;
        records.set(tombstoneIndex, record);
        return true;
    }

    private Record remove(long blockPos) {
        int index = mix(blockPos) & TABLE_MASK;
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Record candidate = records.get(index);
            if (candidate == null) return null;
            if (candidate != TOMBSTONE && candidate.blockPos == blockPos) {
                records.set(index, TOMBSTONE);
                size--;
                return candidate;
            }
            index = index + 1 & TABLE_MASK;
        }
        return null;
    }

    private static int mix(long value) {
        long mixed = value * 0x9E3779B97F4A7C15L;
        mixed ^= mixed >>> 32;
        mixed *= 0xC2B2AE3D27D4EB4FL;
        return (int) (mixed ^ mixed >>> 29);
    }

    private static final class Record {
        final long blockPos;
        volatile long stamp;
        int typeId;
        int blockStateId;
        long levelEpoch;
        long generation;
        long revision;
        long lastVisibleFrame;
        int packedLight;
        int breakingProgress = -1;
        int renderStateClassId;
        boolean globallyRendered;

        Record(long blockPos) {
            this.blockPos = blockPos;
        }

        void admit(RtAuthorityRecordView view) {
            long admissionRevision = Math.max(1L, stamp + 1L);
            stamp = -admissionRevision;
            typeId = view.typeId();
            levelEpoch = view.levelEpoch();
            generation = view.generation();
            blockStateId = -1;
            packedLight = 0;
            breakingProgress = -1;
            renderStateClassId = 0;
            globallyRendered = false;
            lastVisibleFrame = 0L;
            revision = admissionRevision;
            stamp = admissionRevision;
        }

        RtBlockEntityFrameStateSnapshot copy(long observedRevision) {
            return new RtBlockEntityFrameStateSnapshot(
                    blockPos, typeId, blockStateId, levelEpoch, generation,
                    observedRevision, lastVisibleFrame, packedLight, breakingProgress,
                    renderStateClassId, globallyRendered
            );
        }
    }
}
