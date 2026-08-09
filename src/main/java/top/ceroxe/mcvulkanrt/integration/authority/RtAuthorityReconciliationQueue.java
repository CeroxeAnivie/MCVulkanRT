package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

/**
 * Primitive, bounded, key-coalescing debt between raw G2 events and expensive final-state reads.
 * Chunk debt is always reconciled before its Section/BE children.
 */
final class RtAuthorityReconciliationQueue {
    static final byte SAW_ADD = 1;
    static final byte SAW_REMOVE = 1 << 1;
    static final byte SAW_PACKET = 1 << 2;
    static final byte LATEST_ADD = 1 << 3;
    static final byte LATEST_REMOVE = 1 << 4;
    private static final byte LATEST_BLOCK_ENTITY_MASK = LATEST_ADD | LATEST_REMOVE;

    private static final int INITIAL_CHUNK_CAPACITY = 1 << 13;
    private static final int INITIAL_CHILD_CAPACITY = 1 << 14;
    /**
     * Fabric may publish a BlockEntity LOAD callback shortly before the owning Chunk LOAD.
     * Two maintenance calls may run per rendered frame, so this bound deliberately permits a
     * long scheduling gap while still making a genuinely orphaned callback retire deterministically.
     */
    static final int MAX_BLOCK_ENTITY_OWNER_DEFERRALS = 1 << 8;

    private final Long2ByteOpenHashMap chunkFlags = new Long2ByteOpenHashMap(INITIAL_CHUNK_CAPACITY);
    private final Long2IntOpenHashMap chunkPacketCounts = new Long2IntOpenHashMap(INITIAL_CHUNK_CAPACITY);
    private final Long2LongOpenHashMap chunkSequences = new Long2LongOpenHashMap(INITIAL_CHUNK_CAPACITY);
    private final Long2LongOpenHashMap sectionSequences = new Long2LongOpenHashMap(INITIAL_CHILD_CAPACITY);
    private final Long2ByteOpenHashMap blockEntityFlags = new Long2ByteOpenHashMap(INITIAL_CHILD_CAPACITY);
    private final Long2LongOpenHashMap blockEntitySequences = new Long2LongOpenHashMap(INITIAL_CHILD_CAPACITY);
    private final Long2IntOpenHashMap blockEntityOwnerDeferrals =
            new Long2IntOpenHashMap(INITIAL_CHILD_CAPACITY);
    private final RtAuthorityRegistryHealth health;
    private final RtAuthorityRegistryLimits limits;
    private int maximumChunkDebt;
    private int maximumSectionDebt;
    private int maximumBlockEntityDebt;
    private int maximumTotalDebt;
    private long blockEntityOwnerWaitAttempts;
    private long blockEntityOwnerRecoveries;
    private long blockEntityOwnerExpirations;
    private int maximumBlockEntityOwnerDeferrals;

    RtAuthorityReconciliationQueue(
            RtAuthorityRegistryHealth health,
            RtAuthorityRegistryLimits limits
    ) {
        this.health = health;
        this.limits = limits;
    }

    void stageChunk(McAuthorityEventType type, long key, long sequence) {
        byte flag = switch (type) {
            case CHUNK_ADD_HINT -> SAW_ADD;
            case CHUNK_REMOVED -> SAW_REMOVE;
            case CHUNK_PACKET_APPLIED -> SAW_PACKET;
            default -> throw new IllegalArgumentException("not a Chunk reconciliation event");
        };
        boolean exists = chunkFlags.containsKey(key);
        if (!exists && chunkFlags.size() >= limits.chunks()) {
            health.failCapacity(limits.chunks(), chunkFlags.size() + 1L);
            return;
        }
        chunkFlags.put(key, (byte) (chunkFlags.get(key) | flag));
        chunkSequences.put(key, sequence);
        if (type == McAuthorityEventType.CHUNK_PACKET_APPLIED) {
            int count = chunkPacketCounts.get(key);
            if (count == Integer.MAX_VALUE) {
                health.failInvalid();
            } else {
                chunkPacketCounts.put(key, count + 1);
            }
        }
        updatePeaks();
    }

