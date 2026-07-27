package top.ceroxe.mcvulkanrt.integration.scene;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Predicate;

/** Fixed-capacity result owner with latest-key coalescing and exact pre-apply validity checks. */
final class RtSceneResultQueue {
    private final RtAssetBuildResult[] results;
    private final LongOpenHashSet sectionKeys = new LongOpenHashSet();
    private int size;
    private int maximumSize;

    RtSceneResultQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("result capacity must be positive");
        results = new RtAssetBuildResult[capacity];
    }

    boolean canOffer() {
        return size < results.length;
    }

    boolean offer(RtAssetBuildResult result) {
        if (!canOffer()) return false;
        results[size++] = Objects.requireNonNull(result, "result");
        maximumSize = Math.max(maximumSize, size);
        return true;
    }

    Drain drainCurrent(Predicate<RtSnapshotTaskStamp> validity, int limit) {
        Objects.requireNonNull(validity, "validity");
        sectionKeys.clear();
        long stale = 0L;
        long released = 0L;
        Throwable failure = null;
        for (int index = size - 1; index >= 0; index--) {
            RtAssetBuildResult result = results[index];
            boolean current = false;
            try {
                current = validity.test(result.stamp());
            } catch (Throwable caught) {
                failure = caught;
            }
            if (failure != null || !current || !sectionKeys.add(result.stamp().key())) {
                result.close();
                results[index] = null;
                released++;
                if (failure == null) stale++;
            }
        }
        compact();
        if (failure != null) {
            released += clearAndRelease();
            return new Drain(new RtAssetBuildResult[0], stale, released, 0L, failure);
        }

        RtAssetBuildResult[] drained = new RtAssetBuildResult[Math.min(size, limit)];
        int count = 0;
        int retained = 0;
        long locallyAccepted = 0L;
        for (int index = 0; index < size; index++) {
            RtAssetBuildResult result = results[index];
            if (result.empty() && !result.hasAssetIdentity()) {
                // A never-published empty Section changes no Provider state. It therefore must
                // not consume the scarce scene-change budget: doing so fragments sparse real
                // changes into many expensive apply calls during initial world convergence.
                result.close();
                released++;
                locallyAccepted++;
            } else if (count < limit) {
                drained[count++] = result;
            } else {
                results[retained++] = result;
            }
        }
        Arrays.fill(results, retained, size, null);
        size = retained;
        return new Drain(
                count == drained.length ? drained : Arrays.copyOf(drained, count),
                stale, released, locallyAccepted, null
        );
    }

    long clearAndRelease() {
        long released = 0L;
        for (int index = 0; index < size; index++) {
            RtAssetBuildResult result = results[index];
            if (result != null && result.isOpen()) {
                result.close();
                released++;
            }
            results[index] = null;
        }
        size = 0;
        return released;
    }

    int size() {
        return size;
    }

    int maximumSize() {
        return maximumSize;
    }

    private void compact() {
        int write = 0;
        for (int read = 0; read < size; read++) {
            if (results[read] != null) results[write++] = results[read];
        }
        Arrays.fill(results, write, size, null);
        size = write;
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
