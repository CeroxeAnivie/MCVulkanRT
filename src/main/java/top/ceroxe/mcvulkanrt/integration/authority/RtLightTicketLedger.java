package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/** Bounded single-writer lifecycle ledger for full and incremental light tickets. */
final class RtLightTicketLedger {
    static final int MAX_TICKETS = 1 << 16;

    private final Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>(1 << 12);
    private final Long2ObjectOpenHashMap<Entry> chunkHeads = new Long2ObjectOpenHashMap<>(1 << 12);
    private final RtAuthorityRegistryHealth health;
    private Entry stagedHead;
    private Entry stagedTail;
    private long maximumOutstanding;

    RtLightTicketLedger(RtAuthorityRegistryHealth health) {
        this.health = health;
    }

    Entry expectFull(long ticket, long chunkKey, long chunkGeneration) {
        return create(ticket, chunkKey, chunkGeneration, true);
    }

    Entry queueIncremental(
            long ticket,
            long chunkKey,
            long chunkGeneration,
            int minimumLightSection,
            long sectionMask
    ) {
        Entry entry = create(ticket, chunkKey, chunkGeneration, false);
        if (entry != null) entry.setPayload(minimumLightSection, sectionMask);
        return entry;
    }

    Entry queueFull(
            long ticket,
            long chunkKey,
            int minimumLightSection,
            long sectionMask
    ) {
        Entry entry = entries.get(ticket);
        if (entry == null || !entry.full || entry.chunkKey != chunkKey || entry.queued) return null;
        entry.setPayload(minimumLightSection, sectionMask);
        return entry;
    }

    Entry stage(long ticket, long chunkKey) {
        Entry entry = entries.get(ticket);
        if (entry == null || entry.chunkKey != chunkKey || !entry.queued || entry.staged) return null;
        entry.staged = true;
        entry.previousStaged = stagedTail;
        if (stagedTail == null) stagedHead = entry;
        else stagedTail.nextStaged = entry;
        stagedTail = entry;
        return entry;
    }

    int drainStaged(StagedConsumer consumer) {
        int drained = 0;
        while (stagedHead != null) {
            Entry entry = remove(stagedHead.ticket);
            consumer.accept(entry);
            drained++;
        }
        return drained;
    }

    void discard(long ticket) {
        remove(ticket);
    }

    int discardGeneration(long chunkKey, long chunkGeneration) {
        int discarded = 0;
        Entry entry = chunkHeads.get(chunkKey);
        while (entry != null) {
            Entry next = entry.nextForChunk;
            if (entry.chunkGeneration == chunkGeneration) {
                remove(entry.ticket);
                discarded++;
            }
            entry = next;
        }
        return discarded;
    }

    boolean retainsGeneration(long chunkKey, long chunkGeneration) {
        Entry entry = chunkHeads.get(chunkKey);
        while (entry != null) {
            if (entry.chunkGeneration == chunkGeneration) return true;
            entry = entry.nextForChunk;
        }
        return false;
    }

    void clear() {
        entries.clear();
        chunkHeads.clear();
        stagedHead = null;
        stagedTail = null;
    }

    int outstanding() {
        return entries.size();
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    long maximumOutstanding() {
        return maximumOutstanding;
    }

    private Entry create(long ticket, long chunkKey, long chunkGeneration, boolean full) {
        if (ticket <= 0L || chunkGeneration <= 0L || entries.containsKey(ticket)) return null;
        if (entries.size() >= MAX_TICKETS) {
            health.failCapacity(MAX_TICKETS, entries.size() + 1L);
            return null;
        }
        Entry entry = new Entry(ticket, chunkKey, chunkGeneration, full);
        entries.put(ticket, entry);
        Entry head = chunkHeads.put(chunkKey, entry);
        entry.nextForChunk = head;
        if (head != null) head.previousForChunk = entry;
        if (entries.size() > maximumOutstanding) maximumOutstanding = entries.size();
        return entry;
    }

    private Entry remove(long ticket) {
        Entry entry = entries.remove(ticket);
        if (entry == null) return null;
        Entry previous = entry.previousForChunk;
        Entry next = entry.nextForChunk;
        if (previous == null) {
            if (next == null) chunkHeads.remove(entry.chunkKey);
            else chunkHeads.put(entry.chunkKey, next);
        } else {
            previous.nextForChunk = next;
        }
        if (next != null) next.previousForChunk = previous;
        if (entry.staged) unlinkStaged(entry);
        entry.previousForChunk = null;
        entry.nextForChunk = null;
        return entry;
    }

    private void unlinkStaged(Entry entry) {
        Entry previous = entry.previousStaged;
        Entry next = entry.nextStaged;
        if (previous == null) stagedHead = next;
        else previous.nextStaged = next;
        if (next == null) stagedTail = previous;
        else next.previousStaged = previous;
        entry.previousStaged = null;
        entry.nextStaged = null;
        entry.staged = false;
    }

    @FunctionalInterface
    interface StagedConsumer {
        void accept(Entry entry);
    }

    static final class Entry {
        final long ticket;
        final long chunkKey;
        final long chunkGeneration;
        final boolean full;
        int minimumLightSection;
        long sectionMask;
        boolean queued;
        boolean staged;
        Entry previousForChunk;
        Entry nextForChunk;
        Entry previousStaged;
        Entry nextStaged;

        Entry(long ticket, long chunkKey, long chunkGeneration, boolean full) {
            this.ticket = ticket;
            this.chunkKey = chunkKey;
            this.chunkGeneration = chunkGeneration;
            this.full = full;
        }

        void setPayload(int minimumLightSection, long sectionMask) {
            this.minimumLightSection = minimumLightSection;
            this.sectionMask = sectionMask;
            this.queued = true;
        }
    }
}