    void stageSection(long key, long sequence) {
        if (!sectionSequences.containsKey(key) && sectionSequences.size() >= limits.sections()) {
            health.failCapacity(limits.sections(), sectionSequences.size() + 1L);
            return;
        }
        sectionSequences.put(key, sequence);
        updatePeaks();
    }

    void stageBlockEntity(McAuthorityEventType type, long key, long sequence) {
        byte flag = switch (type) {
            case BLOCK_ENTITY_ADDED -> SAW_ADD | LATEST_ADD;
            case BLOCK_ENTITY_REMOVED -> SAW_REMOVE | LATEST_REMOVE;
            default -> throw new IllegalArgumentException("not a BlockEntity reconciliation event");
        };
        boolean exists = blockEntityFlags.containsKey(key);
        if (!exists && blockEntityFlags.size() >= limits.blockEntities()) {
            health.failCapacity(limits.blockEntities(), blockEntityFlags.size() + 1L);
            return;
        }
        byte history = (byte) (blockEntityFlags.get(key) & ~LATEST_BLOCK_ENTITY_MASK);
        blockEntityFlags.put(key, (byte) (history | flag));
        blockEntitySequences.put(key, sequence);
        // A later callback is new ordering evidence. It must not inherit the timeout age of an
        // earlier LOAD that was waiting for its owner, while the key and storage stay bounded.
        if (exists) blockEntityOwnerDeferrals.remove(key);
        updatePeaks();
    }

    int drain(Handler handler, int workLimit, long startedNanos, long timeLimitNanos) {
        if (workLimit < 0) throw new IllegalArgumentException("reconciliation work limit must be non-negative");
        if (timeLimitNanos <= 0L) {
            throw new IllegalArgumentException("reconciliation time limit must be positive");
        }
        int work = drainChunks(handler, workLimit, startedNanos, timeLimitNanos);
        if (!chunkFlags.isEmpty() || work >= workLimit) return work;
        work += drainSections(handler, workLimit - work, startedNanos, timeLimitNanos);
        if (!sectionSequences.isEmpty() || work >= workLimit) return work;
        return work + drainBlockEntities(handler, workLimit - work, startedNanos, timeLimitNanos);
    }

    void clear() {
        chunkFlags.clear();
        chunkPacketCounts.clear();
        chunkSequences.clear();
        sectionSequences.clear();
        blockEntityFlags.clear();
        blockEntitySequences.clear();
        blockEntityOwnerDeferrals.clear();
    }

    int chunkDebt() {
        return chunkFlags.size();
    }

    int sectionDebt() {
        return sectionSequences.size();
    }

    int blockEntityDebt() {
        return blockEntityFlags.size();
    }

    int totalDebt() {
        return chunkFlags.size() + sectionSequences.size() + blockEntityFlags.size();
    }

    boolean hasChunkDebt(long chunkKey) {
        return chunkFlags.containsKey(chunkKey);
    }

    int maximumChunkDebt() {
        return maximumChunkDebt;
    }

    int maximumSectionDebt() {
        return maximumSectionDebt;
    }

    int maximumBlockEntityDebt() {
        return maximumBlockEntityDebt;
    }

    int maximumTotalDebt() {
        return maximumTotalDebt;
    }

    long blockEntityOwnerWaitAttempts() {
        return blockEntityOwnerWaitAttempts;
    }

    long blockEntityOwnerRecoveries() {
        return blockEntityOwnerRecoveries;
    }

    long blockEntityOwnerExpirations() {
        return blockEntityOwnerExpirations;
    }

    int maximumBlockEntityOwnerDeferrals() {
        return maximumBlockEntityOwnerDeferrals;
    }

