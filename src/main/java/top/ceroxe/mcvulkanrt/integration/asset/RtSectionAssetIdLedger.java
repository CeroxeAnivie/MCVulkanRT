package top.ceroxe.mcvulkanrt.integration.asset;

import java.util.Arrays;

/** Adaptive bounded primitive owner ledger with exact level/record-generation ABA checks. */
final class RtSectionAssetIdLedger {
    static final int MAX_CAPACITY = 1 << 19;
    static final int DEFAULT_CAPACITY = MAX_CAPACITY;
    private static final int INITIAL_CAPACITY = 1 << 12;
    private static final byte EMPTY = 0;
    private static final byte OCCUPIED = 1;
    private static final byte TOMBSTONE = 2;

    private final int maximumEntries;
    private final int maximumTableSize;
    private byte[] states;
    private long[] sectionKeys;
    private long[] levelEpochs;
    private long[] recordGenerations;
    private long[] meshIds;
    private long[] instanceIds;
    private long[] assetGenerations;
    private boolean[] reserved;
    private int mask;
    private int size;
    private int tombstones;
    private long nextOrdinal;

    RtSectionAssetIdLedger(int capacity) {
        if (capacity <= 0 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("asset ID capacity must be within [1, 524288]");
        }
        maximumEntries = capacity;
        maximumTableSize = tableSize(capacity);
        allocateTable(tableSize(Math.min(capacity, INITIAL_CAPACITY)));
    }

    synchronized Reservation reserve(long sectionKey, long levelEpoch, long recordGeneration) {
        validateOwner(levelEpoch, recordGeneration);
        int slot = find(sectionKey, levelEpoch, recordGeneration);
        if (slot >= 0) return reserveOccupied(slot, sectionKey, levelEpoch, recordGeneration);
        if (size >= maximumEntries) return null;
        ensureInsertionCapacity();
        slot = ~find(sectionKey, levelEpoch, recordGeneration);
        long ordinal = Math.addExact(nextOrdinal, 1L);
        if (ordinal >= (1L << 58)) throw new IllegalStateException("Section asset ID overflow");
        nextOrdinal = ordinal;
        if (states[slot] == TOMBSTONE) tombstones--;
        states[slot] = OCCUPIED;
        sectionKeys[slot] = sectionKey;
        levelEpochs[slot] = levelEpoch;
        recordGenerations[slot] = recordGeneration;
        meshIds[slot] = 3L << 58 | ordinal;
        instanceIds[slot] = 4L << 58 | ordinal;
        assetGenerations[slot] = 0L;
        reserved[slot] = true;
        size++;
        return new Reservation(
                sectionKey, levelEpoch, recordGeneration,
                meshIds[slot], instanceIds[slot], 0L, true, false
        );
    }

    /** Null means no asset identity exists; BUSY means another build owns the exact identity. */
    synchronized Reservation reserveExisting(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        validateOwner(levelEpoch, recordGeneration);
        int slot = find(sectionKey, levelEpoch, recordGeneration);
        if (slot < 0) return null;
        return reserveOccupied(slot, sectionKey, levelEpoch, recordGeneration);
    }

    synchronized RtSectionAssetIds prepare(Reservation reservation) {
        requireActiveReservation(reservation);
        return new RtSectionAssetIds(
                reservation.meshId,
                reservation.instanceId,
                Math.addExact(reservation.baseAssetGeneration, 1L)
        );
    }

    synchronized boolean commit(Reservation reservation, RtSectionAssetIds prepared) {
        int slot = activeReservationSlot(reservation);
        if (slot < 0 || prepared.meshId() != reservation.meshId
                || prepared.instanceId() != reservation.instanceId
                || prepared.assetGeneration() != reservation.baseAssetGeneration + 1L) {
            return false;
        }
        assetGenerations[slot] = prepared.assetGeneration();
        reserved[slot] = false;
        return true;
    }

    synchronized void rollback(Reservation reservation) {
        int slot = activeReservationSlot(reservation);
        if (slot < 0) return;
        reserved[slot] = false;
        if (reservation.created && assetGenerations[slot] == 0L) removeAt(slot);
    }

