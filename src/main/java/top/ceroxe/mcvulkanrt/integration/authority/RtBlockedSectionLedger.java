package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.HashCommon;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCapturePreflight;

/**
 * Bounded event-woken semantic blocker ledger with exact revision ownership.
 *
 * <p>An adaptive bounded open-addressed table keeps the RD-sized blocked set compact.
 * Unrelated ready hints are suppressed only after exact revision comparison; a bounded cursor
 * independently retires unloaded/replaced generations so long-distance traversal cannot fill the
 * ledger with dead Section keys.</p>
 */
final class RtBlockedSectionLedger {
    private static final byte EMPTY = 0;
    private static final int INITIAL_CAPACITY = 1 << 12;

    private final int capacity;
    private final int maximumTableSize;
    private int mask;
    private long[] keys;
    private long[] levelEpochs;
    private long[] recordGenerations;
    private long[] geometryInputRevisions;
    private long[] assetResourceGenerations;
    private long[] renderConfigEpochs;
    private byte[] admissions;
    private int size;
    private int scanCursor;
    private int maximumSize;
    private long offers;
    private long coalesced;
    private long wakeups;
    private long suppressedWakeups;
    private long retiredGenerations;
    private long retirementScans;
    private long backpressure;

    RtBlockedSectionLedger(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("blocked Section capacity must be positive");
        this.capacity = capacity;
        maximumTableSize = tableSize(capacity);
        allocateTable(tableSize(Math.min(capacity, INITIAL_CAPACITY)));
    }

    boolean block(RtSectionCapturePreflight preflight) {
        if (preflight == null) {
            throw new IllegalArgumentException("ledger requires a semantic blocker");
        }
        return block(
                preflight.sectionKey(), preflight.admission(), preflight.levelEpoch(),
                preflight.recordGeneration(), preflight.geometryInputRevision(),
                preflight.assetResourceGeneration(), preflight.renderConfigEpoch()
        );
    }

    boolean block(
            long sectionKey,
            RtSectionCaptureAdmission admission,
            long levelEpoch,
            long recordGeneration,
            long geometryInputRevision,
            long assetResourceGeneration,
            long renderConfigEpoch
    ) {
        if (admission == null || !admission.blocked()) {
            throw new IllegalArgumentException("ledger requires a semantic blocker");
        }
        if (levelEpoch <= 0L || recordGeneration <= 0L
                || geometryInputRevision <= 0L || assetResourceGeneration < 0L
                || renderConfigEpoch < 0L) {
            throw new IllegalArgumentException("blocked Section requires complete revision ownership");
        }
        offers++;
        int slot = find(sectionKey);
        if (slot >= 0) {
            store(
                    slot, sectionKey, admission, levelEpoch, recordGeneration,
                    geometryInputRevision, assetResourceGeneration, renderConfigEpoch
            );
            coalesced++;
            return true;
        }
        if (size == capacity) {
            backpressure++;
            return false;
        }
        if ((long) (size + 1) * 4L > (long) keys.length * 3L
                && keys.length < maximumTableSize) {
            grow();
            slot = find(sectionKey);
        }
        slot = -slot - 1;
        store(
                slot, sectionKey, admission, levelEpoch, recordGeneration,
                geometryInputRevision, assetResourceGeneration, renderConfigEpoch
        );
        size++;
        if (size > maximumSize) maximumSize = size;
        return true;
    }

    /** Returns true only when an existing blocker still owns the exact relevant revisions. */
    boolean suppressUnchangedReady(long sectionKey, RtAuthorityRegistry registry) {
        int slot = find(sectionKey);
        if (slot < 0) return false;
        if (registry.matchesBlockedSectionRevision(
                sectionKey, levelEpochs[slot], recordGenerations[slot],
                geometryInputRevisions[slot], assetResourceGenerations[slot],
                renderConfigEpochs[slot]
        )) {
            suppressedWakeups++;
            return true;
        }
        removeAt(slot);
        wakeups++;
        return false;
    }

    /**
     * Bounded lifecycle maintenance. Only membership replacement/unload retires silently; content
     * revision changes remain event-woken so a lost G4 ready event cannot be hidden by cleanup.
     */
    int retireInvalidGenerations(RtAuthorityRegistry registry, int scanLimit) {
        if (scanLimit < 0) throw new IllegalArgumentException("scan limit must be non-negative");
        if (size == 0 || scanLimit == 0) return 0;
        int retired = 0;
        for (int scanned = 0; scanned < scanLimit; scanned++) {
            int slot = scanCursor;
            scanCursor = (scanCursor + 1) & mask;
            retirementScans++;
            if (admissions[slot] == EMPTY) continue;
            if (!registry.matchesActiveSectionGeneration(
                    keys[slot], levelEpochs[slot], recordGenerations[slot]
            )) {
                removeAt(slot);
                retired++;
                retiredGenerations++;
            }
        }
        return retired;
    }

