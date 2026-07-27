package top.ceroxe.mcvulkanrt.integration.scene;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.rt.renderer.api.SceneTransaction;

import java.util.ArrayList;

/** Bounded exact-owner removal ledger retained until both Provider acceptance and G3 release. */
final class RtSceneRetirementLedger {
    private final ArrayList<Entry> entries;
    private final int capacity;
    private int maximumSize;

    RtSceneRetirementLedger(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("retirement capacity must be positive");
        this.capacity = capacity;
        entries = new ArrayList<>(capacity);
    }

    Offer offer(
            long sectionKey,
            long levelEpoch,
            long recordGeneration,
            RtSectionAssetIds ids
    ) {
        Entry existing = find(sectionKey, levelEpoch, recordGeneration);
        if (existing != null) {
            return existing.matches(ids) ? Offer.EXISTS : Offer.CONFLICT;
        }
        if (entries.size() >= capacity) return Offer.BACKPRESSURE;
        entries.add(new Entry(sectionKey, levelEpoch, recordGeneration, ids));
        maximumSize = Math.max(maximumSize, entries.size());
        return Offer.ADDED;
    }

    int prepareRemovals(
            SceneTransaction.Builder builder,
            long revision,
            int limit,
            LongOpenHashSet meshUpserts,
            LongOpenHashSet instanceUpserts,
            LongOpenHashSet meshRemovals,
            LongOpenHashSet instanceRemovals
    ) {
        int prepared = 0;
        for (Entry entry : entries) {
            if (entry.state != State.PENDING || prepared >= limit) continue;
            if (meshUpserts.contains(entry.ids.meshId())
                    || instanceUpserts.contains(entry.ids.instanceId())) {
                throw new IllegalStateException("retirement conflicts with an upsert in one transaction");
            }
            if (instanceRemovals.add(entry.ids.instanceId())) {
                builder.removeInstance(entry.ids.instanceId());
            }
            if (meshRemovals.add(entry.ids.meshId())) {
                builder.removeMesh(entry.ids.meshId());
            }
            entry.prepare(revision);
            prepared++;
        }
        return prepared;
    }

    int prepareForReset(long revision) {
        int prepared = 0;
        for (Entry entry : entries) {
            if (entry.state != State.PENDING) continue;
            entry.prepare(revision);
            prepared++;
        }
        return prepared;
    }

    void admitted(long revision) {
        for (Entry entry : entries) {
            if (entry.state == State.PREPARED && entry.transactionRevision == revision) {
                entry.state = State.IN_FLIGHT;
            }
        }
    }

    int accepted(long revision) {
        int accepted = 0;
        for (Entry entry : entries) {
            if (entry.state == State.IN_FLIGHT && entry.transactionRevision == revision) {
                entry.state = State.ACCEPTED;
                accepted++;
            }
        }
        return accepted;
    }

    void rollback(long revision) {
        for (Entry entry : entries) {
            if ((entry.state == State.PREPARED || entry.state == State.IN_FLIGHT)
                    && entry.transactionRevision == revision) {
                entry.state = State.PENDING;
                entry.transactionRevision = -1L;
            }
        }
    }

    void retry(long revision) {
        for (Entry entry : entries) {
            if (entry.state == State.IN_FLIGHT && entry.transactionRevision == revision) {
                entry.state = State.PREPARED;
            }
        }
    }

    boolean accepted(long sectionKey, long levelEpoch, long recordGeneration) {
        Entry entry = find(sectionKey, levelEpoch, recordGeneration);
        return entry != null && entry.state == State.ACCEPTED;
    }

    boolean consumeAccepted(long sectionKey, long levelEpoch, long recordGeneration) {
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            if (entry.matchesOwner(sectionKey, levelEpoch, recordGeneration)
                    && entry.state == State.ACCEPTED) {
                entries.remove(index);
                return true;
            }
        }
        return false;
    }

    int size() {
        return entries.size();
    }

    int maximumSize() {
        return maximumSize;
    }

    int acceptedCount() {
        int count = 0;
        for (Entry entry : entries) if (entry.state == State.ACCEPTED) count++;
        return count;
    }

    int pendingCount() {
        int count = 0;
        for (Entry entry : entries) if (entry.state == State.PENDING) count++;
        return count;
    }

    void clear() {
        entries.clear();
    }

    private Entry find(long sectionKey, long levelEpoch, long recordGeneration) {
        for (Entry entry : entries) {
            if (entry.matchesOwner(sectionKey, levelEpoch, recordGeneration)) return entry;
        }
        return null;
    }

    enum Offer {
        ADDED,
        EXISTS,
        BACKPRESSURE,
        CONFLICT
    }

    private enum State {
        PENDING,
        PREPARED,
        IN_FLIGHT,
        ACCEPTED
    }

    private static final class Entry {
        private final long sectionKey;
        private final long levelEpoch;
        private final long recordGeneration;
        private final RtSectionAssetIds ids;
        private State state = State.PENDING;
        private long transactionRevision = -1L;

        private Entry(
                long sectionKey,
                long levelEpoch,
                long recordGeneration,
                RtSectionAssetIds ids
        ) {
            this.sectionKey = sectionKey;
            this.levelEpoch = levelEpoch;
            this.recordGeneration = recordGeneration;
            this.ids = ids;
        }

        private boolean matchesOwner(long key, long epoch, long generation) {
            return sectionKey == key && levelEpoch == epoch && recordGeneration == generation;
        }

        private boolean matches(RtSectionAssetIds candidate) {
            return ids.equals(candidate);
        }

        private void prepare(long revision) {
            state = State.PREPARED;
            transactionRevision = revision;
        }
    }
}