    synchronized boolean retire(long sectionKey, long levelEpoch, long recordGeneration) {
        int slot = find(sectionKey, levelEpoch, recordGeneration);
        if (slot < 0 || reserved[slot]) return false;
        removeAt(slot);
        return true;
    }

    synchronized RtAssetRetirementLookup retirement(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        validateOwner(levelEpoch, recordGeneration);
        int slot = find(sectionKey, levelEpoch, recordGeneration);
        if (slot < 0) return RtAssetRetirementLookup.absent();
        if (reserved[slot]) return RtAssetRetirementLookup.busy();
        if (assetGenerations[slot] <= 0L) {
            throw new IllegalStateException("unreserved Section identity has no published generation");
        }
        return RtAssetRetirementLookup.ready(new RtSectionAssetIds(
                meshIds[slot], instanceIds[slot], assetGenerations[slot]
        ));
    }

    synchronized int size() {
        return size;
    }

    /**
     * Returns whether the exact owner generation has an identity that reached publication.
     *
     * <p>A newly reserved identity is deliberately not observable here: until commit succeeds,
     * a concurrent newer empty build can rely on completion validity to discard the older work.
     * Once committed, even an in-flight G8 lease requires an explicit removal result.</p>
     */
    synchronized boolean hasPublishedIdentity(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        validateOwner(levelEpoch, recordGeneration);
        int slot = find(sectionKey, levelEpoch, recordGeneration);
        return slot >= 0 && assetGenerations[slot] > 0L;
    }

    int capacity() {
        return maximumEntries;
    }

    synchronized long primitivePayloadBytes() {
        return (long) states.length * (6L * Long.BYTES + 2L);
    }

    synchronized void clear() {
        Arrays.fill(states, EMPTY);
        Arrays.fill(reserved, false);
        size = 0;
        tombstones = 0;
    }

    synchronized int retireOtherLevelEpochs(long retainedLevelEpoch) {
        if (retainedLevelEpoch < 0L) {
            throw new IllegalArgumentException("retained level epoch must be non-negative");
        }
        int retired = 0;
        for (int slot = 0; slot < states.length; slot++) {
            if (states[slot] != OCCUPIED || levelEpochs[slot] == retainedLevelEpoch) continue;
            // A late worker retains its own immutable inputs. Removing its ledger slot makes
            // publication fail exact commit; its normal discard path then releases byte debt.
            removeAt(slot);
            retired++;
        }
        return retired;
    }

    private Reservation reserveOccupied(
            int slot,
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        if (reserved[slot]) return Reservation.BUSY;
        reserved[slot] = true;
        return new Reservation(
                sectionKey, levelEpoch, recordGeneration,
                meshIds[slot], instanceIds[slot], assetGenerations[slot], false, false
        );
    }

    private void requireActiveReservation(Reservation reservation) {
        if (activeReservationSlot(reservation) < 0) {
            throw new IllegalStateException("asset ID reservation was retired or superseded");
        }
    }

    private int activeReservationSlot(Reservation reservation) {
        if (reservation == null || reservation.busy) return -1;
        int slot = find(reservation.sectionKey, reservation.levelEpoch, reservation.recordGeneration);
        return slot >= 0 && reserved[slot]
                && meshIds[slot] == reservation.meshId
                && instanceIds[slot] == reservation.instanceId
                && assetGenerations[slot] == reservation.baseAssetGeneration ? slot : -1;
    }

    private int find(long sectionKey, long levelEpoch, long recordGeneration) {
        int index = hash(sectionKey, levelEpoch, recordGeneration) & mask;
        int firstTombstone = -1;
        for (int probe = 0; probe < states.length; probe++) {
            byte state = states[index];
            if (state == EMPTY) return ~(firstTombstone >= 0 ? firstTombstone : index);
            if (state == TOMBSTONE) {
                if (firstTombstone < 0) firstTombstone = index;
            } else if (sectionKeys[index] == sectionKey && levelEpochs[index] == levelEpoch
                    && recordGenerations[index] == recordGeneration) {
                return index;
            }
            index = index + 1 & mask;
        }
        if (firstTombstone >= 0) return ~firstTombstone;
        throw new IllegalStateException("asset ID ledger probe exhausted");
    }

