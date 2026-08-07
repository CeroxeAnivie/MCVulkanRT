package top.ceroxe.mcvulkanrt.integration.actor;

/** Bounded generation-aware identity table; visible-frame absence never implies retirement. */
final class RtActorSceneIdentityTable {
    private static final int TABLE_CAPACITY = 1 << 17;
    private static final int TABLE_MASK = TABLE_CAPACITY - 1;
    private static final int MAX_ENTRIES = 1 << 16;

    private final Entry[] table = new Entry[TABLE_CAPACITY];
    private final Entry[] retirementQueue = new Entry[MAX_ENTRIES];
    private final int[] freeOrdinals = new int[MAX_ENTRIES];
    private final RtActorObjectMaskLedger objectMasks = new RtActorObjectMaskLedger();
    private int entries;
    private int activeEntries;
    private int nextOrdinal;
    private int retirementCount;
    private int freeOrdinalCount;

    Entry findOrCreate(RtActorPublishedFrame frame, int submission) {
        RtActorModelOwnerKind kind = frame.ownerKind(submission);
        long ownerKey = frame.ownerKey(submission);
        long ownerGeneration = frame.ownerGeneration(submission);
        int modelId = frame.modelId(submission);
        int renderTypeId = frame.renderTypeId(submission);
        int spriteId = frame.spriteId(submission);
        int occurrence = frame.occurrence(submission);
        int slot = slot(kind, ownerKey, ownerGeneration, modelId, renderTypeId, spriteId, occurrence);
        int reusableSlot = -1;
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Entry entry = table[slot];
            if (entry == null) {
                int target = reusableSlot >= 0 ? reusableSlot : slot;
                return install(
                        target, reusableSlot < 0, frame.resourceGeneration(), kind,
                        ownerKey, ownerGeneration, modelId, renderTypeId, spriteId, occurrence
                );
            }
            if (entry.matches(
                    frame.resourceGeneration(), kind, ownerKey, ownerGeneration,
                    modelId, renderTypeId, spriteId, occurrence
            ) && (entry.active || entry.staged)) return entry;
            if (!entry.active && !entry.staged && !entry.retirementPending
                    && reusableSlot < 0) reusableSlot = slot;
            slot = slot + 1 & TABLE_MASK;
        }
        return reusableSlot < 0 ? null : install(
                reusableSlot, false, frame.resourceGeneration(), kind,
                ownerKey, ownerGeneration, modelId, renderTypeId, spriteId, occurrence
        );
    }

    int retireOwner(RtActorModelOwnerKind kind, long ownerKey, long ownerGeneration) {
        if (kind == null || ownerGeneration <= 0L) {
            throw new IllegalArgumentException("actor retirement identity is invalid");
        }
        int queued = 0;
        for (Entry entry : table) {
            if (entry == null || !entry.active || entry.retirementPending
                    || entry.kind != kind || entry.ownerKey != ownerKey
                    || entry.ownerGeneration != ownerGeneration) continue;
            if (retirementCount == retirementQueue.length) {
                throw new IllegalStateException("actor retirement queue capacity exhausted");
            }
            entry.retirementPending = true;
            retirementQueue[retirementCount++] = entry;
            queued++;
        }
        return queued;
    }

    int retirementCount() { return retirementCount; }
    Entry retirement(int index) { return retirementQueue[index]; }

    void consumeRetirements(int acceptedCount) {
        if (acceptedCount < 0 || acceptedCount > retirementCount) {
            throw new IllegalStateException("actor retirement acceptance prefix diverged");
        }
        for (int index = 0; index < acceptedCount; index++) {
            Entry entry = retirementQueue[index];
            if (entry.active) {
                if (activeEntries == 0) {
                    throw new IllegalStateException("actor active identity count underflow");
                }
                activeEntries--;
            }
            objectMasks.release(
                    entry.kind, entry.ownerKey, entry.ownerGeneration, entry.objectMask
            );
            if (freeOrdinalCount == freeOrdinals.length) {
                throw new IllegalStateException("actor ordinal free list overflow");
            }
            freeOrdinals[freeOrdinalCount++] = entry.ordinal;
            entry.active = false;
            entry.retirementPending = false;
            retirementQueue[index] = null;
        }
        int remaining = retirementCount - acceptedCount;
        if (remaining != 0) {
            System.arraycopy(retirementQueue, acceptedCount, retirementQueue, 0, remaining);
        }
        java.util.Arrays.fill(retirementQueue, remaining, retirementCount, null);
        retirementCount = remaining;
    }

    void accept(Entry[] stagedEntries, int stagedCount, int acceptedRetirements) {
        for (int index = 0; index < stagedCount; index++) {
            Entry entry = stagedEntries[index];
            entry.staged = false;
            if (!entry.active) {
                if (activeEntries == MAX_ENTRIES) {
                    throw new IllegalStateException("actor active identity count overflow");
                }
                activeEntries++;
            }
            entry.active = true;
        }
        consumeRetirements(acceptedRetirements);
    }

    int size() { return entries; }
    int activeCount() { return activeEntries; }
    int retainedObjectMaskOwnerCount() { return objectMasks.activeOwners(); }

    void clearAfterAcceptedReset() {
        java.util.Arrays.fill(table, null);
        java.util.Arrays.fill(retirementQueue, null);
        java.util.Arrays.fill(freeOrdinals, 0);
        entries = 0;
        activeEntries = 0;
        nextOrdinal = 0;
        retirementCount = 0;
        freeOrdinalCount = 0;
        objectMasks.clearAfterAcceptedReset();
    }

    private Entry install(
            int slot,
            boolean newTableSlot,
            long resourceGeneration,
            RtActorModelOwnerKind kind,
            long ownerKey,
            long ownerGeneration,
            int modelId,
            int renderTypeId,
            int spriteId,
            int occurrence
    ) {
        int ordinal = freeOrdinalCount == 0 ? ++nextOrdinal
                : freeOrdinals[--freeOrdinalCount];
        if (ordinal <= 0 || ordinal > MAX_ENTRIES) return null;
        int objectMask = objectMasks.acquire(kind, ownerKey, ownerGeneration);
        Entry entry = new Entry(
                resourceGeneration, kind, ownerKey, ownerGeneration, modelId, renderTypeId,
                spriteId, occurrence, ordinal, objectMask
        );
        table[slot] = entry;
        if (newTableSlot) entries++;
        return entry;
    }

    static final class Entry {
        final long resourceGeneration;
        final RtActorModelOwnerKind kind;
        final long ownerKey;
        final long ownerGeneration;
        final int modelId;
        final int renderTypeId;
        final int spriteId;
        final int occurrence;
        final int ordinal;
        final int objectMask;
        final float[] root = new float[12];
        final float[] textureTransform = new float[6];
        int[] partAssetIds;
        float[] localPartTransforms;
        long materialId = -1L;
        int packedLight;
        int outlineColor;
        RtActorDirectionalLightingProfile directionalLightingProfile;
        long seenFrameSequence;
        boolean active;
        boolean staged;
        boolean retirementPending;

        Entry(
                long resourceGeneration,
                RtActorModelOwnerKind kind,
                long ownerKey,
                long ownerGeneration,
                int modelId,
                int renderTypeId,
                int spriteId,
                int occurrence,
                int ordinal,
                int objectMask
        ) {
            this.resourceGeneration = resourceGeneration;
            this.kind = kind;
            this.ownerKey = ownerKey;
            this.ownerGeneration = ownerGeneration;
            this.modelId = modelId;
            this.renderTypeId = renderTypeId;
            this.spriteId = spriteId;
            this.occurrence = occurrence;
            this.ordinal = ordinal;
            this.objectMask = objectMask;
        }

        boolean matches(
                long candidateResourceGeneration,
                RtActorModelOwnerKind candidateKind,
                long candidateOwnerKey,
                long candidateOwnerGeneration,
                int candidateModelId,
                int candidateRenderTypeId,
                int candidateSpriteId,
                int candidateOccurrence
        ) {
            return resourceGeneration == candidateResourceGeneration && kind == candidateKind
                    && ownerKey == candidateOwnerKey
                    && ownerGeneration == candidateOwnerGeneration && modelId == candidateModelId
                    && renderTypeId == candidateRenderTypeId && spriteId == candidateSpriteId
                    && occurrence == candidateOccurrence;
        }
    }

    private static int slot(
            RtActorModelOwnerKind kind,
            long ownerKey,
            long ownerGeneration,
            int modelId,
            int renderTypeId,
            int spriteId,
            int occurrence
    ) {
        long value = ownerKey ^ Long.rotateLeft(ownerGeneration, 17)
                ^ (long) kind.ordinal() * 0x9E3779B97F4A7C15L
                ^ (long) modelId * 0xC2B2AE3D27D4EB4FL
                ^ (long) renderTypeId * 0x165667B19E3779F9L
                ^ (long) (spriteId + 1) * 0x85EBCA77C2B2AE63L
                ^ (long) occurrence * 0x27D4EB2F165667C5L;
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdL;
        value ^= value >>> 33;
        return (int) value & TABLE_MASK;
    }
}
