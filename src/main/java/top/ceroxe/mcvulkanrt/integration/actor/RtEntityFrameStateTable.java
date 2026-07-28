package top.ceroxe.mcvulkanrt.integration.actor;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;

import java.util.concurrent.atomic.AtomicReferenceArray;

/** Bounded entity table. Records are allocated only at tracking-generation admission. */
final class RtEntityFrameStateTable {
    static final int MAX_RECORDS = 1 << 17;
    private static final int TABLE_CAPACITY = MAX_RECORDS << 1;
    private static final int TABLE_MASK = TABLE_CAPACITY - 1;
    private static final int MAX_SNAPSHOT_RETRIES = 64;
    private static final Record TOMBSTONE = new Record(-1);

    /*
     * Membership changes are rare compared with per-frame state updates. A fixed, half-full
     * table gives the render thread primitive-key lookup without boxing or resize allocation,
     * while atomic slot publication makes concurrent diagnostic reads and retirement safe.
     */
    private final AtomicReferenceArray<Record> records = new AtomicReferenceArray<>(TABLE_CAPACITY);
    private int size;

    boolean reconcile(RtAuthorityRecordView view) {
        int entityId = (int) view.key();
        if (view.state() != RtAuthorityRecordState.ACTIVE) {
            return remove(entityId) != null;
        }
        Record record = find(entityId);
        if (record == null) {
            if (size >= MAX_RECORDS) return false;
            record = new Record(entityId);
            record.admit(view);
            if (!insert(record)) return false;
            size++;
            return true;
        }
        record.admit(view);
        return true;
    }

    boolean updateCommon(
            int entityId,
            long generation,
            long revision,
            long frameSequence,
            long sectionKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            int packedLight
    ) {
        Record record = find(entityId);
        if (record == null || record.generation != generation) return false;
        record.beginWrite(revision);
        record.sectionKey = sectionKey;
        record.x = x;
        record.y = y;
        record.z = z;
        record.yaw = yaw;
        record.pitch = pitch;
        record.boundsMinX = minX;
        record.boundsMinY = minY;
        record.boundsMinZ = minZ;
        record.boundsMaxX = maxX;
        record.boundsMaxY = maxY;
        record.boundsMaxZ = maxZ;
        record.packedLight = packedLight;
        record.lastTickFrame = frameSequence;
        record.endWrite(revision);
        return true;
    }

    boolean updateVisible(
            int entityId,
            long generation,
            long revision,
            long frameSequence,
            long sectionKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            float ageInTicks,
            float width,
            float height,
            float eyeHeight,
            double distanceToCameraSq,
            int packedLight,
            int outlineColor,
            int renderFlags,
            int leashCount,
            int shadowPieceCount,
            int renderStateClassId
    ) {
        Record record = find(entityId);
        if (record == null || record.generation != generation) return false;
        record.beginWrite(revision);
        record.sectionKey = sectionKey;
        record.x = x;
        record.y = y;
        record.z = z;
        record.yaw = yaw;
        record.pitch = pitch;
        record.boundsMinX = minX;
        record.boundsMinY = minY;
        record.boundsMinZ = minZ;
        record.boundsMaxX = maxX;
        record.boundsMaxY = maxY;
        record.boundsMaxZ = maxZ;
        record.ageInTicks = ageInTicks;
        record.boundingBoxWidth = width;
        record.boundingBoxHeight = height;
        record.eyeHeight = eyeHeight;
        record.distanceToCameraSq = distanceToCameraSq;
        record.packedLight = packedLight;
        record.outlineColor = outlineColor;
        record.renderFlags = renderFlags;
        record.leashCount = leashCount;
        record.shadowPieceCount = shadowPieceCount;
        record.renderStateClassId = renderStateClassId;
        record.lastVisibleFrame = frameSequence;
        record.endWrite(revision);
        return true;
    }