    private void ensureInsertionCapacity() {
        if ((long) (size + tombstones + 1) * 2L <= states.length) return;
        int target = states.length;
        if ((long) (size + 1) * 2L > states.length && states.length < maximumTableSize) {
            target = Math.min(maximumTableSize, states.length << 1);
        }
        rehash(target);
    }

    private void rehash(int tableSize) {
        byte[] oldStates = states;
        long[] oldSectionKeys = sectionKeys;
        long[] oldLevelEpochs = levelEpochs;
        long[] oldRecordGenerations = recordGenerations;
        long[] oldMeshIds = meshIds;
        long[] oldInstanceIds = instanceIds;
        long[] oldAssetGenerations = assetGenerations;
        boolean[] oldReserved = reserved;
        allocateTable(tableSize);
        for (int oldSlot = 0; oldSlot < oldStates.length; oldSlot++) {
            if (oldStates[oldSlot] != OCCUPIED) continue;
            int slot = ~find(
                    oldSectionKeys[oldSlot], oldLevelEpochs[oldSlot], oldRecordGenerations[oldSlot]
            );
            states[slot] = OCCUPIED;
            sectionKeys[slot] = oldSectionKeys[oldSlot];
            levelEpochs[slot] = oldLevelEpochs[oldSlot];
            recordGenerations[slot] = oldRecordGenerations[oldSlot];
            meshIds[slot] = oldMeshIds[oldSlot];
            instanceIds[slot] = oldInstanceIds[oldSlot];
            assetGenerations[slot] = oldAssetGenerations[oldSlot];
            reserved[slot] = oldReserved[oldSlot];
        }
        tombstones = 0;
    }

    private void allocateTable(int tableSize) {
        states = new byte[tableSize];
        sectionKeys = new long[tableSize];
        levelEpochs = new long[tableSize];
        recordGenerations = new long[tableSize];
        meshIds = new long[tableSize];
        instanceIds = new long[tableSize];
        assetGenerations = new long[tableSize];
        reserved = new boolean[tableSize];
        mask = tableSize - 1;
    }

    private void removeAt(int slot) {
        states[slot] = TOMBSTONE;
        reserved[slot] = false;
        size--;
        tombstones++;
    }

    private static void validateOwner(long levelEpoch, long recordGeneration) {
        if (levelEpoch <= 0L || recordGeneration <= 0L) {
            throw new IllegalArgumentException("owner generations must be positive");
        }
    }

    private static int tableSize(int capacity) {
        long required = Math.max(2L, (long) capacity * 2L);
        int size = 1;
        while (size < required) size <<= 1;
        return size;
    }

    private static int hash(long sectionKey, long levelEpoch, long recordGeneration) {
        long value = sectionKey ^ Long.rotateLeft(levelEpoch, 19) ^ Long.rotateLeft(recordGeneration, 41);
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdl;
        value ^= value >>> 33;
        value *= 0xc4ceb9fe1a85ec53l;
        value ^= value >>> 33;
        return (int) value;
    }

    static final class Reservation {
        static final Reservation BUSY = new Reservation(0L, 0L, 0L, 0L, 0L, 0L, false, true);

        final long sectionKey;
        final long levelEpoch;
        final long recordGeneration;
        final long meshId;
        final long instanceId;
        final long baseAssetGeneration;
        final boolean created;
        final boolean busy;

        Reservation(
                long sectionKey,
                long levelEpoch,
                long recordGeneration,
                long meshId,
                long instanceId,
                long baseAssetGeneration,
                boolean created,
                boolean busy
        ) {
            this.sectionKey = sectionKey;
            this.levelEpoch = levelEpoch;
            this.recordGeneration = recordGeneration;
            this.meshId = meshId;
            this.instanceId = instanceId;
            this.baseAssetGeneration = baseAssetGeneration;
            this.created = created;
            this.busy = busy;
        }
    }
}