    void clear() {
        java.util.Arrays.fill(admissions, EMPTY);
        size = 0;
        scanCursor = 0;
    }

    int size() {
        return size;
    }

    int maximumSize() {
        return maximumSize;
    }

    long offers() {
        return offers;
    }

    long coalesced() {
        return coalesced;
    }

    long wakeups() {
        return wakeups;
    }

    long suppressedWakeups() {
        return suppressedWakeups;
    }

    long retiredGenerations() {
        return retiredGenerations;
    }

    long retirementScans() {
        return retirementScans;
    }

    long backpressure() {
        return backpressure;
    }

    long boundedPrimitivePayloadBytes() {
        return (long) keys.length * (6L * Long.BYTES + Byte.BYTES);
    }

    private int find(long sectionKey) {
        int slot = (int) HashCommon.mix(sectionKey) & mask;
        while (admissions[slot] != EMPTY) {
            if (keys[slot] == sectionKey) return slot;
            slot = (slot + 1) & mask;
        }
        return -slot - 1;
    }

    private void store(
            int slot,
            long sectionKey,
            RtSectionCaptureAdmission admission,
            long levelEpoch,
            long recordGeneration,
            long geometryInputRevision,
            long assetResourceGeneration,
            long renderConfigEpoch
    ) {
        keys[slot] = sectionKey;
        levelEpochs[slot] = levelEpoch;
        recordGenerations[slot] = recordGeneration;
        geometryInputRevisions[slot] = geometryInputRevision;
        assetResourceGenerations[slot] = assetResourceGeneration;
        renderConfigEpochs[slot] = renderConfigEpoch;
        admissions[slot] = encode(admission);
    }

    /** Back-shift deletion preserves lookup correctness without tombstone accumulation. */
    private void removeAt(int removed) {
        size--;
        int last = removed;
        int slot = removed;
        while (true) {
            slot = (slot + 1) & mask;
            if (admissions[slot] == EMPTY) {
                admissions[last] = EMPTY;
                return;
            }
            int home = (int) HashCommon.mix(keys[slot]) & mask;
            if (last <= slot ? last >= home || home > slot : last >= home && home > slot) {
                copy(slot, last);
                last = slot;
            }
        }
    }

    private void copy(int source, int target) {
        keys[target] = keys[source];
        levelEpochs[target] = levelEpochs[source];
        recordGenerations[target] = recordGenerations[source];
        geometryInputRevisions[target] = geometryInputRevisions[source];
        assetResourceGenerations[target] = assetResourceGenerations[source];
        renderConfigEpochs[target] = renderConfigEpochs[source];
        admissions[target] = admissions[source];
    }

    private static byte encode(RtSectionCaptureAdmission admission) {
        return (byte) (admission.ordinal() + 1);
    }

    private void grow() {
        long[] oldKeys = keys;
        long[] oldLevelEpochs = levelEpochs;
        long[] oldRecordGenerations = recordGenerations;
        long[] oldGeometryInputRevisions = geometryInputRevisions;
        long[] oldAssetResourceGenerations = assetResourceGenerations;
        long[] oldRenderConfigEpochs = renderConfigEpochs;
        byte[] oldAdmissions = admissions;
        allocateTable(Math.min(maximumTableSize, keys.length << 1));
        for (int oldSlot = 0; oldSlot < oldAdmissions.length; oldSlot++) {
            if (oldAdmissions[oldSlot] == EMPTY) continue;
            int newSlot = -find(oldKeys[oldSlot]) - 1;
            keys[newSlot] = oldKeys[oldSlot];
            levelEpochs[newSlot] = oldLevelEpochs[oldSlot];
            recordGenerations[newSlot] = oldRecordGenerations[oldSlot];
            geometryInputRevisions[newSlot] = oldGeometryInputRevisions[oldSlot];
            assetResourceGenerations[newSlot] = oldAssetResourceGenerations[oldSlot];
            renderConfigEpochs[newSlot] = oldRenderConfigEpochs[oldSlot];
            admissions[newSlot] = oldAdmissions[oldSlot];
        }
        scanCursor = 0;
    }

    private void allocateTable(int tableSize) {
        mask = tableSize - 1;
        keys = new long[tableSize];
        levelEpochs = new long[tableSize];
        recordGenerations = new long[tableSize];
        geometryInputRevisions = new long[tableSize];
        assetResourceGenerations = new long[tableSize];
        renderConfigEpochs = new long[tableSize];
        admissions = new byte[tableSize];
    }

    private static int tableSize(int capacity) {
        long required = Math.max(2L, ((long) capacity * 4L + 2L) / 3L);
        if (required > 1L << 30) {
            throw new IllegalArgumentException("blocked Section capacity is too large");
        }
        int size = 1;
        while (size < required) size <<= 1;
        return size;
    }
}
