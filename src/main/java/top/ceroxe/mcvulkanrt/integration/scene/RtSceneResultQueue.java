package top.ceroxe.mcvulkanrt.integration.scene;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

import java.util.Objects;
import java.util.function.Predicate;

/** Fixed-capacity result owner with latest-key coalescing and exact pre-apply validity checks. */
final class RtSceneResultQueue {
    private final RtAssetBuildResult[] results;
    private final Long2IntOpenHashMap indexBySection = new Long2IntOpenHashMap();
    private int size;
    private int maximumSize;
    private long staleBeforeDrain;
    private long releasedBeforeDrain;

    RtSceneResultQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("result capacity must be positive");
        results = new RtAssetBuildResult[capacity];
        indexBySection.defaultReturnValue(-1);
    }

    boolean canOffer() {
        return size < results.length;
    }

    boolean offer(RtAssetBuildResult result) {
        RtAssetBuildResult checked = Objects.requireNonNull(result, "result");
        long sectionKey = checked.stamp().key();
        int existing = indexBySection.get(sectionKey);
        if (existing >= 0) {
            // The newest result is the only candidate that can still pass exact validity. Close
            // the superseded lease now so a deep backlog cannot turn drain into O(N^2) rescans.
            results[existing].close();
            results[existing] = checked;
            staleBeforeDrain++;
            releasedBeforeDrain++;
            return true;
        }
        if (!canOffer()) return false;
        results[size] = checked;
        indexBySection.put(sectionKey, size);
        size++;
        maximumSize = Math.max(maximumSize, size);
        return true;
    }

    Drain drainCurrent(
            Predicate<RtSnapshotTaskStamp> validity,
            RtSceneSectionResidencyObserver localAcceptanceObserver,
            int limit
    ) {
        Objects.requireNonNull(validity, "validity");
        Objects.requireNonNull(localAcceptanceObserver, "localAcceptanceObserver");
        long stale = staleBeforeDrain;
        long released = releasedBeforeDrain;
        staleBeforeDrain = 0L;
        releasedBeforeDrain = 0L;
        Throwable failure = null;
        RtAssetBuildResult[] drained = new RtAssetBuildResult[Math.min(size, limit)];
        int count = 0;
        long locallyAccepted = 0L;
        while (size != 0) {
            RtAssetBuildResult newest = results[size - 1];
            boolean localNoOp = newest.empty() && !newest.hasAssetIdentity();
            if (count >= limit && !localNoOp) break;
            int index = --size;
            RtAssetBuildResult result = newest;
            results[index] = null;
            indexBySection.remove(result.stamp().key());
            boolean current = false;
            try {
                current = validity.test(result.stamp());
            } catch (Throwable caught) {
                failure = caught;
            }
            if (failure != null || !current) {
                result.close();
                released++;
                if (failure == null) stale++;
            } else if (localNoOp) {
                // No Provider transaction exists for an identity-less EMPTY result, but exact
                // current authority still needs a terminal acceptance observation. Notify the
                // residency owner before releasing the result lease so camera-core coverage can
                // retain its immutable stamp instead of recompiling the same zero-triangle
                // Section forever.
                try {
                    localAcceptanceObserver.acceptedResult(result);
                    locallyAccepted++;
                } catch (Throwable caught) {
                    failure = caught;
                } finally {
                    result.close();
                    released++;
                }
            } else {
                drained[count++] = result;
            }
            if (failure != null) break;
        }
        if (failure != null) {
            for (int index = 0; index < count; index++) {
                drained[index].close();
                released++;
            }
            released += clearAndRelease();
            return new Drain(new RtAssetBuildResult[0], stale, released, 0L, failure);
        }
        return new Drain(
                count == drained.length ? drained : java.util.Arrays.copyOf(drained, count),
                stale, released, locallyAccepted, null
        );
    }

    long clearAndRelease() {
        long released = 0L;
        for (int index = 0; index < size; index++) {
            RtAssetBuildResult result = results[index];
            if (result != null) {
                result.close();
                released++;
            }
            results[index] = null;
        }
        size = 0;
        indexBySection.clear();
        released += releasedBeforeDrain;
        staleBeforeDrain = 0L;
        releasedBeforeDrain = 0L;
        return released;
    }

    int size() {
        return size;
    }

    int maximumSize() {
        return maximumSize;
    }

    boolean contains(long sectionKey, long levelEpoch, long recordGeneration) {
        int index = indexBySection.get(sectionKey);
        if (index < 0) return false;
        RtSnapshotTaskStamp stamp = results[index].stamp();
        return stamp.levelEpoch() == levelEpoch && stamp.recordGeneration() == recordGeneration;
    }

    record Drain(
            RtAssetBuildResult[] results,
            long stale,
            long released,
            long locallyAccepted,
            Throwable failure
    ) {
    }
}
