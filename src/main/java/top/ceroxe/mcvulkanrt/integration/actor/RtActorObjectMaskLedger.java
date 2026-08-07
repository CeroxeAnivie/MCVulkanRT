package top.ceroxe.mcvulkanrt.integration.actor;

import java.util.Arrays;

/**
 * Collision-free object-mask ownership for concurrently retained actor identities.
 *
 * <p>All model submissions belonging to one owner generation share a mask, preventing internal
 * outline seams between body parts and material layers. A mask is recycled only after the last
 * scene identity referencing that owner has completed accepted retirement.</p>
 */
final class RtActorObjectMaskLedger {
    private static final int TABLE_CAPACITY = 1 << 17;
    private static final int TABLE_MASK = TABLE_CAPACITY - 1;
    private static final int MAX_MASKS = 1 << 16;

    private final Entry[] table = new Entry[TABLE_CAPACITY];
    private final int[] freeMasks = new int[MAX_MASKS];
    private int freeMaskCount;
    private int activeOwners;
    private int nextMask;

    int acquire(RtActorModelOwnerKind kind, long ownerKey, long ownerGeneration) {
        requireOwner(kind, ownerGeneration);
        int slot = slot(kind, ownerKey, ownerGeneration);
        int reusableSlot = -1;
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Entry entry = table[slot];
            if (entry == null) {
                int target = reusableSlot >= 0 ? reusableSlot : slot;
                return install(target, kind, ownerKey, ownerGeneration);
            }
            if (entry.references > 0 && entry.matches(kind, ownerKey, ownerGeneration)) {
                entry.references = Math.addExact(entry.references, 1);
                return entry.mask;
            }
            if (entry.references == 0 && reusableSlot < 0) reusableSlot = slot;
            slot = slot + 1 & TABLE_MASK;
        }
        if (reusableSlot >= 0) {
            return install(reusableSlot, kind, ownerKey, ownerGeneration);
        }
        throw new IllegalStateException("actor object-mask table exhausted");
    }

    void release(
            RtActorModelOwnerKind kind,
            long ownerKey,
            long ownerGeneration,
            int expectedMask
    ) {
        requireOwner(kind, ownerGeneration);
        int slot = slot(kind, ownerKey, ownerGeneration);
        for (int probes = 0; probes < TABLE_CAPACITY; probes++) {
            Entry entry = table[slot];
            if (entry == null) {
                throw new IllegalStateException("actor object-mask owner vanished");
            }
            if (entry.matches(kind, ownerKey, ownerGeneration)) {
                if (entry.mask != expectedMask || entry.references <= 0) {
                    throw new IllegalStateException("actor object-mask ownership diverged");
                }
                entry.references--;
                if (entry.references == 0) {
                    if (activeOwners == 0) {
                        throw new IllegalStateException("actor object-mask owner count underflow");
                    }
                    activeOwners--;
                    if (freeMaskCount == freeMasks.length) {
                        throw new IllegalStateException("actor object-mask free list overflow");
                    }
                    freeMasks[freeMaskCount++] = entry.mask;
                }
                return;
            }
            slot = slot + 1 & TABLE_MASK;
        }
        throw new IllegalStateException("actor object-mask owner lookup exhausted");
    }

    int activeOwners() {
        return activeOwners;
    }

    void clearAfterAcceptedReset() {
        Arrays.fill(table, null);
        Arrays.fill(freeMasks, 0);
        freeMaskCount = 0;
        activeOwners = 0;
        nextMask = 0;
    }

    private int install(
            int slot,
            RtActorModelOwnerKind kind,
            long ownerKey,
            long ownerGeneration
    ) {
        if (activeOwners == MAX_MASKS) {
            throw new IllegalStateException("actor object-mask capacity exhausted");
        }
        int mask = freeMaskCount == 0 ? ++nextMask : freeMasks[--freeMaskCount];
        if (mask <= 0 || mask > MAX_MASKS) {
            throw new IllegalStateException("actor object-mask free list diverged");
        }
        table[slot] = new Entry(kind, ownerKey, ownerGeneration, mask);
        activeOwners++;
        return mask;
    }

    private static void requireOwner(RtActorModelOwnerKind kind, long ownerGeneration) {
        if (kind == null || ownerGeneration <= 0L) {
            throw new IllegalArgumentException("actor object-mask owner is invalid");
        }
    }

    private static int slot(
            RtActorModelOwnerKind kind,
            long ownerKey,
            long ownerGeneration
    ) {
        long value = ownerKey ^ Long.rotateLeft(ownerGeneration, 23)
                ^ (long) kind.ordinal() * 0x9E3779B97F4A7C15L;
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdL;
        value ^= value >>> 33;
        return (int) value & TABLE_MASK;
    }

    private static final class Entry {
        final RtActorModelOwnerKind kind;
        final long ownerKey;
        final long ownerGeneration;
        final int mask;
        int references = 1;

        Entry(
                RtActorModelOwnerKind kind,
                long ownerKey,
                long ownerGeneration,
                int mask
        ) {
            this.kind = kind;
            this.ownerKey = ownerKey;
            this.ownerGeneration = ownerGeneration;
            this.mask = mask;
        }

        boolean matches(
                RtActorModelOwnerKind candidateKind,
                long candidateOwnerKey,
                long candidateOwnerGeneration
        ) {
            return kind == candidateKind && ownerKey == candidateOwnerKey
                    && ownerGeneration == candidateOwnerGeneration;
        }
    }
}