    RtEntityFrameStateSnapshot snapshot(int entityId) {
        Record record = find(entityId);
        if (record == null) return null;
        for (int retry = 0; retry < MAX_SNAPSHOT_RETRIES; retry++) {
            long first = record.stamp;
            if (first <= 0L) continue;
            RtEntityFrameStateSnapshot snapshot = record.copy(first);
            if (record.stamp == first) return snapshot;
        }
        return null;
    }

    boolean accepts(int entityId, long generation) {
        Record record = find(entityId);
        return record != null && record.generation == generation;
    }

    long generation(int entityId) {
        Record record = find(entityId);
        return record == null ? 0L : record.generation;
    }

    boolean retire(int entityId, long levelEpoch, long generation) {
        Record record = find(entityId);
        if (record == null || record.levelEpoch != levelEpoch || record.generation != generation) {
            return false;
        }
        return remove(entityId) == record;
    }

    int size() {
        return size;
    }

    void clear() {
        for (int index = 0; index < TABLE_CAPACITY; index++) records.set(index, null);
        size = 0;
    }

    private Record find(int entityId) {
        int index = mix(entityId) & TABLE_MASK;
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Record candidate = records.get(index);
            if (candidate == null) return null;
            if (candidate != TOMBSTONE && candidate.entityId == entityId) return candidate;
            index = index + 1 & TABLE_MASK;
        }
        return null;
    }

    private boolean insert(Record record) {
        int index = mix(record.entityId) & TABLE_MASK;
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

    private Record remove(int entityId) {
        int index = mix(entityId) & TABLE_MASK;
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Record candidate = records.get(index);
            if (candidate == null) return null;
            if (candidate != TOMBSTONE && candidate.entityId == entityId) {
                records.set(index, TOMBSTONE);
                size--;
                return candidate;
            }
            index = index + 1 & TABLE_MASK;
        }
        return null;
    }

    private static int mix(int value) {
        int mixed = value * 0x9E3779B9;
        return mixed ^ mixed >>> 16;
    }

    private static final class Record {
        final int entityId;
        volatile long stamp;
        int typeId;
        long uuidMost;
        long uuidLeast;
        long levelEpoch;
        long generation;
        long revision;
        long lastTickFrame;
        long lastVisibleFrame;
        long sectionKey;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        double boundsMinX;
        double boundsMinY;
        double boundsMinZ;
        double boundsMaxX;
        double boundsMaxY;
        double boundsMaxZ;
        float ageInTicks;
        float boundingBoxWidth;
        float boundingBoxHeight;
        float eyeHeight;
        double distanceToCameraSq;
        int packedLight;
        int outlineColor;
        int renderFlags;
        int leashCount;
        int shadowPieceCount;
        int renderStateClassId;

        Record(int entityId) {
            this.entityId = entityId;
        }

        void admit(RtAuthorityRecordView view) {
            long admissionRevision = Math.max(1L, stamp + 1L);
            beginWrite(admissionRevision);
            typeId = view.typeId();
            uuidMost = view.uuidMost();
            uuidLeast = view.uuidLeast();
            levelEpoch = view.levelEpoch();
            generation = view.generation();
            sectionKey = view.spatialKey();
            lastTickFrame = 0L;
            lastVisibleFrame = 0L;
            endWrite(admissionRevision);
        }

        void beginWrite(long nextRevision) {
            stamp = -nextRevision;
        }

        void endWrite(long nextRevision) {
            revision = nextRevision;
            stamp = nextRevision;
        }

        RtEntityFrameStateSnapshot copy(long observedRevision) {
            return new RtEntityFrameStateSnapshot(
                    entityId, typeId, uuidMost, uuidLeast, levelEpoch, generation,
                    observedRevision, lastTickFrame, lastVisibleFrame, sectionKey,
                    x, y, z, yaw, pitch,
                    boundsMinX, boundsMinY, boundsMinZ,
                    boundsMaxX, boundsMaxY, boundsMaxZ,
                    ageInTicks, boundingBoxWidth, boundingBoxHeight, eyeHeight,
                    distanceToCameraSq, packedLight, outlineColor, renderFlags,
                    leashCount, shadowPieceCount, renderStateClassId
            );
        }
    }
}