    private int drainChunks(
            Handler handler,
            int workLimit,
            long startedNanos,
            long timeLimitNanos
    ) {
        int work = 0;
        ObjectIterator<Long2ByteMap.Entry> iterator = chunkFlags.long2ByteEntrySet().fastIterator();
        while (iterator.hasNext() && work < workLimit
                && withinTimeBudget(work, startedNanos, timeLimitNanos)) {
            Long2ByteMap.Entry entry = iterator.next();
            long key = entry.getLongKey();
            byte flags = entry.getByteValue();
            iterator.remove();
            int packets = chunkPacketCounts.remove(key);
            long sequence = chunkSequences.remove(key);
            work += Math.max(1, handler.reconcileChunk(key, flags, packets, sequence));
        }
        return work;
    }

    private int drainSections(
            Handler handler,
            int workLimit,
            long startedNanos,
            long timeLimitNanos
    ) {
        int work = 0;
        ObjectIterator<it.unimi.dsi.fastutil.longs.Long2LongMap.Entry> iterator =
                sectionSequences.long2LongEntrySet().fastIterator();
        while (iterator.hasNext() && work < workLimit
                && withinTimeBudget(work, startedNanos, timeLimitNanos)) {
            it.unimi.dsi.fastutil.longs.Long2LongMap.Entry entry = iterator.next();
            long key = entry.getLongKey();
            long sequence = entry.getLongValue();
            iterator.remove();
            handler.reconcileSection(key, sequence);
            work++;
        }
        return work;
    }

    private int drainBlockEntities(
            Handler handler,
            int workLimit,
            long startedNanos,
            long timeLimitNanos
    ) {
        int work = 0;
        ObjectIterator<Long2ByteMap.Entry> iterator = blockEntityFlags.long2ByteEntrySet().fastIterator();
        while (iterator.hasNext() && work < workLimit
                && withinTimeBudget(work, startedNanos, timeLimitNanos)) {
            Long2ByteMap.Entry entry = iterator.next();
            long key = entry.getLongKey();
            byte flags = entry.getByteValue();
            long sequence = blockEntitySequences.get(key);
            int priorDeferrals = blockEntityOwnerDeferrals.get(key);
            boolean consumed = handler.reconcileBlockEntity(key, flags, sequence);
            if (consumed) {
                iterator.remove();
                blockEntitySequences.remove(key);
                blockEntityOwnerDeferrals.remove(key);
                if (priorDeferrals != 0) blockEntityOwnerRecoveries++;
            } else {
                int deferrals = priorDeferrals + 1;
                blockEntityOwnerWaitAttempts++;
                if (deferrals >= MAX_BLOCK_ENTITY_OWNER_DEFERRALS) {
                    handler.expireBlockEntityWithoutChunk(key, flags, sequence);
                    iterator.remove();
                    blockEntitySequences.remove(key);
                    blockEntityOwnerDeferrals.remove(key);
                    blockEntityOwnerExpirations++;
                } else {
                    blockEntityOwnerDeferrals.put(key, deferrals);
                    if (deferrals > maximumBlockEntityOwnerDeferrals) {
                        maximumBlockEntityOwnerDeferrals = deferrals;
                    }
                }
            }
            work++;
        }
        return work;
    }

    private static boolean withinTimeBudget(int work, long startedNanos, long timeLimitNanos) {
        return work == 0 || System.nanoTime() - startedNanos < timeLimitNanos;
    }

    private void updatePeaks() {
        if (chunkFlags.size() > maximumChunkDebt) maximumChunkDebt = chunkFlags.size();
        if (sectionSequences.size() > maximumSectionDebt) maximumSectionDebt = sectionSequences.size();
        if (blockEntityFlags.size() > maximumBlockEntityDebt) {
            maximumBlockEntityDebt = blockEntityFlags.size();
        }
        int total = totalDebt();
        if (total > maximumTotalDebt) maximumTotalDebt = total;
    }

    interface Handler {
        int reconcileChunk(long key, byte flags, int packetCount, long sequence);

        void reconcileSection(long key, long sequence);

        /** Returns false only while an ADD is waiting for its owning Chunk publication. */
        boolean reconcileBlockEntity(long key, byte flags, long sequence);

        void expireBlockEntityWithoutChunk(long key, byte flags, long sequence);
    }
}
